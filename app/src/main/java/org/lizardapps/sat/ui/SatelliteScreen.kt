package org.lizardapps.sat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.data.Tinygs
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Doppler
import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.ElementsParser
import org.lizardapps.sat.core.Look
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Transmitter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

private const val DAY_MS = 86_400_000L
private const val PASS_DAYS = 3

@StringRes
private fun orbitType(e: Elements): Int {
    val a = semiMajorAxis(e)
    val apogee = a * (1 + e.eccentricity) - EARTH_RADIUS_KM
    // Drift of the node by the flattening of the Earth, degrees a day: sun-synchronous when it follows the sun.
    val p = a * (1 - e.eccentricity * e.eccentricity)
    val drift = -1.5 * e.meanMotion * 360 * 1.08263e-3 * (EARTH_RADIUS_KM / p).pow(2) * cos(e.inclination * PI / 180)
    return when {
        e.eccentricity > 0.25 -> R.string.catalog_type_heo
        abs(e.meanMotion - 1.0027) < 0.01 -> if (e.inclination < 15) R.string.catalog_type_geo else R.string.catalog_type_gso
        apogee < 2000 -> if (abs(drift - 0.9856) < 0.1) R.string.catalog_type_sso else R.string.catalog_type_leo
        apogee < 35_000 -> R.string.catalog_type_meo
        else -> R.string.catalog_type_high
    }
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
private fun Section(@StringRes title: Int) = Text(
    stringResource(title), Modifier.padding(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 4.dp),
    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Value(@StringRes label: Int, value: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
    Text(stringResource(label), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value)
}

@Composable
private fun Note(@StringRes text: Int) =
    Text(stringResource(text), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SatelliteScreen(nav: Nav, noradId: Int) {
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val radios by Radios.flow.collectAsStateWithLifecycle()
    val tinygs by Tinygs.flow.collectAsStateWithLifecycle()
    val clock by Clock.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val station = prefs.stations.getOrNull(prefs.station) ?: prefs.stations.first()
    val sat = catalog.all[noradId]
    val t by rememberNow()
    val now = remember(sat, station, t) { sat?.now(station, t) }
    var daysBack by rememberSaveable { mutableIntStateOf(PASS_DAYS) }
    var daysAhead by rememberSaveable { mutableIntStateOf(PASS_DAYS) }
    // The list of passes is not calculated again each second, only when the time of the simulation is changed.
    val anchor = remember(clock) { Clock.now(clock) }
    val passes by produceState<List<Pass>?>(null, sat?.elements, station, prefs.mask, anchor, daysBack, daysAhead) {
        value = if (sat == null) emptyList() else PassStore.of(noradId, anchor - daysBack * DAY_MS, anchor + daysAhead * DAY_MS)
    }
    var editing by remember { mutableStateOf<Transmitter?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var grouping by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    val favourite = noradId in prefs.favourites

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(12.dp).background(satelliteColor(noradId), CircleShape))
                        Text(sat?.name ?: "#$noradId", maxLines = 1)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.catalog_back)) }
                },
                actions = {
                    HelpButton()
                    IconButton(onClick = { toggleFavourite(noradId) }) {
                        Icon(
                            if (favourite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                            stringResource(if (favourite) R.string.catalog_favourite_remove else R.string.catalog_favourite_add),
                            tint = if (favourite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { inner ->
        if (sat == null) {
            Text(stringResource(R.string.catalog_missing, noradId), Modifier.padding(inner).padding(24.dp))
            return@Scaffold
        }
        val e = sat.elements
        LazyColumn(Modifier.fillMaxSize().padding(inner)) {
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { nav.showInGlobe(noradId) }) { Text(stringResource(R.string.catalog_show_globe)) }
                    OutlinedButton(onClick = { nav.control(noradId) }) { Text(stringResource(R.string.catalog_control)) }
                    if (catalog.bySource[Catalog.MANUAL].orEmpty().any { it.noradId == noradId }) OutlinedButton(onClick = { removing = true }) {
                        Text(stringResource(R.string.catalog_remove_manual))
                    }
                }
            }
            item {
                Section(R.string.catalog_live)
                if (now == null) Note(R.string.catalog_no_position)
                else {
                    val compass = Astro.compass(now.look.az)
                    Value(R.string.catalog_azimuth, "%.1f° %s".format(now.look.az, compass))
                    Value(R.string.catalog_elevation, "%.1f°".format(now.look.el))
                    Value(R.string.catalog_range, "%.0f km".format(now.look.range))
                    Value(R.string.catalog_range_rate, "%+.3f km/s".format(now.look.rangeRate))
                    Value(R.string.catalog_height, "%.0f km".format(now.ground.altKm))
                    Value(R.string.catalog_speed, "%.3f km/s".format(now.speed))
                    Value(R.string.catalog_footprint, "%.0f km".format(2 * Astro.footprintRadiusKm(now.ground.altKm)))
                    Value(
                        R.string.catalog_subpoint,
                        "%.2f°, %.2f° %s".format(now.ground.lat, now.ground.lon, Astro.toLocator(now.ground.lat, now.ground.lon)),
                    )
                    Value(R.string.catalog_light, stringResource(if (now.sunlit) R.string.catalog_sunlit else R.string.catalog_eclipse))
                    Value(R.string.catalog_orbit_number, now.orbit.toString())
                }
            }
            item {
                val a = semiMajorAxis(e)
                Section(R.string.catalog_orbit)
                Value(R.string.catalog_type, stringResource(orbitType(e)))
                Value(R.string.catalog_period, "%.1f min".format(e.periodMinutes))
                Value(R.string.catalog_apogee, "%.0f km".format(a * (1 + e.eccentricity) - EARTH_RADIUS_KM))
                Value(R.string.catalog_perigee, "%.0f km".format(a * (1 - e.eccentricity) - EARTH_RADIUS_KM))
                Value(R.string.catalog_inclination, "%.2f°".format(e.inclination))
                Value(R.string.catalog_eccentricity, "%.7f".format(e.eccentricity))
                if (e.intlDes.isNotEmpty()) Value(R.string.catalog_designator, e.intlDes)
            }
            item {
                Section(R.string.catalog_elements)
                val from = remember(catalog.bySource, e) {
                    catalog.sources.filter { s -> catalog.bySource[s.id].orEmpty().any { it.noradId == noradId && it.epochMs == e.epochMs } }
                }
                Value(R.string.catalog_from, from.map { sourceName(it) }.joinToString().ifEmpty { "—" })
                val epoch = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)
                Value(R.string.catalog_epoch, epoch.format(Instant.ofEpochMilli(e.epochMs.toLong())))
                val age = (System.currentTimeMillis() - e.epochMs) / DAY_MS
                Text(
                    stringResource(
                        when {
                            age < 3 -> R.string.catalog_age_fresh
                            age < 10 -> R.string.catalog_age_usable
                            else -> R.string.catalog_age_old
                        },
                        age,
                    ),
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp), color = ageColor(age),
                )
                ElementsText(context, e)
            }
            item {
                Section(R.string.catalog_next_passes)
                if (passes == null) Note(R.string.catalog_calculating)
                else if (passes!!.none { it.losMs >= anchor }) Note(R.string.catalog_no_passes)
            }
            passRows(nav, "next", passes.orEmpty().filter { it.losMs >= anchor })
            item { More { daysAhead += PASS_DAYS } }
            item { Section(R.string.catalog_previous_passes) }
            passRows(nav, "past", passes.orEmpty().filter { it.losMs < anchor }.asReversed())
            item { More { daysBack += PASS_DAYS } }
            item { Section(R.string.catalog_transmitters) }
            val transmitters = radios[noradId].orEmpty()
            if (transmitters.isEmpty()) item { Note(R.string.catalog_no_transmitters) }
            items(transmitters, key = { "tx/" + it.id }) { tx ->
                TransmitterCard(tx, now?.look?.takeIf { it.el > 0 }) { editing = tx }
            }
            item { TextButton(onClick = { adding = true }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.catalog_tx_new)) } }
            item {
                Section(R.string.catalog_links)
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(onClick = { open(context, "https://db.satnogs.org/satellite/$noradId") }) { Text("SatNOGS") }
                    TextButton(onClick = { open(context, "https://celestrak.org/satcat/table-satcat.php?CATNR=$noradId") }) { Text("Celestrak") }
                    tinygs[noradId]?.let { page -> TextButton(onClick = { open(context, page) }) { Text("TinyGS") } }
                }
                Section(R.string.catalog_groups)
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in prefs.groups.filter { noradId in it.members }) AssistChip(onClick = {
                        Prefs.update { p -> p.copy(groups = p.groups.map { if (it.id == g.id) it.copy(members = it.members - noradId) else it }) }
                    }, label = { Text(stringResource(R.string.catalog_group_leave, g.name)) })
                    TextButton(onClick = { grouping = true }) { Text(stringResource(R.string.catalog_add_to_group)) }
                }
            }
        }
    }
    if (adding) TransmitterDialog(noradId, null) { adding = false }
    editing?.let { TransmitterDialog(noradId, it) { editing = null } }
    if (grouping) AddToGroupDialog(setOf(noradId), onDismiss = { grouping = false })
    if (removing) ConfirmDialog(stringResource(R.string.catalog_delete_question, sat?.name ?: "#$noradId"), { removing = false }) {
        removing = false
        Catalog.removeManual(noradId)
    }
}

