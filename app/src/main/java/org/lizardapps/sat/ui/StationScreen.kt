package org.lizardapps.sat.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.lizardapps.sat.R
import org.lizardapps.sat.appScope
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Station
import java.util.Locale
import kotlin.math.abs
import kotlin.coroutines.resume

internal val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

internal fun permitted(context: Context) = permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** Call when the application opens: with followGps, the first station takes the position of the phone. Never asks for the permission. */
fun refreshGps(context: Context) {
    if (!Prefs.now.followGps || !permitted(context)) return
    val app = context.applicationContext
    appScope.launch {
        val location = locate(app) ?: return@launch
        Prefs.update { p ->
            if (!p.followGps) p else p.copy(
                stations = listOf(p.stations.first().at(location)) + p.stations.drop(1), stationChosen = true)
        }
    }
}

private fun Station.at(l: Location) = copy(lat = l.latitude, lon = l.longitude, altM = if (l.hasAltitude()) l.altitude else altM)

internal fun providers(context: Context): List<String> {
    val manager = context.getSystemService(LocationManager::class.java)
    val wanted = listOfNotNull(
        if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    return wanted.filter { it in manager.allProviders && manager.isProviderEnabled(it) }
}

/** The position now, without Google Play services: asks every provider and keeps the most accurate of what arrives in 30 s. */
internal suspend fun locate(context: Context): Location? = coroutineScope {
    val results = Channel<Location?>(Channel.UNLIMITED)
    val requests = providers(context).map { launch { results.send(current(context, it)) } }
    var best: Location? = null
    withTimeoutOrNull(30_000) {
        for (i in requests.indices) {
            val l = results.receive() ?: continue
            if (best.let { it == null || l.accuracy < it.accuracy }) best = l
            if (l.accuracy <= 100) break
        }
    }
    requests.forEach { it.cancel() }
    best
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private suspend fun current(context: Context, provider: String): Location? = suspendCancellableCoroutine { done ->
    val manager = context.getSystemService(LocationManager::class.java)
    try {
        if (Build.VERSION.SDK_INT >= 30) {
            val signal = CancellationSignal()
            done.invokeOnCancellation { signal.cancel() }
            manager.getCurrentLocation(provider, signal, context.mainExecutor) { if (done.isActive) done.resume(it) }
        } else {
            val listener = LocationListener { if (done.isActive) done.resume(it) }
            done.invokeOnCancellation { manager.removeUpdates(listener) }
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }
    } catch (e: SecurityException) {
        done.resume(null)        // the GPS needs the precise permission
    }
}

/** 40.4168, -3,7038, 40°25'N, 3° 42' 13.3" W. Null if it is not an angle of that axis. */
private fun parseAngle(text: String, latitude: Boolean): Double? {
    var s = text.trim().uppercase().replace(',', '.')
    val letters = if (latitude) "NS" else "EWO"      // O: oeste
    val hemisphere = s.firstOrNull { it in letters }
    if (hemisphere != null) s = s.replace(hemisphere.toString(), "").trim()
    val match = Regex("""([+-])?\s*(\d+(?:\.\d+)?)\s*[°º ]?\s*(?:(\d+(?:\.\d+)?)\s*['′’]?\s*)?(?:(\d+(?:\.\d+)?)\s*["″”]?)?""").matchEntire(s)
        ?: return null
    val (sign, d, m, sec) = match.destructured
    val minutes = m.ifEmpty { "0" }.toDouble()
    val seconds = sec.ifEmpty { "0" }.toDouble()
    if (minutes >= 60 || seconds >= 60) return null
    val value = d.toDouble() + minutes / 60 + seconds / 3600
    if (value > if (latitude) 90 else 180) return null
    val negative = sign == "-" || hemisphere?.let { it in "SWO" } == true
    return if (negative) -value else value
}

@Composable
fun StationScreen(nav: Nav) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(PlaceOnMap.take(welcome = false)) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        StationTopBar(stringResource(R.string.station_title), nav)
        LazyColumn(Modifier.weight(1f)) {
            item {
                ListItem(
                    { Text(stringResource(R.string.station_follow_gps)) },
                    supportingContent = { Text(stringResource(R.string.station_follow_gps_hint, prefs.stations.first().name)) },
                    trailingContent = { FollowGps(prefs.followGps) },
                )
            }
            itemsIndexed(prefs.stations) { i, s ->
                Column {
                    ListItem(
                        { Text(s.name) },
                        Modifier.clickable { choose(i) },
                        leadingContent = { RadioButton(i == prefs.station, { choose(i) }) },
                        supportingContent = {
                            Text("%.4f°, %.4f° · %.0f m · %s".format(s.lat, s.lon, s.altM, Astro.toLocator(s.lat, s.lon)))
                        },
                        trailingContent = {
                            Row {
                                IconButton({ editing = StationDraft(i, s) }) { Icon(Icons.Outlined.Edit, stringResource(R.string.station_edit)) }
                                IconButton({ deleting = i }, enabled = prefs.stations.size > 1) {
                                    Icon(Icons.Outlined.Delete, stringResource(R.string.station_delete))
                                }
                            }
                        },
                    )
                    if (i != prefs.station) FilterChip(
                        i == prefs.secondStation,
                        { Prefs.update { it.copy(secondStation = if (it.secondStation == i) null else i) } },
                        { Text(stringResource(R.string.station_second)) },
                        Modifier.padding(start = 56.dp),
                    )
                }
            }
        }
        Button({ editing = StationDraft(prefs.stations.size) }, Modifier.fillMaxWidth().padding(12.dp)) { Text(stringResource(R.string.station_add)) }
    }
    editing?.let { form ->
        StationDialog(form, adding = form.index >= prefs.stations.size, onDismiss = { editing = null }, onMap = nav::globe) {
            save(form.index, it)
            editing = null
        }
    }
    deleting?.let { index ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text(stringResource(R.string.station_delete_confirm, prefs.stations.getOrNull(index)?.name.orEmpty())) },
            confirmButton = { TextButton({ delete(index); deleting = null }) { Text(stringResource(R.string.station_delete)) } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.station_cancel)) } },
        )
    }
}

