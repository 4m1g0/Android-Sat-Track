package org.lizardapps.sat.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Doppler
import org.lizardapps.sat.core.Export
import org.lizardapps.sat.core.Look
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.PassPoint
import org.lizardapps.sat.core.Passes
import org.lizardapps.sat.core.Satellite
import org.lizardapps.sat.core.Station
import org.lizardapps.sat.core.Transmitter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DAY = 86_400_000L

/** Everything about one pass, calculated off the main thread. */
private class Details(
    val pass: Pass, val track: List<PassPoint>, val table: List<PassPoint>,
    val previousTca: Long?, val nextTca: Long?, val second: Station?, val mutual: List<LongRange>,
)

private class Loaded(val details: Details?)

private fun load(sat: Satellite, station: Station, second: Station?, mask: Double, tcaMs: Long): Details? {
    val margin = DAY / 8
    val pass = Passes.predict(sat, station, tcaMs - margin, tcaMs + margin, mask).minByOrNull { abs(it.tcaMs - tcaMs) } ?: return null
    fun track(stepMs: Long, most: Int) = Passes.track(sat, station, pass, (pass.durationMs / most).coerceAtLeast(stepMs))
    return Details(
        pass, track(10_000, 600), track(30_000, 500),
        Passes.predict(sat, station, pass.aosMs - 3 * DAY, pass.aosMs, mask).lastOrNull { it.losMs < pass.aosMs }?.tcaMs,
        Passes.predict(sat, station, pass.losMs, pass.losMs + 3 * DAY, mask).firstOrNull { it.aosMs > pass.losMs }?.tcaMs,
        second, second?.let { Passes.mutual(sat, station, it, pass.aosMs, pass.losMs, mask) }.orEmpty(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PassScreen(nav: Nav, noradId: Int, tcaMs: Long) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val sat = catalog.all[noradId]
    var tca by rememberSaveable(tcaMs) { mutableLongStateOf(tcaMs) }
    val station = Prefs.station
    val second = prefs.secondStation?.let { prefs.stations.getOrNull(it) }
    val loaded by produceState<Loaded?>(null, sat, station, second, prefs.mask, tca) {
        value = sat?.let { withContext(Dispatchers.Default) { Loaded(load(it, station, second, prefs.mask, tca)) } }
    }
    val favourite = noradId in prefs.favourites
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(sat?.name ?: noradId.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.passes_back)) } },
            actions = {
                HelpButton()
                IconButton({ Prefs.update { it.copy(favourites = if (favourite) it.favourites - noradId else it.favourites + noradId) } }) {
                    Icon(if (favourite) Icons.Filled.Star else Icons.Outlined.StarOutline, stringResource(R.string.passes_favourite),
                        tint = if (favourite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
        val details = loaded?.details
        when {
            sat == null -> Message(stringResource(R.string.passes_missing, noradId))
            loaded == null -> Message(stringResource(R.string.passes_computing))
            details == null -> Message(stringResource(R.string.passes_gone))
            else -> PassDetails(nav, sat, station, details) { tca = it }
        }
    }
}

@Composable
private fun Message(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text(text, textAlign = TextAlign.Center) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PassDetails(nav: Nav, sat: Satellite, station: Station, details: Details, onPass: (Long) -> Unit) {
    val context = LocalContext.current
    val pass = details.pass
    val color = satelliteColor(sat.id)
    val radios by Radios.flow.collectAsStateWithLifecycle()
    val transmitters = radios[sat.id].orEmpty().filter { it.downlinkLow != null }
    var chosen by rememberSaveable(sat.id) { mutableStateOf<String?>(null) }
    var typed by rememberSaveable(sat.id) { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Empty id: the frequency typed by the user.
    val transmitter = if (chosen == "") null else transmitters.find { it.id == chosen } ?: transmitters.firstOrNull()
    val downlink = if (transmitter != null) centre(transmitter)
        else typed.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 100_000 }?.let { (it * 1e6).toLong() }
    val uplink = transmitter?.let { t -> downlink?.let { Doppler.transponderUplink(t, it) } ?: t.uplinkLow }
    val wide = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ details.previousTca?.let(onPass) }, enabled = details.previousTca != null) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.passes_previous_pass))
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(dayTime(pass.aosMs), style = MaterialTheme.typography.titleSmall)
                    CountdownTitle(pass)
                    Text(passWords(pass), color = elevationColor(pass.maxEl), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.next_look, hm(pass.aosMs), direction(pass.aosAz), hm(pass.losMs), direction(pass.losAz)),
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
                IconButton({ details.nextTca?.let(onPass) }, enabled = details.nextTca != null) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(R.string.passes_next_pass))
                }
            }
            if (pass.elementsAgeDays > STALE_DAYS) {
                Text(stringResource(R.string.passes_stale, STALE_DAYS.toInt()), wide, MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) {
                PassSky(sat, station, details, Modifier.widthIn(max = 420.dp).fillMaxWidth())
            }
        }
        item {
            Column(wide) {
                val tcaPoint = details.track.minByOrNull { abs(it.tMs - pass.tcaMs) }
                Cells(stringResource(R.string.passes_time), stringResource(R.string.passes_azimuth), stringResource(R.string.passes_elevation),
                    stringResource(R.string.passes_range), "")
                for ((name, p) in listOf(
                    stringResource(R.string.passes_rises) to details.track.firstOrNull(), stringResource(R.string.passes_highest) to tcaPoint,
                    stringResource(R.string.passes_sets) to details.track.lastOrNull())) {
                    if (p != null) Cells(hms(p.tMs), azimuth(p.look), degrees(p.look.el), km(p.look.range), name)
                }
            }
            Column(wide) {
                Fact(stringResource(R.string.passes_max_elevation), degrees(pass.maxEl), elevationColor(pass.maxEl))
                Fact(stringResource(R.string.passes_duration),
                    if (pass.continuous) stringResource(R.string.passes_continuous) else duration(pass.durationMs))
                Fact(stringResource(R.string.passes_orbit), pass.orbit.toString())
                val sunlit = details.track.count { it.sunlit } * 100 / details.track.size.coerceAtLeast(1)
                Fact(stringResource(R.string.passes_sunlit),
                    "$sunlit %" + if (pass.visible) " · " + stringResource(R.string.passes_visible) else "")
                Text(dataAge(pass.elementsAgeDays), color = ageColor(pass.elementsAgeDays))
                details.second?.let { other ->
                    val windows = details.mutual.joinToString("\n") { "${hms(it.first)} – ${hms(it.last)} (${duration(it.last - it.first)})" }
                    Fact(stringResource(R.string.passes_mutual, other.name), windows.ifEmpty { stringResource(R.string.passes_mutual_none) })
                }
            }
        }
        item {
            Column(wide) {
                FrequencyChoice(transmitters, transmitter, typed, { chosen = it }) { typed = it }
                if (downlink != null) Text(stringResource(R.string.passes_doppler_hint), Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PassCharts(details.track, downlink, color, Modifier.fillMaxWidth())
            }
        }
        item {
            Column(wide, Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.passes_do), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalButton({ nav.showInGlobe(sat.id, pass) }) { Text(stringResource(R.string.passes_globe)) }
                    FilledTonalButton({ addToCalendar(context, pass, station) }) { Text(stringResource(R.string.passes_calendar)) }
                    if (hasStationHardware()) FilledTonalButton({ nav.control(sat.id) }) { Text(stringResource(R.string.passes_control)) }
                    OutlinedButton({ shareText(context, Export.passText(pass, station, zone().id)) }) { Text(stringResource(R.string.passes_share_text)) }
                    var more by remember { mutableStateOf(false) }
                    Box {
                        TextButton({ more = true }) { Text(stringResource(R.string.passes_more)) }
                        val file = "${sat.name} ${pass.aosMs / 1000}"
                        DropdownMenu(more, { more = false }) {
                            if (!hasStationHardware()) DropdownMenuItem({ Text(stringResource(R.string.passes_control)) }, { more = false; nav.control(sat.id) })
                            DropdownMenuItem({ Text(stringResource(R.string.passes_share_csv)) }, {
                                more = false
                                shareFile(context, "$file.csv", "text/csv", Export.passCsv(details.table, downlink, uplink))
                            })
                            DropdownMenuItem({ Text(stringResource(R.string.passes_share_ics)) }, {
                                more = false
                                shareFile(context, "$file.ics", "text/calendar", Export.ics(listOf(pass), station))
                            })
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.passes_table), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (expanded) {
                Cells(stringResource(R.string.passes_time), stringResource(R.string.passes_azimuth), stringResource(R.string.passes_elevation),
                    stringResource(R.string.passes_range), stringResource(R.string.passes_tune), Modifier.padding(horizontal = 16.dp))
            }
        }
        if (expanded) items(details.table) { p ->
            val tune = downlink?.let { String.format(Locale.ROOT, "%.4f", Doppler.downlink(it.toDouble(), p.look.rangeRate) / 1e6) } ?: "—"
            Cells(hms(p.tMs), degrees(p.look.az), degrees(p.look.el), km(p.look.range), tune, Modifier.padding(horizontal = 16.dp))
        }
    }
}

