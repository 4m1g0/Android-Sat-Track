package org.lizardapps.sat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.lizardapps.sat.R
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Station
import java.util.Locale

/** The form of a station, as it is written. [index] in the list of stations (its size: a new one), or [WELCOME]. */
internal data class StationDraft(val index: Int, val name: String = "", val lat: String = "", val lon: String = "", val alt: String = "0") {
    constructor(index: Int, s: Station) : this(index, s.name, degrees(s.lat), degrees(s.lon), "%.0f".format(Locale.ROOT, s.altM))

    companion object {
        const val WELCOME = -1
        fun degrees(v: Double): String = "%.6f".format(Locale.ROOT, v)
    }
}

/** Choosing the position of a station with a tap on the globe. The form leaves its contents here, and finds them again when it comes back. */
internal object PlaceOnMap {
    data class Asking(val form: StationDraft, val place: Pair<Double, Double>?)

    val asking = MutableStateFlow<Asking?>(null)
    private var answer: StationDraft? = null

    fun ask(form: StationDraft, start: Pair<Double, Double>?) { asking.value = Asking(form, start) }

    fun tapped(lat: Double, lon: Double) { asking.value = asking.value?.copy(place = lat to lon) }

    /** Ends, with the place or as it was, and gives the form that was waiting. */
    fun finish(use: Boolean): StationDraft? {
        val a = asking.value ?: return null
        val place = a.place.takeIf { use }
        answer = if (place == null) a.form
        else a.form.copy(lat = StationDraft.degrees(place.first), lon = StationDraft.degrees(place.second))
        asking.value = null
        return answer
    }

    /** The form to open again, once. */
    fun take(welcome: Boolean): StationDraft? = answer?.takeIf { (it.index == StationDraft.WELCOME) == welcome }?.also { answer = null }
}

/** Over the globe while a place is being chosen, instead of its usual controls. */
@Composable
internal fun PlacePanel(asking: PlaceOnMap.Asking, modifier: Modifier, onLayers: () -> Unit, onEnd: (use: Boolean) -> Unit) {
    BackHandler { onEnd(false) }
    GlobePanel(modifier) {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.station_map_hint))
            asking.place?.let { (lat, lon) ->
                Text("%.4f°, %.4f° · %s".format(lat, lon, Astro.toLocator(lat, lon)), style = MaterialTheme.typography.titleMedium)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
                TextButton(onLayers) { Text(stringResource(R.string.globe_layers)) }
                TextButton({ onEnd(false) }) { Text(stringResource(R.string.station_cancel)) }
                Button({ onEnd(true) }, enabled = asking.place != null) { Text(stringResource(R.string.station_map_use)) }
            }
        }
    }
}
