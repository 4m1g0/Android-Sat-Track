package org.lizardapps.sat.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Everything the screens ask about one satellite at one moment. Null when the orbit cannot be computed at that time. */
class Satellite(val elements: Elements, private val propagator: Propagator = Sgp4(elements)) {
    val id get() = elements.noradId
    val name get() = elements.name

    data class Now(
        val look: Look,
        val ground: Geodetic,
        val speed: Double,              // km/s, inertial
        val sunlit: Boolean,
        val orbit: Int,
    )

    fun teme(tMs: Long): State? = propagator.propagate(tMs.toDouble())
    fun ecef(tMs: Long): State? = teme(tMs)?.let { Astro.temeToEcef(it, tMs.toDouble()) }
    fun look(station: Station, tMs: Long): Look? = ecef(tMs)?.let { Astro.look(station, it) }

    fun now(station: Station, tMs: Long): Now? {
        val teme = teme(tMs) ?: return null
        val ecef = Astro.temeToEcef(teme, tMs.toDouble())
        return Now(Astro.look(station, ecef), Astro.toGeodetic(ecef.r), teme.v.length, Astro.sunlit(teme.r, tMs.toDouble()), orbitNumber(tMs))
    }

    /** Revolutions done at the epoch since the last ascending node, 0 to 1. */
    private val sinceNode: Double = with(elements) {
        val trueAnomaly = Math.toRadians(-argPerigee)       // of the node
        val e = eccentricity
        val eccentric = 2 * atan2(sqrt(1 - e) * sin(trueAnomaly / 2), sqrt(1 + e) * cos(trueAnomaly / 2))
        ((meanAnomaly - Math.toDegrees(eccentric - e * sin(eccentric))) / 360).mod(1.0)
    }

    /** Revolution number at [tMs], counted from the one of the elements; it changes at the ascending node. */
    fun orbitNumber(tMs: Long): Int {
        val days = (tMs - elements.epochMs) / 86_400_000.0
        return elements.revAtEpoch + floor(sinceNode + days * (elements.meanMotion + days * elements.meanMotionDot)).toInt()
    }
}
