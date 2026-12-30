package org.lizardapps.sat.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lizardapps.sat.R
import kotlin.math.floor

private val terms = listOf(
    R.string.help_elevation to R.string.help_elevation_text, R.string.help_azimuth to R.string.help_azimuth_text,
    R.string.help_rises to R.string.help_rises_text, R.string.help_highest to R.string.help_highest_text,
    R.string.help_data to R.string.help_data_text, R.string.help_doppler to R.string.help_doppler_text,
    R.string.help_footprint to R.string.help_footprint_text,
)

/** ⓘ: what the words of the screens mean, in one place. */
@Composable
fun HelpButton(modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton({ open = true }, modifier) { Icon(Icons.Outlined.Info, stringResource(R.string.help_title)) }
    if (open) Glossary { open = false }
}

@Composable
internal fun Glossary(onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    confirmButton = { TextButton(onClose) { Text(stringResource(R.string.station_close)) } },
    title = { Text(stringResource(R.string.help_title)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            for ((term, text) in terms) Column {
                Text(stringResource(term), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
            }
        }
    },
)

/** How good a pass is, in a word: what matters is how high it gets. */
@StringRes
fun qualityWord(maxEl: Double): Int = when {
    maxEl >= 70 -> R.string.pass_excellent
    maxEl >= 30 -> R.string.pass_good
    maxEl >= 10 -> R.string.pass_fair
    else -> R.string.pass_low
}

/** "south-west", one of eight: easier than WSW. */
@Composable
fun direction(az: Double): String = stringArrayResource(R.array.directions)[floor(az.mod(360.0) / 45 + 0.5).toInt() % 8]

/** How old the orbit data are and whether that is all right, as a sentence. */
@Composable
fun dataAge(days: Double): String = when {
    days < 1 -> stringResource(R.string.data_today)
    days < 2 -> stringResource(R.string.data_yesterday)
    days < STALE_DAYS -> stringResource(R.string.data_days, days.toInt())
    else -> stringResource(R.string.data_old, days.toInt())
}

/** "23 min", "2 h 5 min", "3 days": enough to decide whether to get ready. */
@Composable
fun soon(ms: Long): String {
    val minutes = (ms + 59_999) / 60_000
    return when {
        minutes < 60 -> stringResource(R.string.soon_minutes, minutes.toInt())
        minutes < 1440 -> stringResource(R.string.soon_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
        else -> stringResource(R.string.soon_days, (minutes / 1440).toInt())
    }
}
