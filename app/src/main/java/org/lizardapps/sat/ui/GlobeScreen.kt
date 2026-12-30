package org.lizardapps.sat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Satellite
import kotlin.math.abs

private const val DAY_MS = 86_400_000L
private const val LEAD_MS = 30_000L

private val imageries = listOf(
    "offline" to R.string.globe_imagery_offline, "bluemarble" to R.string.globe_imagery_bluemarble,
    "satellite" to R.string.globe_imagery_satellite, "streets" to R.string.globe_imagery_streets, "dark" to R.string.globe_imagery_dark,
)
private val modes = listOf("3D" to R.string.globe_mode_3d, "2D" to R.string.globe_mode_2d, "COLUMBUS" to R.string.globe_mode_columbus)
private val amounts = listOf("none" to R.string.globe_none, "selected" to R.string.globe_selected, "all" to R.string.globe_all)
private val cameras = listOf(
    "free" to R.string.globe_camera_free, "follow" to R.string.globe_camera_follow, "station" to R.string.globe_camera_station,
    "sky" to R.string.globe_camera_sky, "home" to R.string.globe_camera_home,
)

/** The globe with its controls. [visible] false: under another screen, must not use the processor. */
@Composable
fun GlobeScreen(nav: Nav, visible: Boolean) {
    val web = remember { GlobeController() }
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val selected by Selection.flow.collectAsStateWithLifecycle()
    var allLabels by rememberSaveable { mutableStateOf(false) }
    var orbits by rememberSaveable { mutableStateOf("selected") }
    var footprints by rememberSaveable { mutableStateOf("selected") }
    var tracks by rememberSaveable { mutableStateOf(1) }
    var mode by rememberSaveable { mutableStateOf("3D") }
    var arc by rememberSaveable { mutableStateOf<LongArray?>(null) }   // satellite, AOS, LOS
    var layers by rememberSaveable { mutableStateOf(false) }

    val labels = if (!prefs.labels) "none" else if (allLabels) "all" else "selected"
    val passArc = arc?.takeIf { it[0] == selected?.toLong() }?.let { it[1]..it[2] }
    val options = GlobeOptions(prefs.imagery, prefs.lighting, labels, orbits, footprints, tracks, mode, passArc)

    val focus by Selection.focus.collectAsStateWithLifecycle()
    var focused by remember { mutableStateOf(focus) }
    LaunchedEffect(focus) {
        val wanted = focus
        if (wanted == null || wanted === focused) return@LaunchedEffect
        focused = wanted
        arc = wanted.arc?.let { longArrayOf(wanted.noradId.toLong(), it.first, it.last) }
        web.flyTo(wanted.noradId)
    }

    val asking by PlaceOnMap.asking.collectAsStateWithLifecycle()
    val overlay = rememberSaveableStateHolder()
    Box(Modifier.fillMaxSize()) {
        GlobeWeb(web, visible, options, selected, Modifier.fillMaxSize())
        // What was folded or dismissed is kept while other screens are over the globe.
        if (visible) overlay.SaveableStateProvider("overlay") {
            // The insets are read here: those of the parent are already consumed.
            val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).asPaddingValues()
            BoxWithConstraints(Modifier.fillMaxSize().padding(insets).padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 28.dp)) {
                asking?.let { a ->
                    PlacePanel(a, Modifier.align(Alignment.BottomCenter).widthIn(max = 520.dp), onLayers = { layers = true }) { use ->
                        val form = PlaceOnMap.finish(use)
                        if (form != null && form.index != StationDraft.WELCOME) nav.stationForm()
                    }
                    return@BoxWithConstraints
                }
                val landscape = maxWidth > maxHeight
                val sideWidth = 340.dp
                Column(
                    Modifier.align(Alignment.TopStart).then(if (landscape) Modifier.width(maxWidth - sideWidth - 8.dp) else Modifier.fillMaxWidth()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TopBar(nav, web, selected != null, spread = !landscape, onLayers = { layers = true })
                    Banners(nav, web)
                }
                val bottom = if (landscape) Modifier.align(Alignment.BottomEnd).width(sideWidth)
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                Column(bottom.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val catalog by Catalog.flow.collectAsStateWithLifecycle()
                    selected?.let { catalog.all[it] }?.let { sat ->
                        SatelliteCard(nav, web, sat) { pass ->
                            arc = longArrayOf(sat.id.toLong(), pass.aosMs, pass.losMs)
                            Clock.set(pass.aosMs - LEAD_MS)
                        }
                    }
                    if (selected == null) {
                        val store by PassStore.flow.collectAsStateWithLifecycle()
                        val now by rememberNow(10_000)
                        val next = if (now !in store.fromMs..store.toMs) null else headline(store.passes, now, prefs.favourites)
                        if (next != null) NextPassStrip(next) { nav.passes() }
                    }
                    TimeControls(Modifier.fillMaxWidth())
                }
            }
            if (layers) LayersSheet(
                options,
                onImagery = { value -> Prefs.update { it.copy(imagery = value) } },
                onMode = { mode = it },
                onLabels = { value -> allLabels = value == "all"; Prefs.update { it.copy(labels = value != "none") } },
                onOrbits = { orbits = it },
                onFootprints = { footprints = it },
                onTracks = { tracks = it },
                onLighting = { value -> Prefs.update { it.copy(lighting = value) } },
                onDismiss = { layers = false },
            )
        }
    }
}

