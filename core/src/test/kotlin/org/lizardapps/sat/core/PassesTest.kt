package org.lizardapps.sat.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Two bodies, so that these tests do not depend on SGP4. */
private class Kepler(private val e: Elements, private val decaysMs: Double = Double.MAX_VALUE) : Propagator {
    override fun propagate(tMs: Double): State? {
        if (tMs >= decaysMs) return null
        val mu = 398600.4418
        val n = e.meanMotion * 2 * PI / 86400
        val a = cbrt(mu / (n * n))
        val ecc = e.eccentricity
        val m = (Math.toRadians(e.meanAnomaly) + n * (tMs - e.epochMs) / 1000).mod(2 * PI)
        var u = if (ecc > 0.8) PI else m
        repeat(30) { u -= (u - ecc * sin(u) - m) / (1 - ecc * cos(u)) }
        val q = sqrt(1 - ecc * ecc)
        val rate = n / (1 - ecc * cos(u))
        fun toTeme(x: Double, y: Double): Vec3 {
            val w = Math.toRadians(e.argPerigee)
            val i = Math.toRadians(e.inclination)
            val o = Math.toRadians(e.raan)
            val px = x * cos(w) - y * sin(w)
            val py = x * sin(w) + y * cos(w)
            return Vec3(px * cos(o) - py * cos(i) * sin(o), px * sin(o) + py * cos(i) * cos(o), py * sin(i))
        }
        return State(toTeme(a * (cos(u) - ecc), a * q * sin(u)), toTeme(-a * sin(u) * rate, a * q * cos(u) * rate))
    }
}

class PassesTest {
    private val t0 = Instant.parse("2026-03-01T00:00:00Z").toEpochMilli()
    private val day = 86_400_000L
    private val madrid = Station("Madrid", 40.4168, -3.7038, 650.0)
    private val svalbard = Station("Svalbard", 78.2, 15.4, 100.0)
    private val pole = Station("Pole", 90.0, 0.0)

    private fun elements(mm: Double, ecc: Double, inc: Double, raan: Double = 30.0, argp: Double = 0.0, ma: Double = 0.0) =
        Elements("T", 1, epochMs = t0.toDouble(), meanMotion = mm, eccentricity = ecc, inclination = inc, raan = raan, argPerigee = argp,
            meanAnomaly = ma)

    private fun sat(e: Elements, decaysMs: Double = Double.MAX_VALUE) = Satellite(e, Kepler(e, decaysMs))

    private val leo = elements(15.5, 0.0005, 51.6)
    private val sso = elements(15.2, 0.001, 97.5, raan = 100.0)
    private val molniya = elements(2.006, 0.72, 63.4, raan = 200.0, argp = 270.0)
    private val gps = elements(2.0056, 0.01, 55.0, raan = 80.0)
    private val geo = elements(1.00273791, 0.0002, 0.05, raan = 0.0, ma = 150.0)

