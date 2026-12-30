package org.lizardapps.sat.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import org.lizardapps.sat.core.Station
import java.io.File

/** What the user chose. Every field has a default: files of older versions must load. */
@Serializable
data class PrefsData(
    val stations: List<Station> = listOf(Station("Madrid", 40.4168, -3.7038, 660.0)),
    val station: Int = 0,                       // index in stations
    val stationChosen: Boolean = false,         // false until the user sets it: the screens show a notice
    val followGps: Boolean = false,             // station 0 takes the position of the phone when the application opens
    val secondStation: Int? = null,             // for mutual windows
    val mask: Double = 0.0,                     // elevation of AOS and LOS
    val minMaxEl: Double = 5.0,                 // passes lower than this are hidden
    val passHours: Int = 48,
    val utc: Boolean = false,                   // times in UTC instead of local
    val imagery: String = "offline",            // see assets/globe/README.md
    val lighting: Boolean = true,
    val labels: Boolean = true,
    val keepScreenOn: Boolean = false,
    val notify: Boolean = false,                // before the passes of the favourites
    val notifyMinutes: Int = 10,
    val notifyMinEl: Double = 20.0,
    val notifyQuietFrom: Int? = null,           // hour, local
    val notifyQuietTo: Int? = null,
    val wifiOnly: Boolean = false,              // automatic updates of the sources
    val rotatorHost: String = "", val rotatorPort: Int = 4533,
    val rotatorMinAz: Double = 0.0, val rotatorMaxAz: Double = 360.0, val rotatorFlip: Boolean = false,
    val rigHost: String = "", val rigPort: Int = 4532, val rigSplit: Boolean = false,
    val favourites: Set<Int> = emptySet(),      // NORAD numbers
    val groups: List<Group> = emptyList(),
    val view: View = View.Source("stations"),
)

@Serializable
data class Group(val id: String, val name: String, val members: Set<Int>)

/** Which satellites the globe, the passes and the sky work with. */
@Serializable
sealed interface View {
    @Serializable data object All : View
    @Serializable data object Favourites : View
    @Serializable data class Source(val id: String) : View
    @Serializable data class OfGroup(val id: String) : View
}

object Prefs {
    private val state = MutableStateFlow(PrefsData())
    val flow: StateFlow<PrefsData> = state
    val now get() = state.value

    /** The active station. Never fails: a wrong index gives the first one. */
    val station: Station get() = now.stations.getOrNull(now.station) ?: now.stations.first()

    private var file: File? = null

    fun load(context: Context) {
        val f = File(context.filesDir, "prefs.json")
        file = f
        val read = Files.read(f) { Files.json.decodeFromString<PrefsData>(it) } ?: return
        state.value = if (read.stations.isEmpty()) read.copy(stations = PrefsData().stations) else read
    }

    /** Changes and saves (atomic write, in the background). */
    fun update(change: (PrefsData) -> PrefsData) {
        state.update(change)
        file?.let { Files.write(it) { Files.json.encodeToString(now).encodeToByteArray() } }
    }
}