@Composable
private fun ElementsText(context: Context, e: Elements) {
    val text = remember(e) { ElementsParser.toTle(e) ?: ElementsParser.toOmmJson(e) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f))
        IconButton(onClick = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(e.name, text))
        }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.catalog_copy)) }
        IconButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, e.name))
        }) { Icon(Icons.Outlined.Share, stringResource(R.string.catalog_share)) }
    }
    SelectionContainer {
        Text(
            text, Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

private fun LazyListScope.passRows(nav: Nav, prefix: String, passes: List<Pass>) = items(passes, key = { "$prefix/${it.aosMs}" }) { p ->
    Row(
        Modifier.fillMaxWidth().clickable { nav.pass(p) }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (p.continuous) stringResource(R.string.catalog_continuous) else dayTime(p.aosMs))
            Text(
                "${duration(p.durationMs)} · ${Astro.compass(p.aosAz)} → ${Astro.compass(p.tcaAz)} → ${Astro.compass(p.losAz)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (p.visible) Icon(Icons.Outlined.Visibility, stringResource(R.string.catalog_visible), Modifier.size(18.dp))
        Text("${p.maxEl.roundToInt()}°", color = elevationColor(p.maxEl), style = MaterialTheme.typography.titleMedium)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun More(onClick: () -> Unit) =
    TextButton(onClick, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.catalog_more_days, PASS_DAYS)) }

private fun range(low: Long, high: Long?) = if (high == null || high == low) mhz(low) else "${mhz(low)} – ${mhz(high)}"

/** [look] is given only when the satellite is over the horizon: then the frequencies are shown corrected. */
@Composable
private fun TransmitterCard(tx: Transmitter, look: Look?, onEdit: () -> Unit) = Card(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
) {
    Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tx.description, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (tx.manual) IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, stringResource(R.string.catalog_tx_edit)) }
        }
        val details = listOfNotNull(
            tx.mode.ifEmpty { null },
            tx.uplinkMode.ifEmpty { null }?.let { "↑ $it" },
            tx.baud?.let { "%.0f Bd".format(it) },
            if (tx.inverting) stringResource(R.string.catalog_tx_inverting) else null,
            stringResource(if (tx.alive) R.string.catalog_tx_alive else R.string.catalog_tx_dead),
        )
        Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        tx.downlinkLow?.let { low ->
            Text("↓ " + range(low, tx.downlinkHigh))
            if (look != null) Text(
                stringResource(
                    R.string.catalog_tx_tune,
                    range(
                        Doppler.downlink(low.toDouble(), look.rangeRate).toLong(),
                        tx.downlinkHigh?.let { Doppler.downlink(it.toDouble(), look.rangeRate).toLong() },
                    ),
                ),
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
        tx.uplinkLow?.let { low ->
            Text("↑ " + range(low, tx.uplinkHigh))
            if (look != null) Text(
                stringResource(
                    R.string.catalog_tx_transmit,
                    range(
                        Doppler.uplink(low.toDouble(), look.rangeRate).toLong(),
                        tx.uplinkHigh?.let { Doppler.uplink(it.toDouble(), look.rangeRate).toLong() },
                    ),
                ),
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