    /** Sine of the elevation at every position, without the code under test that computes look angles. */
    private fun sines(positions: List<Vec3>, station: Station): DoubleArray {
        val o = Astro.toEcef(Geodetic(station.lat, station.lon, station.altM / 1000))
        val lat = Math.toRadians(station.lat)
        val lon = Math.toRadians(station.lon)
        val up = Vec3(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat))
        return DoubleArray(positions.size) { val d = positions[it] - o; (d dot up) / d.length }
    }

    /** Intervals over the mask in samples one second apart, the first at [from]: start, end and highest elevation. */
    private fun brute(sines: DoubleArray, from: Long, mask: Double): List<Triple<Long, Long, Double>> {
        val result = mutableListOf<Triple<Long, Long, Double>>()
        val threshold = sin(Math.toRadians(mask))
        var start = -1
        var max = -1.0
        for (i in sines.indices) {
            val up = sines[i] >= threshold
            if (up) {
                if (start < 0) start = i
                max = maxOf(max, sines[i])
            }
            if (start >= 0 && (!up || i == sines.lastIndex)) {
                result += Triple(from + start * 1000L, from + i * 1000L, Math.toDegrees(asin(max)))
                start = -1
                max = -1.0
            }
        }
        return result
    }

    @Test fun matchesASearchSecondBySecond() {
        val from = t0
        val to = t0 + 3 * day
        val first = from - 2 * day
        for (e in listOf(leo, sso, molniya, gps)) {
            val sat = sat(e)
            val positions = (first..to + 2 * day step 1000).map { sat.ecef(it)!!.r }
            for (station in listOf(madrid, svalbard, pole)) {
                val sines = sines(positions, station)
                for (mask in listOf(0.0, 10.0)) {
                    val found = Passes.predict(sat, station, from, to, mask)
                    val expected = brute(sines, first, mask).filter { it.second > from && it.first <= to }
                    val what = "${e.meanMotion} ${station.name} $mask"
                    assertEquals(what, expected.size, found.size)
                    found.zip(expected).forEach { (p, b) ->
                        // The true crossings are in the second before these samples; the predictor is good to a few milliseconds.
                        assertTrue("$what aos ${p.aosMs} ${b.first}", p.aosMs - b.first in -1010L..10L)
                        assertTrue("$what los ${p.losMs} ${b.second}", p.losMs - b.second in -1010L..10L)
                        assertTrue("$what max ${p.maxEl} ${b.third}", p.maxEl >= b.third - 1e-6 && p.maxEl - b.third < 0.2)
                        assertTrue(p.tcaMs in p.aosMs..p.losMs)
                    }
                }
            }
        }
    }

    @Test fun keepsPassesThatBarelyReachTheMask() {
        val sat = sat(leo)
        for (pass in Passes.predict(sat, madrid, t0, t0 + 2 * day)) {
            val grazing = Passes.predict(sat, madrid, t0, t0 + 2 * day, mask = pass.maxEl - 0.001)
            assertTrue(grazing.any { abs(it.tcaMs - pass.tcaMs) < 2000 && it.durationMs < 10_000 })
        }
    }

    @Test fun passInProgressIsGivenWhole() {
        val sat = sat(leo)
        val pass = Passes.predict(sat, madrid, t0, t0 + day).first()
        val middle = (pass.aosMs + pass.losMs) / 2
        for ((from, to) in listOf(middle to t0 + day, t0 - day to middle, middle to middle + 1000, pass.losMs - 500 to t0 + day)) {
            val found = Passes.predict(sat, madrid, from, to).minBy { abs(it.tcaMs - pass.tcaMs) }
            assertEquals(pass.aosMs.toDouble(), found.aosMs.toDouble(), 20.0)
            assertEquals(pass.losMs.toDouble(), found.losMs.toDouble(), 20.0)
        }
    }

    @Test fun geostationaryIsOneContinuousPassOrNone() {
        val sat = sat(geo)
        val to = t0 + 10 * day
        val visible = (0..350 step 10).map { Station("", 0.0, it.toDouble()) }.first { sat.look(it, t0)!!.el > 60 }
        val pass = Passes.predict(sat, visible, t0, to).single()
        assertTrue(pass.continuous)
        assertEquals(t0, pass.aosMs)
        assertEquals(to, pass.losMs)
        assertTrue(pass.tcaMs in t0..to)
        assertTrue(Passes.predict(sat, Station("", 0.0, visible.lon + 180), t0, to).isEmpty())
        assertTrue(Passes.predict(sat, pole, t0, to).isEmpty())
    }

    @Test fun decayEndsTheSearchQuietly() {
        val whole = Passes.predict(sat(leo), madrid, t0, t0 + 3 * day)
        val cut = (whole[3].aosMs + whole[3].tcaMs) / 2
        val found = Passes.predict(sat(leo, cut.toDouble()), madrid, t0, t0 + 3 * day)
        assertEquals(4, found.size)
        assertEquals(cut.toDouble(), found.last().losMs.toDouble(), 20.0)
        assertTrue(Passes.predict(sat(leo, 0.0), madrid, t0, t0 + day).isEmpty())
    }

    @Test fun cancelAndMinimumElevation() {
        val sat = sat(leo)
        val all = Passes.predict(sat, madrid, t0, t0 + 3 * day)
        assertEquals(all.filter { it.maxEl >= 30 }.map { it.tcaMs }, Passes.predict(sat, madrid, t0, t0 + 3 * day, minMaxEl = 30.0).map { it.tcaMs })
        var calls = 0
        val some = Passes.predict(sat, madrid, t0, t0 + 3 * day) { ++calls > 1500 }
        assertTrue(some.size in 1 until all.size)
        assertEquals(all.take(some.size), some)
    }

    @Test fun passInThePast() {
        val found = Passes.predict(sat(leo), madrid, t0 - 10 * day, t0 - 9 * day)
        assertTrue(found.isNotEmpty())
        assertTrue(found.all { it.losMs >= t0 - 10 * day && it.aosMs <= t0 - 9 * day })
        assertEquals(9.5, found.first().elementsAgeDays, 0.5)
    }

    @Test fun trackHasTheExactEnds() {
        val sat = sat(leo)
        val pass = Passes.predict(sat, madrid, t0, t0 + day).first()
        val track = Passes.track(sat, madrid, pass)
        assertEquals(pass.aosMs, track.first().tMs)
        assertEquals(pass.losMs, track.last().tMs)
        assertEquals(pass.maxEl, track.single { it.tMs == pass.tcaMs }.look.el, 1e-9)
        assertEquals(0.0, track.first().look.el, 0.01)
        assertTrue(track.zipWithNext().all { (a, b) -> b.tMs - a.tMs in 1..10_000 })
    }

    @Test fun mutualVisibility() {
        val sat = sat(leo)
        val london = Station("London", 51.5, -0.1)
        val found = Passes.mutual(sat, madrid, london, t0, t0 + 2 * day, mask = 5.0)
        assertTrue(found.isNotEmpty())
        for (range in found) for (t in listOf(range.first, (range.first + range.last) / 2, range.last)) {
            assertTrue(sat.look(madrid, t)!!.el > 4.999 && sat.look(london, t)!!.el > 4.999)
        }
    }

    @Test fun overlappingPasses() {
        fun pass(aos: Long, los: Long) = Pass(1, "p", aos, aos, los, 1.0, 0.0, 0.0, 0.0, 0, 0.0, false)
        val a = pass(0, 100)
        val b = pass(10, 20)
        val c = pass(50, 150)
        val d = pass(150, 200)
        assertEquals(listOf(a to b, a to c), Passes.conflicts(listOf(d, c, b, a)))
    }

    @Test fun manySatellitesAreFast() {
        val start = System.nanoTime()
        var count = 0
        for (i in 0 until 100) {
            val sat = sat(elements(14.5 + i * 0.01, 0.001, 45.0 + i % 50, raan = i * 3.6))
            count += Passes.predict(sat, madrid, t0, t0 + 2 * day).size
        }
        val seconds = (System.nanoTime() - start) / 1e9
        println("$count passes of 100 satellites in $seconds s")
        assertTrue(count > 500 && seconds < 5)
    }
}

