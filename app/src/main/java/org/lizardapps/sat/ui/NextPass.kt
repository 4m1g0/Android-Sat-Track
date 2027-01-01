package org.lizardapps.sat.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.Doppler
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Transmitter
import java.util.Locale
import kotlin.math.roundToInt

private const val WORTH = 10                    // degrees: below, houses and hills hide it

/** Set by "How to point": the Sky screen opens its pointing help. */
internal object SkyRequest {
    var point by mutableStateOf(false)
}

/** The pass to talk about first: the next one of a favourite, else of anything followed; one so low that it is hardly received only if there is no other. */
internal fun headline(passes: List<Pass>, nowMs: Long, favourites: Set<Int>): Pass? {
    val later = passes.filter { it.losMs > nowMs && !it.continuous }.sortedBy { it.aosMs }
    val list = later.filter { it.noradId in favourites }.ifEmpty { later }
    return list.firstOrNull { it.maxEl >= WORTH } ?: list.firstOrNull()
}

/** What a beginner can most likely hear: the user's own, then the amateur and weather bands, voice (FM) first, 2 m before 70 cm. */
internal fun toListen(transmitters: List<Transmitter>): Transmitter? = transmitters.filter { it.alive && it.downlinkLow != null }.minByOrNull {
    val hz = it.downlinkLow!!
    val common = hz in 137_000_000L..148_000_000L || hz in 430_000_000L..440_000_000L
    (if (it.manual) -10 else 0) + (if (common) 0 else 4) + (if (it.mode.equals("FM", true)) 0 else 2) + (if (hz < 200_000_000L) 0 else 1)
}

private fun kHz(hz: Double) = String.format(Locale.getDefault(), "%.3f", hz / 1e6)

/** "Good pass (max 64°) · from the south-west to the east". */
@Composable
internal fun passWords(pass: Pass): String = stringResource(R.string.next_quality, stringResource(qualityWord(pass.maxEl)), pass.maxEl.roundToInt())

@Composable
private fun when_(pass: Pass, nowMs: Long): String =
    if (nowMs < pass.aosMs) stringResource(R.string.next_in, soon(pass.aosMs - nowMs)) else stringResource(R.string.next_now, soon(pass.losMs - nowMs))

/** Small version for the globe: one touch goes to the whole card. */
@Composable
internal fun NextPassStrip(pass: Pass, onClick: () -> Unit) {
    val now by rememberNow()
    GlobePanel(Modifier.fillMaxWidth()) {
        Row(Modifier.clickable(onClick = onClick).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${pass.name} · ${when_(pass, now)}", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(passWords(pass), color = elevationColor(pass.maxEl), style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Text(stringResource(R.string.next_more), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The answer to "when can I see or receive it, and what do I do then?". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NextPassCard(nav: Nav, pass: Pass, nowMs: Long) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val radios by Radios.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val favourite = pass.noradId in prefs.favourites
    fun alarm() = Prefs.update { it.copy(notify = true, favourites = it.favourites + pass.noradId) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // A refusal is said: the button must not look broken.
        if (it) alarm() else Toast.makeText(context, R.string.station_notify_denied, Toast.LENGTH_LONG).show()
    }
    val body = MaterialTheme.typography.bodyMedium
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.next_title), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${pass.name} · ${when_(pass, nowMs)}", style = MaterialTheme.typography.titleLarge)
                }
                HelpButton()
            }
            Text(passWords(pass), color = elevationColor(pass.maxEl), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.next_look, hm(pass.aosMs), direction(pass.aosAz), hm(pass.losMs), direction(pass.losAz)), style = body)
            if (pass.visible) Text(stringResource(R.string.next_visible), style = body)
            val transmitter = toListen(radios[pass.noradId].orEmpty())
            val satellite = Catalog.satellite(pass.noradId)
            if (transmitter != null && satellite != null) {
                val station = Prefs.station
                val hz = transmitter.downlinkLow!!.toDouble()
                val (first, last) = listOf(pass.aosMs, pass.losMs).map {
                    satellite.look(station, it)?.let { look -> Doppler.downlink(hz, look.rangeRate) } ?: hz
                }
                Text(stringResource(R.string.next_listen, kHz(hz), transmitter.mode, kHz(first), kHz(last)), style = body)
            } else Text(stringResource(R.string.next_no_frequency), style = body)
            Text(dataAge(pass.elementsAgeDays), color = ageColor(pass.elementsAgeDays), style = MaterialTheme.typography.bodySmall)
            val on = prefs.notify && favourite
            if (on) Text(
                if (pass.maxEl >= prefs.notifyMinEl) stringResource(R.string.next_alarm_on, prefs.notifyMinutes)
                else stringResource(R.string.next_alarm_low, prefs.notifyMinEl.roundToInt()),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!on) Button({
                    if (Build.VERSION.SDK_INT >= 33 &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else alarm()
                }) { Text(stringResource(R.string.next_alarm)) }
                else OutlinedButton({ nav.settings() }) { Text(stringResource(R.string.next_alarm_change)) }
                OutlinedButton({ Selection.set(pass.noradId); SkyRequest.point = true; nav.sky() }) { Text(stringResource(R.string.next_point)) }
                OutlinedButton({ nav.showInGlobe(pass.noradId, pass) }) { Text(stringResource(R.string.catalog_show_globe)) }
                TextButton({ nav.pass(pass) }) { Text(stringResource(R.string.next_more)) }
            }
        }
    }
}
