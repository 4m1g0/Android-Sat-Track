package org.lizardapps.sat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.data.Tracker
import org.lizardapps.sat.core.Look
import org.lizardapps.sat.core.Transmitter
import kotlin.math.roundToInt

/** Somebody who has a rotator or a radio wrote its address: only they see the controls everywhere. */
@Composable
internal fun hasStationHardware(): Boolean {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    return prefs.rotatorHost.isNotBlank() || prefs.rigHost.isNotBlank()
}

@Composable
fun ControlScreen(nav: Nav, noradId: Int?) {
    val state by Tracker.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val radios by Radios.flow.collectAsStateWithLifecycle()
    val clock by Clock.flow.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    // What the screen was opened for; without it, what was being tracked or what is selected.
    // Once: coming back to the screen must not undo a satellite chosen in it, which would also stop the tracking.
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) (noradId ?: state.noradId ?: Selection.flow.value)?.let { Tracker.select(it, state.transmitterId) }
        opened = true
    }

    val sat = state.noradId?.let { catalog.all[it] }
    val transmitters = state.noradId?.let { radios[it] }.orEmpty()
    val transmitter = transmitters.find { it.id == state.transmitterId }
    LaunchedEffect(state.noradId, transmitters, state.transmitterId) {
        if (transmitter == null) transmitters.firstOrNull { it.downlinkLow != null }?.let { Tracker.select(state.noradId, it.id) }
    }
    val station = prefs.stations.getOrNull(prefs.station) ?: prefs.stations.first()
    val look = sat?.look(station, now)

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        StationTopBar(stringResource(R.string.station_control_title), nav)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp)) {
            if (!clock.live) Text(stringResource(R.string.station_control_real_time), color = MaterialTheme.colorScheme.secondary)
            OutlinedButton({ choosing = true }, Modifier.fillMaxWidth().height(48.dp)) {
                Text(sat?.name ?: stringResource(R.string.station_control_choose))
            }
            if (sat != null) {
                TransmitterPicker(transmitters, transmitter)
                if (look != null) Text(
                    stringResource(R.string.station_control_look, look.az.roundToInt() % 360, look.el.roundToInt(), look.range.roundToInt()),
                    style = MaterialTheme.typography.titleMedium, color = elevationColor(look.el),
                )
                if (transmitter != null && look != null) Frequencies(transmitter, look, state)
            }
            if (hasStationHardware()) {
                Rotator(nav, state)
                Radio(nav, state)
            } else Section(null) {
                Text(stringResource(R.string.control_none))
                Button({ nav.settings() }) { Text(stringResource(R.string.control_set_up)) }
            }
        }
        if (hasStationHardware()) Button(
            { Tracker.stop() }, Modifier.fillMaxWidth().padding(12.dp).height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text(stringResource(R.string.station_stop), style = MaterialTheme.typography.titleLarge) }
    }
    if (choosing) SatelliteDialog({ choosing = false }) { Tracker.select(it, null); Selection.set(it); choosing = false }
}

@Composable
private fun SatelliteDialog(onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    val favourites = Prefs.now.favourites
    val list = remember(query) {
        val source = if (query.isBlank()) (favourites.mapNotNull { Catalog.satellite(it) } + Catalog.now.shown).distinctBy { it.id }
        else Catalog.now.all.values.filter { it.name.contains(query, true) || it.id.toString() == query.trim() }.sortedBy { it.name }
        source.take(200)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.station_cancel)) } },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.station_search)) })
                LazyColumn {
                    items(list, key = { it.id }) {
                        Text(it.name, Modifier.fillMaxWidth().clickable { onPick(it.id) }.padding(vertical = 14.dp))
                    }
                }
            }
        },
    )
}

@Composable
private fun TransmitterPicker(transmitters: List<Transmitter>, chosen: Transmitter?) {
    var open by remember { mutableStateOf(false) }
    if (transmitters.isEmpty()) return Text(stringResource(R.string.station_no_transmitters), style = MaterialTheme.typography.bodyMedium)
    OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text(chosen?.description ?: stringResource(R.string.station_transmitter)) }
    DropdownMenu(open, { open = false }) {
        for (t in transmitters) DropdownMenuItem(
            { Text(listOfNotNull(t.description, t.downlinkLow?.let { mhz(it) }, t.mode.ifBlank { null }).joinToString(" · ")) },
            { Tracker.select(t.noradId, t.id); open = false },
        )
    }
}

@Composable
private fun Frequencies(t: Transmitter, look: Look, state: Tracker.State) = Section(null) {
    val (rx, tx) = Tracker.frequencies(t, look.rangeRate, state.downOffset, state.upOffset)
    if (rx != null) Frequency(R.string.station_downlink, rx, t.mode, state.downOffset) { Tracker.offsets(it, state.upOffset) }
    if (tx != null) Frequency(R.string.station_uplink, tx, t.uplinkMode, state.upOffset) { Tracker.offsets(state.downOffset, it) }
}

