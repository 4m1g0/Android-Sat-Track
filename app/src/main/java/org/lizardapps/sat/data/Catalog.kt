package org.lizardapps.sat.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.lizardapps.sat.appScope
import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.ElementsParser
import org.lizardapps.sat.core.Satellite
import java.io.File
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** A list of satellites: an address that is updated alone, a file that the user gave, or what the user wrote by hand. */
@Serializable
data class Source(
    val id: String,
    val name: String,
    val kind: Kind,
    val url: String = "",
    val user: String = "", val password: String = "",   // HTTP basic authentication, optional
    val enabled: Boolean = true,
    val updateHours: Int = 12,                  // 0: only by hand. Never less than Catalog.minHours(url)
    val fetchedMs: Long = 0,                    // last download or import that worked
    val triedMs: Long = 0,
    val error: String? = null,                  // of the last try; the elements of before are kept
    val count: Int = 0,
    val newestEpochMs: Double = 0.0,
    val oldestEpochMs: Double = 0.0,
) {
    @Serializable enum class Kind { URL, FILE, MANUAL }
}

/** A list offered in "add source": the groups of Celestrak. */
data class Preset(val id: String, val name: String, val url: String)

data class CatalogState(
    val sources: List<Source> = emptyList(),
    /** Elements of each enabled source, by its id. */
    val bySource: Map<String, List<Elements>> = emptyMap(),
    /** Every satellite of the enabled sources once, with its newest elements. */
    val all: Map<Int, Satellite> = emptyMap(),
    /** Satellites of [PrefsData.view], ordered by name. */
    val shown: List<Satellite> = emptyList(),
    val updating: Set<String> = emptySet(),     // ids of the sources that are being downloaded now
)

object Catalog {
    /** Id of the source of the satellites written by hand. It always exists. */
    const val MANUAL = "manual"

    private const val GP = "https://celestrak.org/NORAD/elements/gp.php"
    private fun group(id: String, name: String) = Preset(id, name, "$GP?GROUP=$id&FORMAT=json")
    private val fossa = Preset("fossa", "FOSSA", "$GP?NAME=FOSSA&FORMAT=json")

    val presets: List<Preset> get() = listOf(
        group("stations", "Space Stations"), group("amateur", "Amateur Radio"), fossa, group("satnogs", "SatNOGS"),
        group("weather", "Weather"), group("cubesat", "CubeSats"), group("education", "Education"),
        group("last-30-days", "Last 30 Days' Launches"), group("visual", "100 (or so) Brightest"), group("active", "Active Satellites"),
        group("analyst", "Analyst Satellites"), group("resource", "Earth Resources"), group("sar", "Synthetic Aperture Radar"),
        group("sarsat", "Search & Rescue (SARSAT)"), group("x-comm", "Experimental Comm"), group("other-comm", "Other Comm"),
        group("gnss", "GNSS"), group("gps-ops", "GPS Operational"), group("glo-ops", "GLONASS Operational"), group("galileo", "Galileo"),
        group("beidou", "Beidou"), group("starlink", "Starlink"), group("oneweb", "OneWeb"), group("iridium-NEXT", "Iridium NEXT"),
        group("orbcomm", "Orbcomm"), group("globalstar", "Globalstar"), group("geo", "Active Geosynchronous"),
        group("science", "Space & Earth Science"), group("engineering", "Engineering"), group("geodetic", "Geodetic"),
        group("military", "Miscellaneous Military"), group("radar", "Radar Calibration"),
    )

    private val state = MutableStateFlow(CatalogState())
    val flow: StateFlow<CatalogState> = state
    val now get() = state.value
    fun satellite(noradId: Int): Satellite? = now.all[noradId]

    private lateinit var app: Context
    private lateinit var dir: File
    private val lock = Any()                                    // for the sources, their elements and the validators
    private val elements = HashMap<String, List<Elements>>()    // of every source, also the disabled ones
    private val validators = HashMap<String, StoredValidator>()
    private val revision = MutableStateFlow(0)
    private val loaded = CompletableDeferred<Unit>()
    private val sourceLocks = ConcurrentHashMap<String, Mutex>()
    private val hostLocks = ConcurrentHashMap<String, Mutex>()
    private val downloads = Semaphore(3)

