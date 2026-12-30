package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** The number must change where the satellite crosses the equator going north, also in very eccentric orbits. */
class OrbitNumberTest {
    private fun check(e: Elements, toleranceMs: Long) {
        val sat = Satellite(e)
        val start = e.epochMs.toLong()
        val step = 10_000L
        val nodes = mutableListOf<Long>()
        val changes = mutableListOf<Long>()
        for (t in start until start + (3 * e.periodMinutes * 60_000).toLong() step step) {
            if (sat.teme(t)!!.r.z < 0 && sat.teme(t + step)!!.r.z >= 0) nodes += t
            if (sat.orbitNumber(t + step) != sat.orbitNumber(t)) changes += t
        }
        assertEquals(3, nodes.size)
        assertEquals(nodes.size, changes.size)
        nodes.zip(changes).forEach { (n, c) -> assertEquals(n.toDouble(), c.toDouble(), toleranceMs.toDouble()) }
        assertEquals(e.revAtEpoch, sat.orbitNumber(start))
    }

    @Test fun circular() = check(Elements("LEO", 1, "", 1.79e12, 15.2, 0.0005, 97.4, 70.0, 180.0, 180.5, 1e-4, revAtEpoch = 500), 60_000)
    @Test fun molniya() = check(Elements("HEO", 2, "", 1.79e12, 2.006, 0.72, 63.4, 100.0, 270.0, 40.0, 0.0, revAtEpoch = 700), 60_000)
}