@Composable
private fun Frequency(label: Int, hz: Long, mode: String, offset: Long, onOffset: (Long) -> Unit) {
    Text(listOfNotNull(stringResource(label), mode.ifBlank { null }).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
    Text(mhz(hz), fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (step in longArrayOf(-1000, -100, 100, 1000)) OutlinedButton({ onOffset(offset + step) }, Modifier.height(48.dp)) {
            Text("%+d".format(step))
        }
    }
    TextButton({ onOffset(0) }, enabled = offset != 0L) { Text(stringResource(R.string.station_offset, offset)) }
}

@Composable
private fun Section(title: Int?, content: @Composable ColumnScope.() -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(12.dp), Arrangement.spacedBy(4.dp)) {
        if (title != null) Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun Connection(nav: Nav, host: String, port: Int, link: Tracker.Link, error: String?, connect: () -> Unit, disconnect: () -> Unit) {
    if (host.isBlank()) {
        TextButton({ nav.settings() }) { Text(stringResource(R.string.station_configure_host)) }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val status = when (link) {
            Tracker.Link.OFF -> R.string.station_disconnected
            Tracker.Link.CONNECTING -> R.string.station_connecting
            Tracker.Link.ON -> R.string.station_connected
        }
        Column(Modifier.weight(1f)) {
            Text("$host:$port", style = MaterialTheme.typography.bodySmall)
            Text(stringResource(status))
        }
        // While it retries, the link is off between attempts: an error means that it is still trying.
        if (link == Tracker.Link.OFF && error == null) Button(connect) { Text(stringResource(R.string.station_connect)) }
        else OutlinedButton(disconnect) { Text(stringResource(R.string.station_disconnect)) }
    }
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Toggle(label: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }

@Composable
private fun <T> Choices(label: Int, values: List<T>, chosen: T, text: (T) -> String, onChoose: (T) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (v in values) FilterChip(v == chosen, { onChoose(v) }, { Text(text(v)) })
    }
}

@Composable
private fun Rotator(nav: Nav, state: Tracker.State) = Section(R.string.station_rotator) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    Connection(nav, prefs.rotatorHost, prefs.rotatorPort, state.rotator, state.rotatorError, Tracker::connectRotator, Tracker::disconnectRotator)
    val angles: @Composable (Pair<Double, Double>?) -> String = {
        it?.let { (az, el) -> "Az %.1f°  El %.1f°".format(az, el) } ?: "—"
    }
    Text(stringResource(R.string.station_target, angles(state.target)), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.station_actual, angles(state.position)), style = MaterialTheme.typography.titleMedium)
    Toggle(R.string.station_engage, state.tracking, state.tracking || (state.rotator == Tracker.Link.ON && state.noradId != null), Tracker::track)
    val status = when (state.status) {
        Tracker.RotatorStatus.IDLE -> null
        Tracker.RotatorStatus.WAITING -> R.string.station_status_waiting
        Tracker.RotatorStatus.TRACKING -> R.string.station_status_tracking
        Tracker.RotatorStatus.FINISHED -> R.string.station_status_finished
        Tracker.RotatorStatus.NO_PASS -> R.string.station_status_no_pass
        Tracker.RotatorStatus.OUT_OF_RANGE -> R.string.station_status_out_of_range
    }
    if (status != null) Text(stringResource(status), color = MaterialTheme.colorScheme.secondary)
    Choices(R.string.station_threshold, listOf(0.5, 1.0, 2.0, 5.0, 10.0), state.threshold, { "$it°" }) { Tracker.rotatorOptions(it, state.park) }
    Toggle(R.string.station_park, state.park, true) { Tracker.rotatorOptions(state.threshold, it) }
}

@Composable
private fun Radio(nav: Nav, state: Tracker.State) = Section(R.string.station_radio) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    Connection(nav, prefs.rigHost, prefs.rigPort, state.rig, state.rigError, Tracker::connectRig, Tracker::disconnectRig)
    Text(stringResource(R.string.station_dial, state.rigHz?.let { mhz(it) } ?: "—"), style = MaterialTheme.typography.titleMedium)
    Toggle(R.string.station_tune, state.tuning, state.tuning || (state.rig == Tracker.Link.ON && state.transmitterId != null), Tracker::tune)
    Toggle(R.string.station_split, prefs.rigSplit, true) { on -> Prefs.update { it.copy(rigSplit = on) } }
    Choices(R.string.station_cycle, listOf(500L, 1000L, 2000L, 5000L), state.cycleMs, { "${it / 1000.0} s" }) {
        Tracker.rigOptions(it, state.minChangeHz)
    }
    Choices(R.string.station_min_change, listOf(1L, 10L, 50L, 100L, 500L), state.minChangeHz, { "$it Hz" }) { Tracker.rigOptions(state.cycleMs, it) }
}
