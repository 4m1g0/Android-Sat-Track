package org.lizardapps.sat.ui

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Selection
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt

private val speeds = listOf(-1000, -100, -10, 1, 2, 5, 10, 30, 60, 100, 120, 300, 600, 1000)
private const val HOUR_MS = 3_600_000L
private const val SLIDER_HOURS = 12f

/** The time of the simulation and how to move it: one row, and the rest when it is touched. */
@Composable
fun TimeControls(modifier: Modifier = Modifier) {
    val clock by Clock.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val selected by Selection.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val now = rememberNow(if (!clock.live && abs(clock.rate) > 1) 200 else 1000).value
    val rate = if (clock.live) 1.0 else clock.rate
    var expanded by rememberSaveable { mutableStateOf(false) }
    var resume by rememberSaveable { mutableStateOf(1.0) }     // speed to return to after a pause
    var picking by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ Clock.live() }, enabled = !clock.live, colors = ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.tertiary)) {
                    Text(stringResource(if (clock.live) R.string.globe_live else R.string.globe_go_live), maxLines = 1)
                }
                Column(Modifier.weight(1f).clickable { expanded = !expanded }.padding(vertical = 6.dp)) {
                    Text(dayTime(now), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    val zoneName = if (prefs.utc) "UTC" else stringResource(R.string.globe_local_time)
                    val speed = if (clock.live) "" else if (rate == 0.0) " · " + stringResource(R.string.globe_paused) else " · %.0f×".format(rate)
                    // How far from the real time the simulation is.
                    val away = now - System.currentTimeMillis()
                    val offset = if (clock.live || abs(away) < 1000) "" else " · " + (if (away > 0) "+" else "−") + duration(away)
                    Text(zoneName + speed + offset, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton({
                    if (rate != 0.0) {
                        resume = rate
                        Clock.rate(0.0)
                    } else Clock.rate(resume)
                }) {
                    if (rate == 0.0) Icon(Icons.Outlined.PlayArrow, stringResource(R.string.globe_play))
                    else Icon(Icons.Outlined.Pause, stringResource(R.string.globe_pause))
                }
                IconButton({ expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                        stringResource(if (expanded) R.string.globe_collapse else R.string.globe_expand),
                    )
                }
            }
            if (!expanded) return@Column
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                IconButton({ picking = true }) { Icon(Icons.Outlined.CalendarMonth, stringResource(R.string.globe_pick_time)) }
                IconButton({ Clock.rate(if (rate == 0.0) -abs(resume) else -rate) }) {
                    Icon(
                        Icons.Outlined.FastRewind, stringResource(R.string.globe_reverse),
                        tint = if (rate < 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                for (speed in speeds) FilterChip(rate == speed.toDouble(), { Clock.rate(speed.toDouble()) }, { Text("$speed×") })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                val period = selected?.let { catalog.all[it] }?.elements?.periodMinutes
                val orbitMs = period?.let { (it * 60_000).toLong() }
                if (orbitMs != null) Step(stringResource(R.string.globe_minus_orbit), -orbitMs)
                Step("−10 min", -600_000)
                Step("−1 min", -60_000)
                Step("−10 s", -10_000)
                Step("+10 s", 10_000)
                Step("+1 min", 60_000)
                Step("+10 min", 600_000)
                if (orbitMs != null) Step(stringResource(R.string.globe_plus_orbit), orbitMs)
            }
            TimeSlider()
        }
    }
    if (picking) TimePickerDialogs(now, prefs.utc) { picking = false }
}

@Composable
private fun Step(label: String, deltaMs: Long) = TextButton({ Clock.set(Clock.now() + deltaMs) }) { Text(label, maxLines = 1) }

/** Moves up to 12 hours around the moment where the finger started, and returns to the centre when released. */
@Composable
private fun TimeSlider() {
    var hours by remember { mutableFloatStateOf(0f) }
    var start by remember { mutableStateOf<Pair<Long, Double>?>(null) }   // moment and speed before the drag
    Slider(
        value = hours,
        onValueChange = { value ->
            val from = start ?: (Clock.now() to Clock.flow.value.let { if (it.live) 1.0 else it.rate }).also { start = it }
            hours = value
            Clock.set(from.first + (value * HOUR_MS).toLong(), 0.0)
        },
        onValueChangeFinished = {
            start?.let { Clock.set(Clock.now(), it.second) }
            start = null
            hours = 0f
        },
        valueRange = -SLIDER_HOURS..SLIDER_HOURS,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    )
    Text(
        if (start == null) "±12 h" else "%+d min".format((hours * 60).roundToInt()),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
    )
}

/** First the date and then the time, in the zone of the preferences. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimePickerDialogs(initialMs: Long, utc: Boolean, onClose: () -> Unit) {
    val initial = remember { Instant.ofEpochMilli(initialMs).atZone(zone(utc)).toLocalDateTime() }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // The picker works with the midnight UTC of the date, whatever the zone.
    val date = rememberDatePickerState(
        initialSelectedDateMillis = initial.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        initialDisplayMode = if (landscape) DisplayMode.Input else DisplayMode.Picker,
    )
    val time = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    var second by rememberSaveable { mutableStateOf(false) }
    val cancel: @Composable () -> Unit = { TextButton(onClose) { Text(stringResource(R.string.globe_cancel)) } }
    if (!second) DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton({ second = true }, enabled = date.selectedDateMillis != null) { Text(stringResource(R.string.globe_next)) }
        },
        dismissButton = cancel,
    ) { DatePicker(date) }
    else AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton({
                date.selectedDateMillis?.let {
                    val day = LocalDate.ofEpochDay(it / 86_400_000)
                    Clock.set(day.atTime(LocalTime.of(time.hour, time.minute)).atZone(zone(utc)).toInstant().toEpochMilli())
                }
                onClose()
            }) { Text(stringResource(R.string.globe_ok)) }
        },
        dismissButton = cancel,
        title = { Text(if (utc) "UTC" else stringResource(R.string.globe_local_time)) },
        text = { TimeInput(time) },
    )
}
