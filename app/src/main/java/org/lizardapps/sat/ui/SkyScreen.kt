package org.lizardapps.sat.ui

import android.hardware.SensorManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Look
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Passes
import org.lizardapps.sat.core.Satellite
import org.lizardapps.sat.core.Station
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val MAX_MARKS = 60

private data class Above(val id: Int, val name: String, val look: Look, val rising: Boolean, val losMs: Long?)
private data class Sky(val above: List<Above> = emptyList(), val total: Int = 0, val sun: Look? = null, val moon: Look? = null)
private data class Target(val name: String, val look: Look, val pass: Pass?, val path: SkyPath?)

@Composable
fun SkyScreen(nav: Nav) {
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val selected by Selection.flow.collectAsStateWithLifecycle()
    var compass by rememberSaveable { mutableStateOf(false) }
    var point by rememberSaveable { mutableStateOf(false) }
    var topEdge by rememberSaveable { mutableStateOf(false) }
    val station = prefs.stations.getOrNull(prefs.station) ?: prefs.stations.first()
    val reading by rememberCompass(compass || point)
    val selectedSat = selected?.let { catalog.all[it] }
    val sky = rememberSky(catalog.shown, station, prefs.mask)
    val target = rememberTarget(selectedSat, station, prefs.mask)
    if (point) KeepScreenOn(true)
    LaunchedEffect(SkyRequest.point) {
        if (!SkyRequest.point) return@LaunchedEffect
        point = true
        SkyRequest.point = false
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            ViewPicker(nav, Modifier.weight(1f, fill = false))
            Spacer(Modifier.weight(1f))
            FilterChip(compass, { compass = !compass }, { Text(stringResource(R.string.station_sky_compass)) })
            FilterChip(point, { point = !point }, { Text(stringResource(R.string.station_sky_point)) })
        }
        LazyColumn(Modifier.weight(1f)) {
            if (!prefs.stationChosen) item {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(stringResource(R.string.station_sky_no_station, station.name), Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
                    TextButton({ nav.station() }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(R.string.station_title)) }
                }
            }
            item {
                if (point) Pointing(target, reading, station, topEdge) { topEdge = it }
                else {
                    val marks = sky.above.map { SkyMark(it.id, it.name, it.look, satelliteColor(it.id), it.id == selected) } + listOfNotNull(
                        sky.sun?.let { SkyMark(-1, stringResource(R.string.station_sun), it, Color(0xFFFFE14B)) },
                        sky.moon?.let { SkyMark(-2, stringResource(R.string.station_moon), it, Color(0xFFD8DEE8)) },
                    )
                    PolarPlot(
                        Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp), listOfNotNull(target?.path), marks,
                        heading = if (compass) reading?.heading(declination(station)) ?: 0f else 0f, mask = prefs.mask,
                        onPick = { if (it > 0) Selection.set(it) },
                    )
                }
            }
            if (compass && !point) item { CompassState(reading) }
            item {
                val text = when {
                    catalog.shown.isEmpty() -> stringResource(R.string.station_sky_empty)
                    sky.total > MAX_MARKS -> stringResource(R.string.station_sky_truncated, MAX_MARKS, sky.total)
                    else -> stringResource(R.string.station_sky_count, sky.total)
                }
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    HelpButton()
                }
            }
            items(sky.above, key = { it.id }) { Row(nav, it, it.id == selected) }
        }
        TimeControls(Modifier.fillMaxWidth())
    }
}

@Composable
private fun rememberSky(shown: List<Satellite>, station: Station, mask: Double): Sky {
    val clock by Clock.flow.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val sky by produceState(Sky(), shown, station, mask, clock, owner) {
        val passes = HashMap<Int, Pass?>()
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val t = Clock.now(clock)
                value = withContext(Dispatchers.Default) {
                    val up = shown.mapNotNull { sat -> sat.look(station, t)?.takeIf { it.el >= mask }?.let { sat to it } }
                        .sortedByDescending { it.second.el }
                    val above = up.take(MAX_MARKS).map { (sat, look) ->
                        var pass = passes[sat.id]
                        if (pass == null || t !in pass.aosMs..pass.losMs) {
                            pass = Passes.predict(sat, station, t, t + 60_000, mask) { !isActive }.firstOrNull { t in it.aosMs..it.losMs }
                            passes[sat.id] = pass
                        }
                        val rising = (sat.look(station, t + 5000)?.el ?: look.el) > look.el
                        Above(sat.id, sat.name, look, rising, pass?.takeIf { !it.continuous }?.losMs)
                    }
                    val body = { teme: org.lizardapps.sat.core.Vec3 -> Astro.lookAtBody(station, teme, t.toDouble()).takeIf { it.el > 0 } }
                    Sky(above, up.size, body(Astro.sun(t.toDouble())), body(Astro.moon(t.toDouble())))
                }
                delay(if (shown.size <= 500) 1000 else if (shown.size <= 3000) 2000 else 5000)
            }
        }
    }
    return sky
}