private fun centre(t: Transmitter) = t.downlinkLow?.let { low -> t.downlinkHigh?.let { (low + it) / 2 } ?: low }
private fun degrees(angle: Double) = "${angle.roundToInt()}°"
private fun azimuth(look: Look) = "${degrees(look.az)} ${Astro.compass(look.az)}"
private fun km(range: Double) = "${range.roundToInt()} km"

@Composable
private fun CountdownTitle(pass: Pass) {
    val now by rememberNow()
    if (!pass.continuous) Text(countdownText(pass, now), style = MaterialTheme.typography.headlineSmall)
}

/** Sun and moon where they are during the pass, or at TCA; the satellite only while the pass lasts. */
@Composable
private fun PassSky(sat: Satellite, station: Station, details: Details, modifier: Modifier) {
    val pass = details.pass
    val now by rememberNow(250)
    val running = now in pass.aosMs..pass.losMs
    val color = satelliteColor(sat.id)
    val paths = remember(details) { listOf(SkyPath(details.track, color)) }
    val sunName = stringResource(R.string.passes_sun)
    val moonName = stringResource(R.string.passes_moon)
    val at = (if (running) now else pass.tcaMs)
    // Sun and moon hardly move: once a minute is enough.
    val bodies = remember(at / 60_000, station) {
        val t = at.toDouble()
        listOf(
            SkyMark(-1, sunName, Astro.lookAtBody(station, Astro.sun(t), t), Color(0xFFFFD54F)),
            SkyMark(-2, moonName, Astro.lookAtBody(station, Astro.moon(t), t), Color(0xFFCFD8DC)),
        )
    }
    val here = if (running) sat.look(station, now) else null
    PolarPlot(modifier, paths, if (here == null) bodies else bodies + SkyMark(sat.id, sat.name, here, color, true), mask = Prefs.now.mask)
}

