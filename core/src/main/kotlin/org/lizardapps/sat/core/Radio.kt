package org.lizardapps.sat.core

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.log10

/** A transmitter, transponder or receiver of a satellite. Frequencies in Hz. */
@Serializable
data class Transmitter(
    val id: String,
    val noradId: Int,
    val description: String,
    val downlinkLow: Long? = null,
    val downlinkHigh: Long? = null,     // only for transponders
    val uplinkLow: Long? = null,
    val uplinkHigh: Long? = null,
    val mode: String = "",
    val uplinkMode: String = "",
    val baud: Double? = null,
    val inverting: Boolean = false,
    val alive: Boolean = true,
    val manual: Boolean = false,        // written by the user
)

object Doppler {
    const val C = 299_792.458           // km/s
    /** What the receiver must tune to hear a satellite that transmits at [hz]. */
    fun downlink(hz: Double, rangeRate: Double): Double = hz * (1 - rangeRate / C)
    /** What the station must transmit so that the satellite receives [hz]. */
    fun uplink(hz: Double, rangeRate: Double): Double = hz / (1 - rangeRate / C)
    /** Uplink that corresponds to a downlink inside a transponder (linear or inverting). Null if there is no transponder. */
    fun transponderUplink(t: Transmitter, downlinkHz: Long): Long? {
        val low = t.downlinkLow ?: return null
        val high = t.downlinkHigh ?: return null
        val upLow = t.uplinkLow ?: return null
        val upHigh = t.uplinkHigh ?: return null
        if (downlinkHz !in low..high) return null
        return if (t.inverting) upHigh - (downlinkHz - low) else upLow + (downlinkHz - low)
    }
    /** Free space path loss, dB. */
    fun pathLoss(hz: Double, rangeKm: Double): Double = 20 * log10(4 * PI * rangeKm * hz / C)
    /** One way delay, milliseconds. */
    fun delayMs(rangeKm: Double): Double = rangeKm / C * 1000
}
