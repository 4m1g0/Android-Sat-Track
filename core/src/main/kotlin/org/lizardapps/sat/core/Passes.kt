package org.lizardapps.sat.core

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

object Passes {
    private const val LIMIT_MS = 2 * 86_400_000L       // how far outside the window the ends of a pass are looked for
    private const val GOLDEN = 0.6180339887498949

    private class Sample(val t: Long, val el: Double)

    /**
     * Passes with some part in [fromMs, toMs], in order, whose highest elevation is at least [minMaxEl]. AOS and LOS are at elevation [mask].
     * A pass that is in progress at a limit of the window is given whole (its AOS may be before [fromMs]). Works backwards in time as well: the window
     * can be in the past. Geostationary and very slow satellites give one [Pass.continuous] pass or none.
     * [cancelled] is asked often; when it says true, returns what it has.
     */
    fun predict(
        sat: Satellite, station: Station, fromMs: Long, toMs: Long,
        mask: Double = 0.0, minMaxEl: Double = 0.0, cancelled: () -> Boolean = { false },
    ): List<Pass> {
        val passes = mutableListOf<Pass>()
        // A decayed satellite is simply not there.
        fun el(t: Long) = sat.look(station, t)?.el ?: -90.0
        val step = step(sat.elements)

        var previous: Sample? = null
        var open = false
        var aos: Long? = null           // null: it was already up where the search started
        var best = Sample(0, -90.0)
        var bestInside = best

        fun close(los: Long?) {
            open = false
            val start = aos ?: fromMs
            val end = los ?: toMs
            if (start > toMs || end < fromMs || start > end) return
            val top = if (aos != null && los != null) best
            else listOf(bestInside, Sample(start, el(start)), Sample(end, el(end))).filter { it.t in start..end }.maxBy { it.el }
            if (top.el < minMaxEl || top.el < mask) return
            passes += pass(sat, station, start, top, end, aos == null && los == null) ?: return
        }

        /** Takes the points in time order; between two of them the elevation is monotonic. */
        fun feed(s: Sample) {
            val last = previous
            if (last != null && s.t <= last.t) return
            previous = s
            if (s.el >= mask) {
                if (!open) {
                    open = true
                    aos = last?.let { crossing(::el, mask, it.t, s.t) }
                    best = s
                    bestInside = Sample(fromMs, -90.0)
                }
                if (s.el > best.el) best = s
                if (s.t in fromMs..toMs && s.el > bestInside.el) bestInside = s
            } else if (open) {
                close(crossing(::el, mask, s.t, last!!.t))
            }
        }

        var t = fromMs
        while (fromMs - t < LIMIT_MS && el(t) >= mask) {
            if (cancelled()) return passes
            t -= step
        }
        t -= 2 * step
        var a = Sample(t, el(t))
        var b = Sample(t + step, el(t + step))
        feed(a)
        while (b.t <= toMs + 2 * step || (open && b.t <= toMs + LIMIT_MS)) {
            if (cancelled()) return passes
            val c = Sample(b.t + step, el(b.t + step))
            // The second condition of each leaves out the extrema that cannot reach the mask, with a wide margin over a parabola.
            val peak = b.el > a.el && b.el >= c.el && b.el + (b.el - minOf(a.el, c.el)) >= mask
            val dip = b.el < a.el && b.el <= c.el && b.el >= mask && b.el - (maxOf(a.el, c.el) - b.el) < mask
            if (peak || dip) {
                val x = extremum(::el, a.t, c.t, if (peak) 1.0 else -1.0)
                if (x.t < b.t) {
                    feed(x)
                    feed(b)
                } else {
                    feed(b)
                    feed(x)
                }
            } else {
                feed(b)
            }
            a = b
            b = c
        }
        if (open) close(null)
        return passes
    }

    /** Coarse step: a fraction of the period, shorter for eccentric orbits, which move much faster at perigee. */
    private fun step(e: Elements): Long {
        val perigee = (1 - e.eccentricity).pow(1.5) / sqrt(1 + e.eccentricity)
        return (e.periodMinutes * 60_000 / 80 * perigee).toLong().coerceIn(15_000, 600_000)
    }