@Composable
private fun Cells(time: String, azimuth: String, elevation: String, range: String, last: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val style = MaterialTheme.typography.bodySmall
        Text(last, Modifier.weight(1.3f), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(time, Modifier.weight(1.2f), style = style)
        Text(azimuth, Modifier.weight(1.2f), style = style, textAlign = TextAlign.End)
        Text(elevation, Modifier.weight(0.8f), style = style, textAlign = TextAlign.End)
        Text(range, Modifier.weight(1.2f), style = style, textAlign = TextAlign.End)
    }
}

@Composable
private fun Fact(label: String, value: String, color: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, color = color, textAlign = TextAlign.End)
    }
}

@Composable
private fun FrequencyChoice(
    transmitters: List<Transmitter>, selected: Transmitter?, typed: String, onChoose: (String) -> Unit, onType: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    fun label(t: Transmitter) = listOfNotNull(centre(t)?.let(::mhz), t.mode.ifEmpty { null }, t.description).joinToString(" · ")
    if (transmitters.isNotEmpty()) Box {
        val other = stringResource(R.string.passes_other_frequency)
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) {
            Text(selected?.let(::label) ?: other, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(open, { open = false }) {
            for (t in transmitters) DropdownMenuItem({ Text(label(t)) }, { open = false; onChoose(t.id) })
            DropdownMenuItem({ Text(other) }, { open = false; onChoose("") })
        }
    }
    if (selected == null) {
        OutlinedTextField(typed, onType, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.passes_frequency_mhz)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
}

private fun addToCalendar(context: Context, pass: Pass, station: Station) {
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, pass.aosMs)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, pass.losMs)
        .putExtra(CalendarContract.Events.TITLE, "${pass.name} ${pass.maxEl.roundToInt()}°")
        .putExtra(CalendarContract.Events.DESCRIPTION, Export.passText(pass, station, zone().id))
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.passes_no_calendar, Toast.LENGTH_LONG).show()
    }
}
