package org.androidsat.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.androidsat.app.data.Clock
import org.androidsat.app.data.Prefs
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

fun zone(utc: Boolean = Prefs.now.utc): ZoneId = if (utc) ZoneOffset.UTC else ZoneId.systemDefault()

private fun format(ms: Long, pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).withZone(zone()).format(Instant.ofEpochMilli(ms))
fun hms(ms: Long): String = format(ms, "HH:mm:ss")
fun hm(ms: Long): String = format(ms, "HH:mm")
fun day(ms: Long): String = format(ms, "EEE d MMM")
fun dayTime(ms: Long): String = format(ms, "EEE d MMM HH:mm:ss")

/** 4:05, 1:02:03, 2d 03:04. Without sign. */
fun duration(ms: Long): String {
    val s = abs(ms) / 1000
    return when {
        s >= 86_400 -> "%dd %02d:%02d".format(s / 86_400, s / 3600 % 24, s / 60 % 60)
        s >= 3600 -> "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else -> "%d:%02d".format(s / 60, s % 60)
    }
}

/** 145.825 000 MHz */
fun mhz(hz: Long): String = "%d.%03d %03d MHz".format(Locale.ROOT, hz / 1_000_000, hz / 1000 % 1000, hz % 1000)

/** The time of the simulation, read again every [everyMs]. */
@Composable
fun rememberNow(everyMs: Long = 1000): State<Long> {
    val clock by Clock.flow.collectAsStateWithLifecycle()
    val now = remember { mutableLongStateOf(Clock.now()) }
    LaunchedEffect(clock, everyMs) {
        while (true) { now.longValue = Clock.now(clock); delay(everyMs) }
    }
    return now
}