/** Against Skyfield (with the sgp4 package and DE421), see resources/passes/generate.py. */
class PassesReferenceTest {
    @Serializable
    private data class RefPass(
        val sat: Int, val station: Int, val mask: Double, val continuous: Boolean, val aos: Double, val tca: Double, val los: Double,
        val maxEl: Double, val visible: Boolean? = null,
    )
    @Serializable
    private data class RefLook(
        val sat: Int, val station: Int, val t: Double, val az: Double, val el: Double, val range: Double, val rangeRate: Double,
        val sunlit: Boolean? = null,
    )
    @Serializable
    private data class RefBody(val station: Int, val t: Double, val sunAz: Double, val sunEl: Double, val moonAz: Double, val moonEl: Double)
    @Serializable
    private data class Reference(
        val fromMs: Double, val toMs: Double, val stations: List<Station>, val satellites: List<Elements>, val passes: List<RefPass>,
        val looks: List<RefLook>, val bodies: List<RefBody>,
    )

    private val ref = Json.decodeFromString<Reference>(javaClass.getResource("/passes/skyfield.json")!!.readText())
    private val sats = ref.satellites.map { Satellite(it) }

    /** Difference of two azimuths, as an angle on the sky. */
    private fun azError(a: Double, b: Double, el: Double) = abs((a - b + 540).mod(360.0) - 180) * cos(Math.toRadians(el))