    /** Golden section search of the maximum ([sign] 1) or minimum (-1). */
    private fun extremum(el: (Long) -> Double, from: Long, to: Long, sign: Double): Sample {
        var lo = from
        var hi = to
        var x1 = hi - ((hi - lo) * GOLDEN).toLong()
        var x2 = lo + ((hi - lo) * GOLDEN).toLong()
        var y1 = el(x1)
        var y2 = el(x2)
        while (hi - lo > 50) {
            if (sign * y1 < sign * y2) {
                lo = x1
                x1 = x2
                y1 = y2
                x2 = lo + ((hi - lo) * GOLDEN).toLong()
                y2 = el(x2)
            } else {
                hi = x2
                x2 = x1
                y2 = y1
                x1 = hi - ((hi - lo) * GOLDEN).toLong()
                y1 = el(x1)
            }
        }
        return if (sign * y1 > sign * y2) Sample(x1, y1) else Sample(x2, y2)
    }

    /** Bisection between a time [below] the mask and one [above] it, in either order; returns the side over the mask. */
    private fun crossing(el: (Long) -> Double, mask: Double, below: Long, above: Long): Long {
        var lo = below
        var hi = above
        while (abs(hi - lo) > 5) {
            val mid = (lo + hi) / 2
            if (el(mid) >= mask) hi = mid else lo = mid
        }
        return hi
    }

    private fun pass(sat: Satellite, station: Station, aos: Long, top: Sample, los: Long, continuous: Boolean): Pass? {
        // An end can fall where the model gives no state (decay).
        val tca = sat.look(station, top.t) ?: return null
        val rise = sat.look(station, aos) ?: tca
        val set = sat.look(station, los) ?: tca
        return Pass(
            sat.id, sat.name, aos, top.t, los, top.el, rise.az, tca.az, set.az, sat.orbitNumber(top.t),
            abs(top.t - sat.elements.epochMs) / 86_400_000.0, visible(sat, station, aos, los), continuous,
        )
    }

    private fun visible(sat: Satellite, station: Station, aos: Long, los: Long): Boolean {
        fun dark(t: Long) = Astro.lookAtBody(station, Astro.sun(t.toDouble()), t.toDouble()).el < -6
        fun lit(t: Long) = sat.teme(t)?.let { Astro.sunlit(it.r, t.toDouble()) } == true
        val step = ((los - aos) / 100).coerceIn(10_000, 60_000)
        var t = aos
        var wasDark = dark(t)
        if (wasDark && lit(t)) return true
        while (t < los) {
            val next = minOf(t + step, los)
            val isDark = dark(next)
            if (isDark && lit(next)) return true
            if (isDark != wasDark) {
                // Dusk or dawn between two samples: the satellite may be lit only in the dark part of the step.
                var d = if (isDark) next else t
                var light = if (isDark) t else next
                while (abs(d - light) > 500) {
                    val mid = (d + light) / 2
                    if (dark(mid)) d = mid else light = mid
                }
                if (lit(d)) return true
            }
            t = next
            wasDark = isDark
        }
        return false
    }

    /** The path of a pass, with AOS, TCA and LOS exactly included. */
    fun track(sat: Satellite, station: Station, pass: Pass, stepMs: Long = 10_000): List<PassPoint> {
        require(stepMs > 0)
        val times = (pass.aosMs..pass.losMs step stepMs).toMutableList()
        times += pass.tcaMs
        times += pass.losMs
        return times.distinct().sorted().mapNotNull { t ->
            val teme = sat.teme(t) ?: return@mapNotNull null
            val ms = t.toDouble()
            PassPoint(t, Astro.look(station, Astro.temeToEcef(teme, ms)), Astro.sunlit(teme.r, ms))
        }
    }

    /** Intervals in which both stations see the satellite over [mask], for contacts between them. */
    fun mutual(sat: Satellite, a: Station, b: Station, fromMs: Long, toMs: Long, mask: Double = 0.0): List<LongRange> {
        val first = predict(sat, a, fromMs, toMs, mask, mask)
        val second = predict(sat, b, fromMs, toMs, mask, mask)
        return first.flatMap { p ->
            second.mapNotNull { q ->
                val start = maxOf(p.aosMs, q.aosMs, fromMs)
                val end = minOf(p.losMs, q.losMs, toMs)
                if (start < end) start..end else null
            }
        }
    }

    /** Pairs of passes that overlap: one antenna cannot follow both. Input in any order. */
    fun conflicts(passes: List<Pass>): List<Pair<Pass, Pass>> {
        val sorted = passes.sortedBy { it.aosMs }
        val result = mutableListOf<Pair<Pass, Pass>>()
        for (i in sorted.indices) {
            var j = i + 1
            while (j < sorted.size && sorted[j].aosMs < sorted[i].losMs) result += sorted[i] to sorted[j++]
        }
        return result
    }
}