    @Serializable
    private data class StoredValidator(val etag: String? = null, val lastModified: String? = null)

    private fun sourcesFile() = File(dir.parentFile, "sources.json")
    private fun validatorsFile() = File(dir.parentFile, "http.json")
    private fun fileOf(id: String) = File(dir, "$id.txt")

    /** Reads what is stored. The elements are read in the background; the first time it adds the default sources. */
    fun load(context: Context) {
        app = context.applicationContext
        dir = File(app.filesDir, "sources")
        Http.userAgent = "LizardSat/" + app.packageManager.getPackageInfo(app.packageName, 0).versionName
        val stored = Files.read(sourcesFile()) { Files.json.decodeFromString<List<Source>>(it) }
        var sources = stored ?: listOf("stations", "amateur", "weather", "fossa").map { id ->
            val p = presets.first { it.id == id }
            Source(p.id, p.name, Source.Kind.URL, p.url)
        }
        if (sources.none { it.id == MANUAL }) sources = sources + Source(MANUAL, "Manual", Source.Kind.MANUAL)
        Files.read(validatorsFile()) { Files.json.decodeFromString<Map<String, StoredValidator>>(it) }?.let { validators.putAll(it) }
        changeSources { sources }

        appScope.launch {
            sources.forEach { readElements(it) }
            loaded.complete(Unit)
            launch { publish() }
            updateDue()
        }
    }

    private suspend fun readElements(source: Source) = withContext(Dispatchers.IO) {
        val file = fileOf(source.id)
        val list = if (source.kind == Source.Kind.MANUAL) {
            Files.read(file) { Files.json.decodeFromString<List<Elements>>(it) }
        } else if (file.exists()) {
            parse(file.readBytes()).elements.ifEmpty { Files.setAside(file); null }
        } else null
        synchronized(lock) {
            if (list != null) elements[source.id] = list
            // Without its file a source must be downloaded again
            else if (source.fetchedMs > 0) patch(source.id) {
                it.copy(fetchedMs = 0, triedMs = 0, count = 0, error = "Stored data is missing or unreadable")
            }
        }
    }

    private suspend fun publish() {
        val choice = Prefs.flow.map { Triple(it.view, it.favourites, it.groups) }.distinctUntilChanged()
        combine(revision, choice) { _, c -> c }.conflate().collect { (view, favourites, groups) ->
            val (sources, snapshot) = synchronized(lock) { now.sources to HashMap(elements) }
            val merged = merge(sources, snapshot, view, favourites, groups)
            // Creating the propagator is expensive: keep the satellites whose elements did not change
            val cache = HashMap<Elements, Satellite>()
            now.all.values.forEach { cache[it.elements] = it }
            now.shown.forEach { cache[it.elements] = it }
            fun satellite(e: Elements) = cache.getOrPut(e) { Satellite(e) }
            val all = merged.all.mapValues { satellite(it.value) }
            val shown = merged.shown.map(::satellite)
            state.update { it.copy(bySource = merged.bySource, all = all, shown = shown) }
        }
    }

    private fun parse(bytes: ByteArray) = ElementsParser.parse(bytes.decodeToString().removePrefix("\uFEFF"))

    private fun find(id: String) = now.sources.find { it.id == id }

    private fun changeSources(change: (List<Source>) -> List<Source>) = synchronized(lock) {
        state.update { it.copy(sources = change(it.sources)) }
        Files.write(sourcesFile()) { Files.json.encodeToString(now.sources).encodeToByteArray() }
        revision.update { it + 1 }
    }

    private fun patch(id: String, change: (Source) -> Source) = changeSources { list -> list.map { if (it.id == id) change(it) else it } }

    private fun setValidator(id: String, validator: StoredValidator?) = synchronized(lock) {
        if (validator == null) validators.remove(id) else validators[id] = validator
        val copy = HashMap(validators)
        Files.write(validatorsFile()) { Files.json.encodeToString<Map<String, StoredValidator>>(copy).encodeToByteArray() }
    }

    /** New elements of a source and the file that keeps them. Nothing if the source was removed meanwhile. */
    private fun store(id: String, list: List<Elements>, bytes: ByteArray) = synchronized(lock) {
        if (find(id) == null) return@synchronized
        elements[id] = list
        Files.write(fileOf(id)) { bytes }
        patch(id) { it.withElements(newestById(list).values, System.currentTimeMillis()) }
    }

