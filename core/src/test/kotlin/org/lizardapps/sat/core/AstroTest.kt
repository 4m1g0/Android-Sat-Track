package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.PI
import kotlin.math.acos

class AstroTest {
    private val t0 = Instant.parse("2026-03-01T00:00:00Z").toEpochMilli().toDouble()

    @Test fun siderealTime() {
        // Vallado, example 3-5.
        val t = Instant.parse("1992-08-20T12:14:00Z").toEpochMilli().toDouble()
        assertEquals(152.578787886, Astro.gmst(t) * 180 / PI, 1e-6)
    }

    @Test fun geodeticRoundTrip() {
        for (lat in listOf(-90.0, -89.999, -45.0, 0.0, 33.3, 78.2, 90.0)) for (alt in listOf(-0.4, 0.0, 420.0, 35786.0)) {
            val g = Astro.toGeodetic(Astro.toEcef(Geodetic(lat, -123.4, alt)))
            assertEquals(lat, g.lat, 1e-8)
            assertEquals(alt, g.altKm, 1e-6)
            if (kotlin.math.abs(lat) < 90) assertEquals(-123.4, g.lon, 1e-8)
        }
    }

    @Test fun lookDirections() {
        val station = Station("s", 40.0, -3.0, 600.0)
        fun at(lat: Double, alt: Double) = Astro.look(station, State(Astro.toEcef(Geodetic(lat, -3.0, alt)), Vec3(0.0, 0.0, 0.0)))
        val zenith = at(40.0, 500.6)
        assertEquals(90.0, zenith.el, 1e-6)
        assertEquals(500.0, zenith.range, 1e-6)
        assertEquals(0.0, ((at(45.0, 500.0).az + 180) % 360) - 180, 1e-6)
        assertEquals(180.0, at(35.0, 500.0).az, 1e-6)
    }

    @Test fun rangeRateIsTheDerivativeOfTheRange() {
        val station = Station("s", 40.0, -3.0)
        // A state whose velocity is exactly the derivative of its position.
        fun state(t: Double): State {
            val w = 1.1e-3
            val a = w * (t - t0) / 1000
            val r = Vec3(7000 * kotlin.math.cos(a), 5000 * kotlin.math.sin(a), 4900 * kotlin.math.sin(a))
            val v = Vec3(-7000 * w * kotlin.math.sin(a), 5000 * w * kotlin.math.cos(a), 4900 * w * kotlin.math.cos(a))
            return State(r, v)
        }
        fun look(t: Double) = Astro.look(station, Astro.temeToEcef(state(t), t))
        for (k in 0..20) {
            val t = t0 + k * 700_000.0
            assertEquals((look(t + 500).range - look(t - 500).range) / 1.0, look(t).rangeRate, 2e-5)
        }
    }

    @Test fun sunlitAndShadow() {
        val sun = Astro.sun(t0)
        val toSun = sun * (1 / sun.length)
        assertTrue(Astro.sunlit(toSun * 7000.0, t0))
        assertFalse(Astro.sunlit(toSun * -7000.0, t0))
        assertTrue(Astro.sunlit(toSun * -7000.0 + Vec3(0.0, 0.0, 8000.0), t0))
    }

    @Test fun footprint() {
        assertEquals(6378.137 * acos(6378.137 / 6878.137), Astro.footprintRadiusKm(500.0), 1e-6)
        assertTrue(Astro.footprintRadiusKm(500.0, 10.0) < Astro.footprintRadiusKm(500.0))
        assertEquals(0.0, Astro.footprintRadiusKm(0.0), 1e-9)
    }

    @Test fun locators() {
        assertEquals("JN58td", Astro.toLocator(48.14666, 11.60833))
        assertEquals("IO91wm", Astro.toLocator(51.5074, -0.1278))
        assertEquals("RR99xx", Astro.toLocator(90.0, 179.9999))
        val (lat, lon) = Astro.fromLocator("jn58TD")!!
        assertEquals(48.0 + 3.5 / 24, lat, 1e-9)
        assertEquals(11.0 + 7.0 / 12 + 1.0 / 24, lon, 1e-9)
        assertEquals(40.5 to -3.0, Astro.fromLocator("IN80"))
        assertEquals("IN80dk", Astro.fromLocator("IN80dk55")?.let { Astro.toLocator(it.first, it.second) })
        for (bad in listOf("", "IN8", "IN80d", "ZZ00", "INAA", "IN80zz", "IN80dk5x")) assertNull(bad, Astro.fromLocator(bad))
    }

    @Test fun compassPoints() {
        assertEquals("N", Astro.compass(0.0))
        assertEquals("N", Astro.compass(359.0))
        assertEquals("NNE", Astro.compass(11.3))
        assertEquals("SW", Astro.compass(225.0))
        assertEquals("NNW", Astro.compass(-22.5))
    }
}
