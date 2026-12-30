package org.lizardapps.sat.core

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

// Conventions of the whole project: times are Unix milliseconds UTC, distances km, speeds km/s, angles degrees, frequencies Hz,
// unless the name says otherwise. Azimuth is clockwise from north, 0 to 360.

/** Mean elements of one satellite, as in a TLE or an OMM. */
@Serializable
data class Elements(
    val name: String,
    val noradId: Int,                   // up to 9 digits: catalogue numbers do not fit in a TLE any more
    val intlDes: String = "",           // 1998-067A
    val epochMs: Double,                // with fraction
    val meanMotion: Double,             // revolutions a day
    val eccentricity: Double,
    val inclination: Double,
    val raan: Double,
    val argPerigee: Double,
    val meanAnomaly: Double,
    val bstar: Double = 0.0,
    val meanMotionDot: Double = 0.0,    // as written in the TLE (already divided by 2)
    val meanMotionDdot: Double = 0.0,   // idem (already divided by 6)
    val elementSet: Int = 0,
    val revAtEpoch: Int = 0,
    val classification: String = "U",
) {
    val periodMinutes get() = 1440.0 / meanMotion
}

data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    val length get() = sqrt(this dot this)
}

/** Position (km) and velocity (km/s). */
data class State(val r: Vec3, val v: Vec3)

/** The orbit model. [Sgp4] is the real one; tests can use another. */
interface Propagator {
    /** State in the TEME frame, or null if the orbit decayed or the model diverged. Thread safe. */
    fun propagate(tMs: Double): State?
}

/** WGS-84. */
@Serializable
data class Geodetic(val lat: Double, val lon: Double, val altKm: Double)

/** A ground station. */
@Serializable
data class Station(val name: String, val lat: Double, val lon: Double, val altM: Double = 0.0)

/** What the station sees. [rangeRate] is positive when the satellite goes away. */
data class Look(val az: Double, val el: Double, val range: Double, val rangeRate: Double)

/** One pass over the station. AOS and LOS are the crossings of the elevation mask given to the predictor. */
data class Pass(
    val noradId: Int,
    val name: String,
    val aosMs: Long,
    val tcaMs: Long,
    val losMs: Long,
    val maxEl: Double,
    val aosAz: Double,
    val tcaAz: Double,
    val losAz: Double,
    val orbit: Int,                     // revolution number at TCA
    val elementsAgeDays: Double,        // |TCA - epoch|: how much to trust it
    val visible: Boolean,               // to the naked eye at some moment: satellite in sunlight, sun under -6 degrees at the station
    /** The satellite never sets (or rises) in the window searched: AOS and LOS are the limits of the window. */
    val continuous: Boolean = false,
) {
    val durationMs get() = losMs - aosMs
    val key get() = "$noradId/${tcaMs / 60_000}"
}

/** A point along a pass, for the polar plot, the charts and the Doppler table. */
data class PassPoint(val tMs: Long, val look: Look, val sunlit: Boolean)