    private fun add(name: String, make: (id: String) -> Source): Source = synchronized(lock) {
        val source = make(slug(name, now.sources.mapTo(HashSet()) { it.id }))
        changeSources { it + source }
        source
    }

    /** Celestrak asks for no more than one download of each list every 2 hours, and blocks who does not respect it. */
    fun minHours(url: String): Int = if ("celestrak" in url) 2 else 1

    private fun address(url: String) = url.trim().let { if ("://" in it) it else "https://$it" }
    private fun hours(updateHours: Int, url: String) = if (updateHours <= 0) 0 else maxOf(updateHours, minHours(url))

    /** The new source starts downloading at once. */
    fun addUrl(name: String, url: String, updateHours: Int, user: String = "", password: String = ""): Source {
        val address = address(url)
        val label = name.trim().ifEmpty { address.substringAfter("://").substringBefore('/') }
        val source = add(label) { Source(it, label, Source.Kind.URL, address, user, password, updateHours = hours(updateHours, address)) }
        appScope.launch { update(source.id) }
        return source
    }

    /** A list that is already there is not added twice: it is enabled. */
    fun addPreset(preset: Preset): Source {
        val old = now.sources.find { it.url == preset.url } ?: return addUrl(preset.name, preset.url, 12)
        if (!old.enabled) edit(old.copy(enabled = true))
        return find(old.id) ?: old
    }

