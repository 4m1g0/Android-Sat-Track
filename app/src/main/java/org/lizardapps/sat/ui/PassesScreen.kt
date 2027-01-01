package org.lizardapps.sat.ui

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewTimeline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Export
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.PassPoint
import org.lizardapps.sat.core.Passes
import org.lizardapps.sat.core.Station
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt

/** Predictions this far from the epoch of the elements are not to be trusted. */
internal const val STALE_DAYS = 10.0
private val windowHours = listOf(12, 24, 48, 72, 168)
private val thumbnails = LruCache<String, List<PassPoint>>(300)

@Composable
fun PassesScreen(nav: Nav) {
    val store by PassStore.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val radios by Radios.flow.collectAsStateWithLifecycle()
    val now = rememberNow()
    val station = Prefs.station

    var from by rememberSaveable { mutableStateOf<Long?>(null) }
    var timeline by rememberSaveable { mutableStateOf(false) }
    var onlyVisible by rememberSaveable { mutableStateOf(false) }
    var onlyFavourites by rememberSaveable { mutableStateOf(false) }
    var onlyDownlink by rememberSaveable { mutableStateOf(false) }
    var onlySelected by rememberSaveable { mutableStateOf(false) }
    val selected by Selection.flow.collectAsStateWithLifecycle()
    var filtering by remember { mutableStateOf(false) }
    LaunchedEffect(from) { PassStore.window(from) }
    val axis = rememberTimeAxis(from)

    val passes = remember(store.passes, onlyVisible, onlyFavourites, onlyDownlink, prefs.favourites, prefs.minMaxEl, radios, onlySelected, selected) {
        store.passes.filter { p ->
            p.maxEl >= prefs.minMaxEl && (!onlyVisible || p.visible) && (!onlyFavourites || p.noradId in prefs.favourites) &&
                (!onlyDownlink || radios[p.noradId].orEmpty().any { it.alive && it.downlinkLow != null }) &&
                (!onlySelected || p.noradId == selected)
        }.distinctBy { it.key }
    }
    val filtered = onlyVisible || onlyFavourites || onlyDownlink || onlySelected
    fun clearFilters() {
        onlyVisible = false
        onlyFavourites = false
        onlyDownlink = false
        onlySelected = false
        Prefs.update { it.copy(minMaxEl = 0.0) }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ViewPicker(nav) }
            IconButton({ timeline = !timeline }) {
                Icon(if (timeline) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.ViewTimeline,
                    stringResource(if (timeline) R.string.passes_show_list else R.string.passes_show_timeline))
            }
            IconButton({ filtering = true }) {
                BadgedBox({ if (filtered) Badge() }) { Icon(Icons.Outlined.FilterList, stringResource(R.string.passes_filter)) }
            }
            ShareMenu(passes, station)
            HelpButton()
        }
        DayBar(from, now) { from = it }
        if (store.busy) LinearProgressIndicator({ store.progress }, Modifier.fillMaxWidth())
        if (!prefs.stationChosen) Notice(stringResource(R.string.passes_no_station, station.name)) { nav.station() }
        if (store.truncated) Notice(stringResource(R.string.passes_truncated, PassStore.MAX_SATELLITES))
        if (catalog.all.isNotEmpty() && passes.any { it.elementsAgeDays > STALE_DAYS }) DataProblem(missing = false)

        when {
            catalog.all.isEmpty() -> DataProblem(missing = true)
            catalog.shown.isEmpty() -> Empty(stringResource(R.string.passes_no_satellites), stringResource(R.string.passes_sources)) { nav.sources() }
            passes.isEmpty() && store.busy -> Empty(stringResource(R.string.passes_computing))
            passes.isEmpty() && store.passes.isEmpty() && prefs.minMaxEl <= 0 -> Empty(stringResource(R.string.passes_none))
            passes.isEmpty() -> Empty(stringResource(R.string.passes_none_filtered, prefs.minMaxEl.roundToInt()),
                stringResource(R.string.passes_clear_filter), ::clearFilters)
            timeline -> PassTimeline(passes, store.fromMs, store.toMs, station, prefs.favourites, now, axis,
                { nav.pass(it) }, { nav.satellite(it) }, Modifier.weight(1f))
            else -> PassList(passes, now, prefs.favourites, station, from == null, nav)
        }
    }
    if (filtering) FilterSheet(
        onlyVisible, onlyFavourites, onlyDownlink,
        { onlyVisible = it }, { onlyFavourites = it }, { onlyDownlink = it }, ::clearFilters,
        onlySelected, if (selected != null || onlySelected) { it -> onlySelected = it } else null,
    ) { filtering = false }
}

