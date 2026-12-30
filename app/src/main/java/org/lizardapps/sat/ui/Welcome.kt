package org.lizardapps.sat.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData
import org.lizardapps.sat.data.View
import org.lizardapps.sat.core.Station

private val groups = listOf(
    "stations" to R.string.welcome_stations, "amateur" to R.string.welcome_amateur, "weather" to R.string.welcome_weather,
    "fossa" to R.string.welcome_fossa,
)

private fun memory(context: Context) = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

/** Only who has not set up anything yet; who skipped it does not see it again. */
internal fun welcomeNeeded(context: Context, p: PrefsData = Prefs.now) = !memory(context).getBoolean("welcomed", false) && !p.stationChosen &&
    p.favourites.isEmpty() && p.groups.isEmpty() && p.view == PrefsData().view

internal fun welcomed(context: Context, done: Boolean = true) = memory(context).edit().putBoolean("welcomed", done).apply()

/** Two questions: where you are and what to follow. */
@Composable
internal fun Welcome(onMap: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    var second by rememberSaveable { mutableStateOf(false) }
    // Back from the map without a place, there is nothing to show in the form.
    var form by remember { mutableStateOf(PlaceOnMap.take(welcome = true)?.takeIf { it.lat.isNotBlank() }) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val here = stringResource(R.string.welcome_here)

    fun place(station: Station) {
        save(0, station)
        form = null
        second = true
    }
    fun gps() {
        if (providers(context).isEmpty()) { error = R.string.station_gps_off; return }
        busy = true
        error = null
        scope.launch {
            val l = locate(context)
            busy = false
            if (l == null) error = R.string.station_gps_failed
            else place(Station(here, l.latitude, l.longitude, if (l.hasAltitude()) l.altitude else 0.0))
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { ok -> ok }) gps() else error = R.string.station_gps_denied
    }
    fun finish() {
        welcomed(context)
        onDone()
    }
    BackHandler { if (second) second = false else finish() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 520.dp).padding(24.dp),
            Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.welcome_step, if (second) 2 else 1), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(stringResource(if (second) R.string.welcome_what else R.string.welcome_where), style = MaterialTheme.typography.headlineSmall)
            if (!second) {
                Text(stringResource(R.string.welcome_where_text))
                Button({ if (permitted(context)) gps() else ask.launch(permissions) }, Modifier.fillMaxWidth(), enabled = !busy) {
                    Text(stringResource(R.string.welcome_use_position))
                }
                if (busy) CircularProgressIndicator()
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                OutlinedButton({
                    PlaceOnMap.ask(StationDraft(StationDraft.WELCOME, here), null)
                    onMap()
                }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.station_map)) }
                OutlinedButton({ form = StationDraft(StationDraft.WELCOME, here) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.welcome_type)) }
            } else {
                for ((id, text) in groups) {
                    val source = catalog.sources.find { it.id == id } ?: continue
                    Card(Modifier.fillMaxWidth().clickable {
                        if (!source.enabled) Catalog.edit(source.copy(enabled = true))
                        Prefs.update { it.copy(view = View.Source(id)) }
                        finish()
                    }) { Text(stringResource(text), Modifier.padding(16.dp)) }
                }
                if (catalog.all.isEmpty()) DataProblem(missing = true)
                Text(stringResource(R.string.welcome_later), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(::finish) { Text(stringResource(R.string.welcome_skip)) }
        }
    }
    form?.let { StationDialog(it, adding = true, onDismiss = { form = null }, onMap = onMap) { s -> place(s) } }
}
