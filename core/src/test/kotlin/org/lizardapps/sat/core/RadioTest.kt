package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioTest {
    private val linear = Transmitter(
        "t", 1, "linear", downlinkLow = 145_900_000, downlinkHigh = 146_000_000, uplinkLow = 435_100_000, uplinkHigh = 435_200_000,
    )

    @Test fun downlinkGoesDownWhenTheSatelliteLeaves() {
        assertEquals(435_000_000 * (1 - 7.0 / 299_792.458), Doppler.downlink(435e6, 7.0), 1e-6)
        assertEquals(434_989_843.0, Doppler.downlink(435e6, 7.0), 1.0)
        assertTrue(Doppler.downlink(435e6, -7.0) > 435e6)
    }

    @Test fun uplinkArrivesAtTheWantedFrequency() {
        val sent = Doppler.uplink(145e6, 7.0)
        assertTrue(sent > 145e6)
        // the satellite sees what was sent shifted like a downlink
        assertEquals(145e6, Doppler.downlink(sent, 7.0), 1e-6)
    }

    @Test fun transponder() {
        assertEquals(435_110_000L, Doppler.transponderUplink(linear, 145_910_000))
        val inverting = linear.copy(inverting = true)
        assertEquals(435_190_000L, Doppler.transponderUplink(inverting, 145_910_000))
        assertEquals(435_200_000L, Doppler.transponderUplink(inverting, 145_900_000))
        assertEquals(435_100_000L, Doppler.transponderUplink(inverting, 146_000_000))
    }

    @Test fun noTransponderGivesNull() {
        assertNull(Doppler.transponderUplink(linear, 145_899_999))
        assertNull(Doppler.transponderUplink(linear, 146_000_001))
        assertNull(Doppler.transponderUplink(linear.copy(downlinkHigh = null, uplinkHigh = null), 145_900_000))
        assertNull(Doppler.transponderUplink(linear.copy(uplinkLow = null), 145_900_000))
    }

    @Test fun pathLossAndDelay() {
        // 32.45 + 20 log10(MHz) + 20 log10(km)
        assertEquals(32.45 + 52.77 + 60.0, Doppler.pathLoss(435e6, 1000.0), 0.01)
        assertEquals(3.3356, Doppler.delayMs(1000.0), 1e-4)
    }
}