/** Translucent panel over the globe. The content colour is explicit: a colour with alpha has none of its own. */
@Composable
internal fun GlobePanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Surface(
    modifier = modifier,
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
    contentColor = MaterialTheme.colorScheme.onSurface,
    content = content,
)

@Composable
private fun TopBar(nav: Nav, web: GlobeController, hasSelection: Boolean, spread: Boolean, onLayers: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(if (spread) Modifier.fillMaxWidth() else Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = spread)) { GlobePanel { ViewPicker(nav) } }
        GlobePanel { IconButton(onLayers) { Icon(Icons.Outlined.Layers, stringResource(R.string.globe_layers)) } }
        GlobePanel {
            IconButton({ menu = true }) { Icon(Icons.Outlined.Videocam, stringResource(R.string.globe_camera)) }
            DropdownMenu(menu, { menu = false }) {
                for ((kind, label) in cameras) DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    enabled = kind != "follow" || hasSelection,
                    trailingIcon = { if (web.camera == kind) Icon(Icons.Outlined.Check, null) },
                    onClick = { menu = false; web.camera(kind) },
                )
            }
        }
    }
}

@Composable
private fun Banners(nav: Nav, web: GlobeController) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    var dismissed by rememberSaveable { mutableStateOf(false) }
    web.error?.let { error ->
        val text = when (error.problem) {
            GlobeProblem.NO_WEBVIEW -> stringResource(R.string.globe_no_webview)
            GlobeProblem.OLD_WEBVIEW -> stringResource(R.string.globe_old_webview)
            GlobeProblem.PAGE -> stringResource(R.string.globe_page_error, error.detail)
            GlobeProblem.CRASHED -> stringResource(R.string.globe_crashed)
        }
        val version = error.webViewVersion.ifEmpty { "?" }
        Banner(
            text + "\n" + stringResource(R.string.globe_webview_version, version),
            stringResource(if (error.problem == GlobeProblem.PAGE) R.string.globe_close else R.string.globe_retry),
        ) { if (error.problem == GlobeProblem.PAGE) web.error = null else web.retry() }
    }
    if (!prefs.stationChosen && !dismissed) {
        Banner(stringResource(R.string.globe_no_station), stringResource(R.string.globe_set_station), { dismissed = true }) { nav.station() }
    }
    if (catalog.all.isEmpty()) GlobePanel { DataProblem(missing = true) }
}

@Composable
private fun Banner(text: String, action: String, onDismiss: (() -> Unit)? = null, onAction: () -> Unit) = GlobePanel {
    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        TextButton(onAction) { Text(action) }
        if (onDismiss != null) IconButton(onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.globe_close)) }
    }
}