@Composable
private fun PassList(passes: List<Pass>, now: State<Long>, favourites: Set<Int>, station: Station, fromNow: Boolean, nav: Nav) {
    val next by remember(passes, favourites) { derivedStateOf { headline(passes, now.value, favourites) } }
    val active by remember(passes) { derivedStateOf { passes.filter { now.value in it.aosMs..it.losMs }.mapTo(HashSet()) { it.key } } }
    val overlapping by produceState(emptySet<String>(), passes) {
        value = withContext(Dispatchers.Default) { Passes.conflicts(passes).flatMapTo(HashSet()) { listOf(it.first.key, it.second.key) } }
    }
    val (running, others) = passes.partition { it.key in active }
    val days = others.groupBy { day(it.aosMs) }
    val inProgress = stringResource(R.string.passes_in_progress)
    LazyColumn(Modifier.fillMaxSize()) {
        fun section(title: String, list: List<Pass>) {
            item(key = "header $title") {
                Text(title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall)
            }
            items(list, key = { it.key }) {
                PassRow(it, now, it.key in active, it.noradId in favourites, it.key in overlapping, station) { nav.pass(it) }
                HorizontalDivider()
            }
        }
        val first = next.takeIf { fromNow }
        if (first != null) item(key = "next") { NextPassCard(nav, first, now.value) }
        if (running.isNotEmpty()) section(inProgress, running)
        for ((title, list) in days) section(title, list)
    }
}

@Composable
private fun PassRow(pass: Pass, now: State<Long>, active: Boolean, favourite: Boolean, overlaps: Boolean, station: Station, onClick: () -> Unit) {
    val color = satelliteColor(pass.noradId)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val background = if (active) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier
    Column(Modifier.fillMaxWidth().then(background).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(pass, station)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(pass.name, Modifier.weight(1f, fill = false), color, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    val icon = Modifier.size(16.dp)
                    if (favourite) Icon(Icons.Filled.Star, stringResource(R.string.passes_favourite), icon, MaterialTheme.colorScheme.secondary)
                    if (pass.visible) Icon(Icons.Outlined.Visibility, stringResource(R.string.passes_visible), icon, muted)
                    if (overlaps) Icon(Icons.Outlined.Layers, stringResource(R.string.passes_overlap), icon, muted)
                    if (pass.elementsAgeDays > STALE_DAYS) {
                        Icon(Icons.Outlined.WarningAmber, stringResource(R.string.passes_stale_one), icon, ageColor(pass.elementsAgeDays))
                    }
                }
                val times = "${hms(pass.aosMs)} – ${hms(pass.losMs)} · ${duration(pass.durationMs)}"
                Text(if (pass.continuous) stringResource(R.string.passes_continuous) else times,
                    style = MaterialTheme.typography.bodyMedium)
                Text("${Astro.compass(pass.aosAz)} → ${Astro.compass(pass.tcaAz)} → ${Astro.compass(pass.losAz)}", color = muted, style = small)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${pass.maxEl.roundToInt()}°", color = elevationColor(pass.maxEl), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(qualityWord(pass.maxEl)), color = elevationColor(pass.maxEl), style = small)
                Countdown(pass, now, muted)
            }
        }
        if (active) LinearProgressIndicator(
            { ((now.value - pass.aosMs).toFloat() / pass.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
            Modifier.fillMaxWidth().padding(top = 6.dp), color,
        )
    }
}

/** Time to AOS, to LOS while it lasts, or since it ended. */
@Composable
internal fun countdownText(pass: Pass, nowMs: Long): String = when {
    nowMs < pass.aosMs -> stringResource(R.string.passes_in, duration(pass.aosMs - nowMs))
    nowMs <= pass.losMs -> stringResource(R.string.passes_los_in, duration(pass.losMs - nowMs))
    else -> stringResource(R.string.passes_ended, duration(nowMs - pass.losMs))
}