    @Test fun passes() {
        val errors = mutableListOf<String>()
        var worstTime = 0.0
        var worstEl = 0.0
        for ((i, sat) in sats.withIndex()) for ((j, station) in ref.stations.withIndex()) for (mask in listOf(0.0, 10.0)) {
            if (mask > 0 && ref.satellites[i].meanMotion <= 10) continue
            val expected = ref.passes.filter { it.sat == i && it.station == j && it.mask == mask }
            val found = Passes.predict(sat, station, ref.fromMs.toLong(), ref.toMs.toLong(), mask)
            val what = "${sat.name} ${station.name} $mask"
            if (found.size != expected.size) {
                errors += "$what: ${found.size} passes, expected ${expected.size}"
                continue
            }
            for ((p, r) in found.zip(expected)) {
                val time = maxOf(abs(p.aosMs - r.aos), abs(p.losMs - r.los))
                worstEl = maxOf(worstEl, abs(p.maxEl - r.maxEl))
                worstTime = maxOf(worstTime, time)
                if (p.continuous != r.continuous || time > 1000 || abs(p.maxEl - r.maxEl) > 0.05) {
                    errors += "$what: aos ${p.aosMs - r.aos} ms, los ${p.losMs - r.los} ms, max ${p.maxEl - r.maxEl}, ${p.continuous}"
                }
                if (r.visible != null && p.visible != r.visible) errors += "$what: visible ${p.visible} at ${p.tcaMs}"
            }
        }
        println("passes: worst time $worstTime ms, worst max elevation $worstEl")
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }

    @Test fun lookAngles() {
        var az = 0.0
        var el = 0.0
        var range = 0.0
        var rate = 0.0
        for (r in ref.looks) {
            val now = sats[r.sat].now(ref.stations[r.station], r.t.toLong())!!
            az = maxOf(az, azError(now.look.az, r.az, r.el))
            el = maxOf(el, abs(now.look.el - r.el))
            range = maxOf(range, abs(now.look.range - r.range))
            rate = maxOf(rate, abs(now.look.rangeRate - r.rangeRate))
            if (r.sunlit != null) assertEquals("sunlit ${sats[r.sat].name} ${r.t}", r.sunlit, now.sunlit)
        }
        println("looks: az $az, el $el, range $range km, range rate $rate km/s")
        assertTrue("az $az el $el", az < 0.03 && el < 0.03)
        assertTrue("range $range rate $rate", range < 1.0 && rate < 0.001)
    }

    @Test fun sunAndMoon() {
        var sun = 0.0
        var moon = 0.0
        for (r in ref.bodies) {
            val station = ref.stations[r.station]
            val s = Astro.lookAtBody(station, Astro.sun(r.t), r.t)
            val m = Astro.lookAtBody(station, Astro.moon(r.t), r.t)
            sun = maxOf(sun, abs(s.el - r.sunEl), azError(s.az, r.sunAz, r.sunEl))
            moon = maxOf(moon, abs(m.el - r.moonEl), azError(m.az, r.moonAz, r.moonEl))
        }
        println("sun $sun, moon $moon degrees")
        assertTrue("sun $sun", sun < 0.02)
        assertTrue("moon $moon", moon < 0.3)
    }
}