/** The selected satellite now, with its pass in progress or the next one. */
@Composable
private fun rememberTarget(sat: Satellite?, station: Station, mask: Double): Target? {
    val now by rememberNow()
    val color = sat?.let { satelliteColor(it.id) } ?: Color.White
    val pass by produceState<Pair<Pass, SkyPath>?>(null, sat, station, mask) {
        value = null
        if (sat == null) return@produceState
        var searched: Long? = null
        while (true) {
            val t = Clock.now()
            val old = value?.first
            // Without a pass in the next day, or after a jump of the time, search again, but not each second.
            val stale = if (old != null) t > old.losMs || t < old.aosMs - 86_400_000 else searched.let { it == null || abs(t - it) > 600_000 }
            if (stale) {
                searched = t
                value = withContext(Dispatchers.Default) {
                    Passes.predict(sat, station, t, t + 86_400_000, mask).firstOrNull { it.losMs > t }?.let {
                        val points = Passes.track(sat, station, it, maxOf(10_000L, it.durationMs / 500))
                        it to SkyPath(points, color, sat.name)
                    }
                }
            }
            delay(1000)
        }
    }
    val look = sat?.look(station, now) ?: return null
    return Target(sat.name, look, pass?.first, pass?.second)
}

@Composable
private fun Row(nav: Nav, sat: Above, selected: Boolean) {
    val now by rememberNow()
    val motion = stringResource(if (sat.rising) R.string.station_rising else R.string.station_setting)
    val los = sat.losMs?.let { stringResource(R.string.station_los_in, duration(it - now)) } ?: stringResource(R.string.station_always_up)
    ListItem(
        headlineContent = { Text(sat.name, color = satelliteColor(sat.id), fontWeight = if (selected) FontWeight.Bold else null) },
        supportingContent = {
            Text(stringResource(R.string.station_look, sat.look.az.roundToInt(), Astro.compass(sat.look.az), sat.look.range.roundToInt()) +
                " · $motion · $los")
        },
        leadingContent = { Text("%.0f°".format(sat.look.el), style = MaterialTheme.typography.titleLarge, color = elevationColor(sat.look.el)) },
        trailingContent = if (!hasStationHardware()) null else {
            { IconButton({ nav.control(sat.id) }) { Icon(Icons.Outlined.Tune, stringResource(R.string.station_control_title)) } }
        },
        colors = if (!selected) ListItemDefaults.colors()
        else ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.clickable { Selection.set(sat.id) },
    )
}

@Composable
private fun CompassState(reading: CompassReading?) {
    val text = if (reading == null) stringResource(R.string.station_compass_none) else {
        val level = stringResource(
            when (reading.accuracy) {
                SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> R.string.station_accuracy_high
                SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> R.string.station_accuracy_medium
                else -> R.string.station_accuracy_low
            })
        val degrees = reading.errorDeg?.let { " (±%.0f°)".format(it) }.orEmpty()
        stringResource(R.string.station_accuracy, level + degrees) + "\n" + stringResource(R.string.station_compass_calibrate)
    }
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
}

/** Where the phone points against where the satellite is, readable at arm's length. */
@Composable
private fun Pointing(target: Target?, reading: CompassReading?, station: Station, topEdge: Boolean, onTopEdge: (Boolean) -> Unit) {
    val now by rememberNow()
    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!topEdge, { onTopEdge(false) }, { Text(stringResource(R.string.station_point_back)) })
            FilterChip(topEdge, { onTopEdge(true) }, { Text(stringResource(R.string.station_point_top)) })
        }
        if (target == null) {
            Text(stringResource(R.string.station_point_choose), Modifier.padding(24.dp), style = MaterialTheme.typography.titleMedium)
            return@Column
        }
        Text(target.name, style = MaterialTheme.typography.headlineSmall)
        target.pass?.let {
            val text = when {
                it.continuous -> stringResource(R.string.station_always_up)
                now < it.aosMs -> stringResource(R.string.station_aos_in, duration(it.aosMs - now))
                else -> stringResource(R.string.station_los_in, duration(it.losMs - now))
            }
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
        if (reading != null) {
            val (az, el) = reading.pointing(topEdge, declination(station))
            val dAz = (target.look.az - az + 540) % 360 - 180
            val dEl = target.look.el - el
            val off = separation(az, el, target.look.az, target.look.el)
            val good = off < 8
            val color = if (good) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface
            Spacer(Modifier.height(8.dp))
            Text(if (dAz >= 0) "%.0f° →".format(dAz) else "← %.0f°".format(-dAz), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = color)
            Text(if (dEl >= 0) "↑ %.0f°".format(dEl) else "↓ %.0f°".format(-dEl), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = color)
            Text(
                if (good) stringResource(R.string.station_point_on_target) else stringResource(R.string.station_point_off, off.roundToInt()),
                style = MaterialTheme.typography.headlineSmall, color = color,
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.station_point_phone, az.roundToInt() % 360, el.roundToInt()), style = MaterialTheme.typography.titleMedium)
        }
        Text(
            stringResource(R.string.station_point_satellite, target.look.az.roundToInt() % 360, target.look.el.roundToInt()),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary,
        )
        Text(stringResource(R.string.point_how), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        CompassState(reading)
    }
}

/** Angle between two directions of the sky, degrees: near the zenith a big error of azimuth is a small one. */
private fun separation(az1: Double, el1: Double, az2: Double, el2: Double): Double {
    val a = Math.toRadians(el1)
    val b = Math.toRadians(el2)
    return Math.toDegrees(acos((sin(a) * sin(b) + cos(a) * cos(b) * cos(Math.toRadians(az1 - az2))).coerceIn(-1.0, 1.0)))
}
