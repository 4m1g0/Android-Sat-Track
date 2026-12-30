package org.lizardapps.sat.data

import android.content.Context
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lizardapps.sat.appScope
import org.lizardapps.sat.core.SatnogsParser
import org.lizardapps.sat.core.Transmitter
import java.io.File
import java.io.IOException
import java.util.UUID

/** Frequencies: the database of SatNOGS, stored for use without network, and those written by the user. */
object Radios {
    private const val URL = "https://db.satnogs.org/api/transmitters/?format=json"
    private const val WEEK_MS = 7 * 86_400_000L

    private val state = MutableStateFlow<Map<Int, List<Transmitter>>>(emptyMap())
    /** By NORAD number; those of the user first, then alive ones. */
    val flow: StateFlow<Map<Int, List<Transmitter>>> = state
    fun of(noradId: Int): List<Transmitter> = state.value[noradId].orEmpty()

    private lateinit var databaseFile: File
    private lateinit var userFile: File
    private val databaseLock = Mutex()              // reading and downloading the database
    private val lock = Any()                        // the two lists
    private var database = emptyList<Transmitter>()
    private var user = emptyList<Transmitter>()

    fun load(context: Context) {
        databaseFile = File(context.filesDir, "transmitters.json")
        userFile = File(context.filesDir, "transmitters_user.json")
        synchronized(lock) {
            user = Files.read(userFile) { Files.json.decodeFromString<List<Transmitter>>(it) }.orEmpty()
            publish()
        }
        // Undispatched: the lock is taken before anybody can ask for a download
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            databaseLock.withLock {
                withContext(Dispatchers.IO) {
                    val read = Files.read(databaseFile) { text ->
                        SatnogsParser.parse(text).also { require(it.isNotEmpty()) { "no transmitters" } }
                    } ?: return@withContext
                    synchronized(lock) {
                        database = read
                        publish()
                    }
                }
            }
        }
    }

    /** Whole database, at most once a week unless [force]. Null when it worked. */
    suspend fun update(force: Boolean = false): String? = databaseLock.withLock {
        if (!force && synchronized(lock) { database.isNotEmpty() } && System.currentTimeMillis() - updatedMs in 0 until WEEK_MS) return@withLock null
        try {
            val bytes = Http.get(URL).body ?: return@withLock null
            val read = withContext(Dispatchers.Default) { SatnogsParser.parse(bytes.decodeToString()) }
            if (read.isEmpty()) return@withLock "No transmitters in the downloaded file"
            synchronized(lock) {
                database = read
                publish()
            }
            Files.write(databaseFile) { bytes }
            null
        } catch (e: IOException) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /** Time of the last download, 0 if there was none. */
    val updatedMs: Long get() = databaseFile.lastModified()

    /** A new one (blank id) or a change; with the id of one of the database it replaces it. */
    fun save(transmitter: Transmitter) {
        val t = transmitter.copy(id = transmitter.id.ifBlank { UUID.randomUUID().toString() }, manual = true)
        changeUser { list -> list.filter { it.id != t.id } + t }
    }

    /** Only those of the user can be removed. */
    fun remove(id: String) = changeUser { list -> list.filter { it.id != id } }

    private fun changeUser(change: (List<Transmitter>) -> List<Transmitter>): Unit = synchronized(lock) {
        user = change(user)
        publish()
        val copy = user
        Files.write(userFile) { Files.json.encodeToString(copy).encodeToByteArray() }
    }

    private fun publish() {
        state.value = mergeTransmitters(database, user)
    }
}
