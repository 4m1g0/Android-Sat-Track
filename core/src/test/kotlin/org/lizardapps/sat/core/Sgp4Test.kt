package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class Sgp4Test {
    private class Point(val tMs: Double, val expected: State?)
    private class Case(val elements: Elements, val points: MutableList<Point> = mutableListOf())

    private val cases: List<Case> = run {
        val cases = mutableListOf<Case>()
        val text = javaClass.getResource("/sgp4/verification.txt")!!.readText()
        for (line in text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val f = line.split(' ')
            if (f[0] == "S") {
                val n = f.drop(2).map { it.toDouble() }
                cases += Case(Elements("", f[1].toInt(), "", n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]))
            } else {
                val expected = if (f[2] == "error") null else f.drop(2).map { it.toDouble() }.let {
                    State(Vec3(it[0], it[1], it[2]), Vec3(it[3], it[4], it[5]))
                }
                cases.last().points += Point(f[1].toDouble(), expected)
            }
        }
        cases
    }

    @Test
    fun matchesTheVerificationSet() {
        assertEquals(33, cases.size)
        val failures = mutableListOf<String>()
        var worstR = 0.0
        var worstV = 0.0
        for (case in cases) {
            val sgp4 = Sgp4(case.elements)
            for (p in case.points) {
                val state = sgp4.propagate(p.tMs)
                val where = "${case.elements.noradId} at ${(p.tMs - case.elements.epochMs) / 60_000.0} min"
                if (p.expected == null || state == null) {
                    if (state != p.expected) failures += "$where: got $state, expected ${p.expected}"
                    continue
                }
                val dr = (state.r - p.expected.r).length
                val dv = (state.v - p.expected.v).length
                worstR = maxOf(worstR, dr)
                worstV = maxOf(worstV, dv)
                if (!(dr < 1e-5 && dv < 1e-8)) failures += "$where: position off $dr km, velocity off $dv km/s"
            }
        }
        println("${cases.sumOf { it.points.size }} points, worst position error $worstR km, worst velocity error $worstV km/s")
        assertTrue("${failures.size} failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun deepSpaceObjectIsThreadSafe() {
        // Half day resonance: the integrator has state to mix up.
        val case = cases.first { it.elements.noradId == 8195 }
        val sgp4 = Sgp4(case.elements)
        val times = (-200..200).map { case.elements.epochMs + it * 3_600_000.0 * 7 }
        val alone = times.map { sgp4.propagate(it) }
        assertTrue(alone.any { it != null })
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 32).map { k ->
                Callable {
                    val order = times.indices.shuffled(kotlin.random.Random(k))
                    repeat(3) { for (i in order) assertEquals(alone[i], sgp4.propagate(times[i])) }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun impossibleInputsGiveNull() {
        val good = cases.first { it.elements.noradId == 6251 }.elements
        assertNotNull(Sgp4(good).propagate(good.epochMs))
        val bad = listOf(
            good.copy(eccentricity = 1.0), good.copy(eccentricity = 1.5), good.copy(eccentricity = -0.1), good.copy(meanMotion = 0.0),
            good.copy(meanMotion = -1.0), good.copy(meanMotion = Double.NaN), good.copy(inclination = Double.NaN),
            good.copy(bstar = Double.POSITIVE_INFINITY), good.copy(epochMs = Double.NaN), good.copy(meanMotion = 1e9),
        )
        for (elements in bad) assertNull(elements.toString(), Sgp4(elements).propagate(good.epochMs))
        for (t in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e300)) assertNull(Sgp4(good).propagate(t))
    }

    @Test
    fun speed() {
        for ((label, id) in listOf("LEO" to 6251, "deep space, half day resonance" to 8195)) {
            val case = cases.first { it.elements.noradId == id }
            val sgp4 = Sgp4(case.elements)
            var sum = 0.0
            fun run() {
                for (i in 0 until 100_000) sum += sgp4.propagate(case.elements.epochMs + i * 1000.0)!!.r.x
            }
            run()
            val start = System.nanoTime()
            run()
            println("100000 propagations, $label: ${(System.nanoTime() - start) / 1_000_000} ms")
            assertTrue(sum.isFinite())
        }
    }
}