/** The satellite chosen, with what the station sees of it now. */
@Composable
private fun SatelliteCard(nav: Nav, web: GlobeController, sat: Satellite, onPass: (Pass) -> Unit) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val station = prefs.stations.getOrNull(prefs.station) ?: prefs.stations.first()
    val time = rememberNow()
    val now = time.value
    val state = remember(sat, station, now) { sat.now(station, now) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val pass = nextPass(sat, time)
    val countdown = when {
        pass == null -> stringResource(R.string.globe_no_pass)
        pass.continuous -> stringResource(R.string.globe_always_visible)
        now >= pass.aosMs -> stringResource(R.string.globe_los_in, duration(pass.losMs - now))
        else -> stringResource(R.string.globe_aos_in, duration(pass.aosMs - now))
    }

    // Looks for the pass before or after the present moment, ten days at most.
    val scope = rememberCoroutineScope()
    val search = remember { mutableStateOf<Job?>(null) }
    fun jump(forward: Boolean) {
        search.value?.cancel()
        search.value = scope.launch {
            val t = Clock.now()
            val passes = PassStore.of(sat.id, if (forward) t else t - 10 * DAY_MS, if (forward) t + 10 * DAY_MS else t)
                .filter { it.maxEl >= Prefs.now.minMaxEl }
            val found = if (forward) passes.firstOrNull { it.aosMs - LEAD_MS > t + 5000 } else passes.lastOrNull { it.aosMs < t }
            if (found != null) onPass(found)
        }
    }

    GlobePanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, bottom = if (expanded) 4.dp else 0.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { web.flyTo(sat.id) }.padding(vertical = 4.dp)) {
                    Text(
                        sat.name, color = satelliteColor(sat.id), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!expanded) Text(
                        state?.let { "%.0f° · %s".format(it.look.el, countdown) } ?: stringResource(R.string.globe_no_position),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    )
                }
                IconButton({ expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                        stringResource(if (expanded) R.string.globe_collapse else R.string.globe_expand),
                    )
                }
                HelpButton()
                IconButton({ Selection.set(null) }) { Icon(Icons.Outlined.Close, stringResource(R.string.globe_close)) }
            }
            if (!expanded) return@Column
            if (state == null) Text(stringResource(R.string.globe_no_position), style = MaterialTheme.typography.bodyMedium)
            else {
                Values(
                    R.string.globe_elevation to "%.1f°".format(state.look.el),
                    R.string.globe_azimuth to "%.1f° %s".format(state.look.az, Astro.compass(state.look.az)),
                    R.string.globe_range to "%.0f km".format(state.look.range),
                )
                Values(
                    R.string.globe_height to "%.0f km".format(state.ground.altKm),
                    R.string.globe_speed to "%.2f km/s".format(state.speed),
                    R.string.globe_light to stringResource(if (state.sunlit) R.string.globe_sunlit else R.string.globe_eclipse),
                )
                Values(
                    R.string.globe_subpoint to "%.1f°, %.1f°".format(state.ground.lat, state.ground.lon),
                    R.string.globe_orbit to state.orbit.toString(),
                    R.string.globe_age to abs((now - sat.elements.epochMs) / DAY_MS).let { stringResource(R.string.globe_days, it) },
                    lastColor = ageColor(abs((now - sat.elements.epochMs) / DAY_MS)),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(countdown, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                IconButton({ jump(false) }) { Icon(Icons.Outlined.SkipPrevious, stringResource(R.string.globe_previous_pass)) }
                IconButton({ jump(true) }) { Icon(Icons.Outlined.SkipNext, stringResource(R.string.globe_next_pass)) }
                TextButton({ nav.satellite(sat.id) }) { Text(stringResource(R.string.globe_details)) }
            }
        }
    }
}

@Composable
private fun Values(vararg values: Pair<Int, String>, lastColor: Color? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp, end = 8.dp)) {
        values.forEachIndexed { i, (label, value) ->
            Column(Modifier.weight(1f)) {
                Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    value, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    color = lastColor?.takeIf { i == values.lastIndex } ?: MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** The pass in progress or the next one: from the list already calculated if it covers the moment, calculated here if not. */
@Composable
private fun nextPass(sat: Satellite, time: State<Long>): Pass? {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val store by PassStore.flow.collectAsStateWithLifecycle()
    val now = time.value
    val stored = if (now in store.fromMs..store.toMs) store.passes.firstOrNull { it.noradId == sat.id && it.losMs > now } else null
    val missing by rememberUpdatedState(stored == null)
    var own by remember { mutableStateOf<Pair<Int, Pass?>?>(null) }
    LaunchedEffect(sat, prefs.station, prefs.stations, prefs.mask, prefs.minMaxEl) {
        var valid = LongRange.EMPTY
        // The flow is conflated while a calculation runs, so a fast clock does not cancel it again and again.
        snapshotFlow { time.value to missing }.collect { (t, needed) ->
            if (needed && t !in valid) {
                val pass = PassStore.of(sat.id, t, t + 2 * DAY_MS).firstOrNull { it.maxEl >= prefs.minMaxEl && it.losMs > t }
                valid = t..(pass?.losMs ?: (t + DAY_MS))
                own = sat.id to pass
            }
        }
    }
    return stored ?: own?.takeIf { it.first == sat.id }?.second?.takeIf { it.losMs > now }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayersSheet(
    options: GlobeOptions,
    onImagery: (String) -> Unit,
    onMode: (String) -> Unit,
    onLabels: (String) -> Unit,
    onOrbits: (String) -> Unit,
    onFootprints: (String) -> Unit,
    onTracks: (Int) -> Unit,
    onLighting: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) = ModalBottomSheet(onDismiss) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
        Choice(R.string.globe_imagery, imageries, options.imagery, onImagery)
        Choice(R.string.globe_mode, modes, options.mode, onMode)
        Choice(R.string.globe_labels, amounts, options.labels, onLabels)
        Choice(R.string.globe_orbits, amounts, options.orbits, onOrbits)
        Choice(R.string.globe_footprints, amounts, options.footprints, onFootprints)
        Text(stringResource(R.string.globe_tracks, options.tracks), style = MaterialTheme.typography.titleSmall)
        Slider(options.tracks.toFloat(), { onTracks(Math.round(it)) }, valueRange = 0f..5f, steps = 4)
        Row(Modifier.fillMaxWidth().padding(bottom = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.globe_lighting), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(options.lighting, onLighting)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choice(title: Int, choices: List<Pair<String, Int>>, value: String, onChoose: (String) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    FlowRow(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, label) in choices) FilterChip(value == key, { onChoose(key) }, { Text(stringResource(label)) })
    }
}