private fun choose(index: Int) = Prefs.update {
    it.copy(station = index, stationChosen = true, secondStation = it.secondStation.takeIf { second -> second != index })
}

internal fun save(index: Int, station: Station) = Prefs.update {
    val stations = if (index < it.stations.size) it.stations.mapIndexed { i, old -> if (i == index) station else old } else it.stations + station
    // A new station becomes the active one; editing the one that follows the GPS by hand ends the following.
    val old = it.stations.getOrNull(index)
    val moved = old != null && (abs(old.lat - station.lat) > 1e-5 || abs(old.lon - station.lon) > 1e-5)    // the form rounds
    it.copy(
        stations = stations, station = if (old == null) index else it.station, stationChosen = true,
        followGps = it.followGps && !(index == 0 && moved),
    )
}

private fun delete(index: Int) = Prefs.update { p: PrefsData ->
    if (p.stations.size <= 1 || index !in p.stations.indices) return@update p
    fun shifted(i: Int) = if (i > index) i - 1 else i
    val station = if (p.station == index) 0 else shifted(p.station)
    p.copy(
        stations = p.stations.filterIndexed { i, _ -> i != index },
        station = station,
        secondStation = p.secondStation?.takeIf { it != index }?.let(::shifted)?.takeIf { it != station },
        followGps = p.followGps && index != 0,
    )
}

@Composable
private fun FollowGps(checked: Boolean) {
    val context = LocalContext.current
    fun follow() {
        Prefs.update { it.copy(followGps = true) }
        refreshGps(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (it.values.any { ok -> ok }) follow() }
    Switch(checked, { on ->
        if (!on) Prefs.update { it.copy(followGps = false) } else if (permitted(context)) follow() else ask.launch(permissions)
    })
}

@Composable
internal fun StationDialog(form: StationDraft, adding: Boolean, onDismiss: () -> Unit, onMap: () -> Unit, onSave: (Station) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val number = StationDraft::degrees
    var name by remember { mutableStateOf(form.name) }
    var lat by remember { mutableStateOf(form.lat) }
    var lon by remember { mutableStateOf(form.lon) }
    var alt by remember { mutableStateOf(form.alt) }
    var locator by remember { mutableStateOf("") }
    var byLocator by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    fun gps() {
        if (providers(context).isEmpty()) { error = R.string.station_gps_off; return }
        busy = true
        error = null
        scope.launch {
            val l = locate(context)
            busy = false
            if (l == null) error = R.string.station_gps_failed else {
                byLocator = false
                lat = number(l.latitude)
                lon = number(l.longitude)
                if (l.hasAltitude()) alt = "%.0f".format(Locale.ROOT, l.altitude)
            }
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { ok -> ok }) gps() else error = R.string.station_gps_denied
    }

    val position = if (byLocator) Astro.fromLocator(locator.trim()) else {
        val a = parseAngle(lat, true)
        val o = parseAngle(lon, false)
        if (a != null && o != null) a to o else null
    }
    val altitude = alt.trim().replace(',', '.').toDoubleOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (adding) R.string.station_add else R.string.station_edit)) },
        confirmButton = {
            TextButton(
                { onSave(Station(name.trim(), position!!.first, position.second, altitude!!)) },
                enabled = name.isNotBlank() && position != null && altitude != null,
            ) { Text(stringResource(R.string.station_save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.station_cancel)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Field(R.string.station_name, name) { name = it }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedButton({ if (permitted(context)) gps() else ask.launch(permissions) }, enabled = !busy) {
                        Text(stringResource(R.string.station_use_gps))
                    }
                    if (busy) CircularProgressIndicator()
                }
                OutlinedButton({
                    val (a, o) = position?.let { number(it.first) to number(it.second) } ?: (lat to lon)
                    PlaceOnMap.ask(StationDraft(form.index, name, a, o, alt), position)
                    onMap()
                }) { Text(stringResource(R.string.station_map)) }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!byLocator, { byLocator = false }, { Text(stringResource(R.string.station_coordinates)) })
                    FilterChip(byLocator, { byLocator = true }, { Text(stringResource(R.string.station_locator)) })
                }
                if (byLocator) Field(R.string.station_locator, locator, locator.isNotBlank() && position == null) { locator = it }
                else {
                    Field(R.string.station_latitude, lat, lat.isNotBlank() && parseAngle(lat, true) == null) { lat = it }
                    Field(R.string.station_longitude, lon, lon.isNotBlank() && parseAngle(lon, false) == null) { lon = it }
                }
                Field(R.string.station_altitude, alt, altitude == null, KeyboardType.Decimal) { alt = it }
            }
        },
    )
}

@Composable
private fun Field(label: Int, value: String, error: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) =
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), singleLine = true, isError = error,
        label = { Text(stringResource(label)) }, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