    /** Null when it worked. Reads a file chosen by the user, in any of the formats; [replace] is the id of a FILE source to bring up to date. */
    suspend fun importFile(context: Context, uri: Uri, name: String, replace: String? = null): String? {
        loaded.await()
        return withContext(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { Http.readLimited(it) }
                    ?: return@withContext "Cannot open the file"
                val result = parse(bytes)
                if (result.elements.isEmpty()) return@withContext "No satellites found" + result.errors.firstOrNull()?.let { ": $it" }.orEmpty()
                synchronized(lock) {
                    val id = if (replace != null) {
                        if (find(replace)?.kind != Source.Kind.FILE) return@withContext "Unknown source"
                        replace
                    } else {
                        val label = name.trim().ifEmpty { displayName(context, uri) }
                        add(label) { Source(it, label, Source.Kind.FILE, updateHours = 0) }.id
                    }
                    store(id, result.elements, bytes)
                }
                null
            } catch (e: IOException) {
                e.message ?: "Cannot read the file"
            } catch (_: SecurityException) {
                "No permission to read the file"
            }
        }
    }

    private fun displayName(context: Context, uri: Uri): String {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return name?.substringBeforeLast('.') ?: "File"
    }

    /** Adds to the manual source the satellites of a text (TLE or OMM). Returns the result to show: how many, and the errors. */
    suspend fun addManual(text: String): Pair<Int, List<String>> {
        val result = withContext(Dispatchers.Default) { ElementsParser.parse(text) }
        loaded.await()
        val added = newestById(result.elements)
        if (added.isNotEmpty()) changeManual { it + added }
        return added.size to result.errors
    }

    suspend fun addManual(elements: Elements) {
        loaded.await()
        changeManual { it + (elements.noradId to elements) }
    }

    fun removeManual(noradId: Int) {
        appScope.launch {
            loaded.await()
            changeManual { it - noradId }
        }
    }

    private fun changeManual(change: (Map<Int, Elements>) -> Map<Int, Elements>) = synchronized(lock) {
        val list = change(elements[MANUAL].orEmpty().associateBy { it.noradId }).values.toList()
        store(MANUAL, list, Files.json.encodeToString(list).encodeToByteArray())
        patch(MANUAL) { it.copy(enabled = true) }
    }

    /** Takes from [source] what the user can change; the state of the downloads stays. */
    fun edit(source: Source) {
        val old: Source
        val new: Source
        synchronized(lock) {
            old = find(source.id) ?: return
            val url = if (old.kind == Source.Kind.URL) address(source.url) else ""
            val edited = old.copy(
                name = source.name.trim().ifEmpty { old.name }, url = url, user = source.user, password = source.password,
                enabled = source.enabled, updateHours = if (old.kind == Source.Kind.URL) hours(source.updateHours, url) else 0,
            )
            new = when {
                url != old.url -> edited.copy(fetchedMs = 0, triedMs = 0, error = null)
                source.user != old.user || source.password != old.password -> edited.copy(triedMs = 0, error = null)
                else -> edited
            }
            if (url != old.url) setValidator(old.id, null)
            patch(old.id) { new }
        }
        if (new.enabled && new != old.copy(name = new.name)) appScope.launch { update(new.id) }
    }

    fun remove(id: String) {
        if (id == MANUAL) return
        synchronized(lock) {
            changeSources { list -> list.filter { it.id != id } }
            elements.remove(id)
            setValidator(id, null)
            Files.delete(fileOf(id))
        }
    }

    /** Downloads one source now. [force] ignores updateHours but not minHours. Null when it worked or was not needed, the reason otherwise. */
    suspend fun update(id: String, force: Boolean = false): String? {
        loaded.await()
        val mutex = sourceLocks.getOrPut(id) { Mutex() }
        if (!mutex.tryLock()) {
            // Somebody else is downloading it: its result is ours
            mutex.withLock { }
            return find(id)?.error
        }
        try {
            val source = find(id) ?: return "Unknown source"
            if (source.kind != Source.Kind.URL || !source.enabled && !force) return null
            return when (val due = due(source, System.currentTimeMillis(), force, minHours(source.url))) {
                Due.NotNeeded -> null
                is Due.Wait -> "Updated recently: next download possible at ${timeText(due.untilMs)}"
                Due.Download -> download(source)
            }
        } finally {
            mutex.unlock()
        }
    }

    private fun timeText(ms: Long): String {
        val zone = if (Prefs.now.utc) ZoneOffset.UTC else ZoneId.systemDefault()
        return DateTimeFormatter.ofPattern(if (Prefs.now.utc) "HH:mm 'UTC'" else "HH:mm").format(Instant.ofEpochMilli(ms).atZone(zone))
    }

    private suspend fun download(source: Source): String? {
        val host = try { URL(source.url).host } catch (_: IOException) { "" }
        // The host first, so that who waits for it does not take one of the three places
        return hostLocks.getOrPut(host) { Mutex() }.withLock {
            downloads.withPermit {
                state.update { it.copy(updating = it.updating + source.id) }
                try {
                    fetch(source)
                } finally {
                    state.update { it.copy(updating = it.updating - source.id) }
                }
            }
        }
    }

    private suspend fun fetch(source: Source): String? {
        val (have, stored) = synchronized(lock) { !elements[source.id].isNullOrEmpty() to validators[source.id] }
        fun current() = find(source.id)?.url == source.url
        return try {
            val validator = stored?.takeIf { have }?.let { Http.Validator(it.etag, it.lastModified) }
            val response = Http.get(source.url, source.user, source.password, validator)
            val body = response.body
            val list = body?.let { withContext(Dispatchers.Default) { parse(it) }.elements }
            synchronized(lock) {
                when {
                    !current() -> null                                // edited meanwhile: not ours any more
                    body == null -> confirm(source.id)
                    list.isNullOrEmpty() -> fail(source.id, "No satellites in the downloaded file")
                    else -> {
                        store(source.id, list, body)
                        setValidator(source.id, StoredValidator(response.validator.etag, response.validator.lastModified))
                        null
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Celestrak answers 403 instead of 304
            val same = e is HttpStatusException && e.code == 403 && "has not updated" in e.line
            synchronized(lock) {
                if (!current()) null else if (same && have) confirm(source.id) else fail(source.id, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun confirm(id: String): String? {
        val now = System.currentTimeMillis()
        patch(id) { it.copy(fetchedMs = now, triedMs = now, error = null) }
        return null
    }

    private fun fail(id: String, reason: String): String {
        patch(id) { it.copy(triedMs = System.currentTimeMillis(), error = reason) }
        return reason
    }

    /** Downloads the enabled sources that are due. */
    suspend fun updateDue() {
        loaded.await()
        if (!online()) return
        coroutineScope {
            now.sources.filter { it.enabled && it.kind == Source.Kind.URL }.forEach { launch { update(it.id) } }
        }
    }

    /** There is a network that automatic downloads may use. */
    private fun online(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!Prefs.now.wifiOnly || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }
}