@Composable
private fun Countdown(pass: Pass, now: State<Long>, color: androidx.compose.ui.graphics.Color) {
    if (!pass.continuous) Text(countdownText(pass, now.value), color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Thumbnail(pass: Pass, station: Station) {
    val satellite = Catalog.satellite(pass.noradId)
    val key = "${pass.key} ${satellite?.elements?.epochMs} $station ${pass.aosMs}"
    val track by produceState(thumbnails[key].orEmpty(), key) {
        value = thumbnails[key] ?: withContext(Dispatchers.Default) {
            satellite?.let { Passes.track(it, station, pass, (pass.durationMs / 40).coerceAtLeast(10_000)) }.orEmpty()
        }.also { thumbnails.put(key, it) }
    }
    val color = satelliteColor(pass.noradId)
    val paths = remember(track, color) { listOf(SkyPath(track, color)) }
    PolarPlot(Modifier.size(56.dp), paths)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayBar(from: Long?, now: State<Long>, onChange: (Long?) -> Unit) {
    val zone = zone()
    fun dateOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    fun start(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
    var picking by remember { mutableStateOf(false) }
    val shown = from ?: now.value
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ onChange(start(dateOf(shown).minusDays(1))) }) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.passes_previous_day))
        }
        TextButton({ picking = true }, Modifier.weight(1f)) { Text(day(shown)) }
        IconButton({ onChange(start(dateOf(shown).plusDays(1))) }) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(R.string.passes_next_day))
        }
        TextButton({ onChange(null) }, enabled = from != null) { Text(stringResource(R.string.passes_now)) }
    }
    if (picking) {
        // The picker works with midnights of UTC.
        val picker = rememberDatePickerState(dateOf(shown).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    picking = false
                    picker.selectedDateMillis?.let { onChange(start(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())) }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(android.R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}

@Composable
private fun ShareMenu(passes: List<Pass>, station: Station) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    fun share(name: String, mime: String, build: () -> String) {
        open = false
        scope.launch { shareFile(context, name, mime, withContext(Dispatchers.Default) { build() }) }
    }
    Box {
        IconButton({ open = true }, enabled = passes.isNotEmpty()) { Icon(Icons.Outlined.Share, stringResource(R.string.passes_share)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(stringResource(R.string.passes_share_ics)) }, {
                share("passes.ics", "text/calendar") { Export.ics(passes, station) }
            })
            DropdownMenuItem({ Text(stringResource(R.string.passes_share_csv)) }, {
                share("passes.csv", "text/csv") { Export.csv(passes, station) }
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(
    onlyVisible: Boolean, onlyFavourites: Boolean, onlyDownlink: Boolean,
    setVisible: (Boolean) -> Unit, setFavourites: (Boolean) -> Unit, setDownlink: (Boolean) -> Unit,
    clear: () -> Unit, onlySelected: Boolean, setSelected: ((Boolean) -> Unit)?, onClose: () -> Unit,
) = ModalBottomSheet(onClose) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding()) {
        DegreeSlider(R.string.passes_min_elevation, prefs.minMaxEl, 80) { v -> Prefs.update { it.copy(minMaxEl = v) } }
        DegreeSlider(R.string.passes_mask, prefs.mask, 30) { v -> Prefs.update { it.copy(mask = v) } }
        Toggle(R.string.passes_only_visible, onlyVisible, setVisible)
        Toggle(R.string.passes_only_favourites, onlyFavourites, setFavourites)
        Toggle(R.string.passes_only_downlink, onlyDownlink, setDownlink)
        if (setSelected != null) Toggle(R.string.passes_only_selected, onlySelected, setSelected)
        Text(stringResource(R.string.passes_hours), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (hours in windowHours) FilterChip(prefs.passHours == hours, { Prefs.update { it.copy(passHours = hours) } },
                { Text(stringResource(R.string.passes_hours_value, hours)) })
        }
        TextButton(clear, Modifier.align(Alignment.End)) { Text(stringResource(R.string.passes_clear_filter)) }
    }
}

/** Saved when the finger is lifted: every change calculates the passes again. */
@Composable
private fun DegreeSlider(label: Int, value: Double, max: Int, onChange: (Double) -> Unit) {
    var shown by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Text(stringResource(label, shown.roundToInt()), style = MaterialTheme.typography.titleSmall)
    Slider(shown, { shown = it.roundToInt().toFloat() }, valueRange = 0f..max.toFloat(), onValueChangeFinished = { onChange(shown.toDouble()) })
}

@Composable
private fun Toggle(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
private fun Notice(text: String, onClick: (() -> Unit)? = null) {
    val tap = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick).padding(vertical = 10.dp)
    Text(text, Modifier.fillMaxWidth().then(tap).padding(horizontal = 16.dp, vertical = 4.dp), MaterialTheme.colorScheme.secondary,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Empty(text: String, action: String? = null, onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(text, textAlign = TextAlign.Center)
        if (action != null) Button(onClick, Modifier.padding(top = 16.dp)) { Text(action) }
    }
}
