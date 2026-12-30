package org.lizardapps.sat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lizardapps.sat.core.Look
import org.lizardapps.sat.core.PassPoint
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

data class SkyPath(val points: List<PassPoint>, val color: Color, val label: String = "")
data class SkyMark(val id: Int, val label: String, val look: Look, val color: Color, val selected: Boolean = false)

/** Smaller plots are thumbnails: no texts and no minute ticks. */
private val detailFrom = 120.dp
private val cardinals = listOf("N", "E", "S", "W")

private class Dial(size: Size, density: Density) {
    val detail = min(size.width, size.height) >= with(density) { detailFrom.toPx() }
    val center = Offset(size.width / 2, size.height / 2)
    val radius = (min(size.width, size.height) / 2 - with(density) { if (detail) 18.dp.toPx() else 1.dp.toPx() }).coerceAtLeast(1f)

    /** Elevations under the horizon stay on the edge. */
    fun at(az: Double, el: Double): Offset {
        val r = radius * ((90 - el.coerceIn(0.0, 90.0)) / 90).toFloat()
        val a = Math.toRadians(az)
        return Offset(center.x + r * sin(a).toFloat(), center.y - r * cos(a).toFloat())
    }
}

private class Texts(private val measurer: TextMeasurer) {
    private val cache = HashMap<String, TextLayoutResult>()
    operator fun get(text: String) = cache.getOrPut(text) { measurer.measure(text, TextStyle(fontSize = 11.sp)) }
}

/**
 * The sky seen from the station: zenith in the centre, horizon in the edge, north up and east to the right (as a compass on the ground, not as a
 * star map). [heading] turns it so that this azimuth is up. Paths have AOS/LOS marks and ticks each minute; the part in shadow is dashed.
 */
@Composable
fun PolarPlot(
    modifier: Modifier = Modifier, paths: List<SkyPath> = emptyList(), marks: List<SkyMark> = emptyList(),
    heading: Float = 0f, mask: Double = 0.0, onPick: ((Int) -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer()
    val texts = remember(measurer) { Texts(measurer) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val shade = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)

    // The compass turns the short way from 359 to 1.
    val unwrapped = remember { floatArrayOf(heading) }
    unwrapped[0] += ((heading - unwrapped[0]) % 360 + 540) % 360 - 180
    val turn by animateFloatAsState(unwrapped[0], tween(200), label = "heading")

    val currentMarks by rememberUpdatedState(marks)
    val currentHeading by rememberUpdatedState(heading)
    val pick by rememberUpdatedState(onPick)
    val tap = if (onPick == null) Modifier else Modifier.pointerInput(Unit) {
        detectTapGestures { p ->
            val dial = Dial(Size(size.width.toFloat(), size.height.toFloat()), this)
            currentMarks.filter { it.look.el >= 0 }
                .map { it to (dial.at(it.look.az - currentHeading, it.look.el) - p).getDistance() }
                .filter { it.second <= 24.dp.toPx() }
                .minByOrNull { it.second }
                ?.let { pick?.invoke(it.first.id) }
        }
    }
    // Remembered so that the geometry of the paths is kept while only the marks or the heading change.
    val tracks = remember(paths, ink) { Modifier.drawWithCache { tracks(Dial(size, this), paths, texts, ink) { turn } } }

    Box(modifier.aspectRatio(1f).then(tap)) {
        Canvas(Modifier.fillMaxSize()) {
            val dial = Dial(size, this)
            val c = dial.center
            val r = dial.radius
            val thin = Stroke(1.dp.toPx())
            if (mask > 0) {
                val width = r * (mask.coerceAtMost(90.0) / 90).toFloat()
                drawCircle(shade, r - width / 2, c, style = Stroke(width))
            }
            for (el in 0..60 step 30) drawCircle(grid, r * (90 - el) / 90f, c, style = thin)
            rotate(-turn, c) {
                for (az in 0 until 360 step 45) drawLine(grid, c, dial.at(az.toDouble(), 0.0), 1.dp.toPx())
            }
            if (dial.detail) {
                for (el in 30..60 step 30) drawText(texts["$el°"], ink.copy(alpha = 0.6f), Offset(c.x + 2.dp.toPx(), c.y - r * (90 - el) / 90f))
                cardinals.forEachIndexed { i, name ->
                    val t = texts[name]
                    val a = Math.toRadians(i * 90.0 - turn)
                    val d = r + 10.dp.toPx()
                    drawText(t, ink, Offset(c.x + d * sin(a).toFloat() - t.size.width / 2, c.y - d * cos(a).toFloat() - t.size.height / 2))
                }
            }
        }
        Box(Modifier.fillMaxSize().then(tracks))
        Canvas(Modifier.fillMaxSize()) {
            val dial = Dial(size, this)
            for (mark in marks) {
                if (mark.look.el < 0) continue
                val p = dial.at(mark.look.az - turn, mark.look.el)
                val dot = if (dial.detail) 5.dp.toPx() else 3.dp.toPx()
                drawCircle(mark.color, dot, p)
                if (mark.selected) drawCircle(mark.color, dot + 4.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                if (dial.detail && mark.label.isNotEmpty()) {
                    val t = texts[mark.label]
                    val right = p.x + dot + 3.dp.toPx()
                    val x = if (right + t.size.width <= size.width) right else p.x - dot - 3.dp.toPx() - t.size.width
                    drawText(t, mark.color, Offset(x, p.y - t.size.height / 2))
                }
            }
        }
    }
}

private class Track(val color: Color, val lit: Path, val dark: Path, val ticks: List<Pair<Offset, Offset>>, val ends: Pair<Offset, Offset>,
                    val label: String, val top: Offset)

private fun androidx.compose.ui.draw.CacheDrawScope.tracks(dial: Dial, paths: List<SkyPath>, texts: Texts, ink: Color, turn: () -> Float) = run {
    val tick = 3.dp.toPx()
    val built = paths.filter { it.points.size > 1 }.map { path ->
        val points = path.points.map { dial.at(it.look.az, it.look.el) }
        val lit = Path()
        val dark = Path()
        val ticks = ArrayList<Pair<Offset, Offset>>()
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val sunlit = path.points[i].sunlit
            val into = if (sunlit) lit else dark
            // A new sub path only where the light changes: the dashes must not start again in every step.
            if (i == 1 || path.points[i - 1].sunlit != sunlit) into.moveTo(a.x, a.y)
            into.lineTo(b.x, b.y)
            val from = path.points[i - 1].tMs
            val to = path.points[i].tMs
            val minute = Math.floorDiv(to, 60_000) * 60_000
            if (minute > from) {
                val p = a + (b - a) * ((minute - from).toFloat() / (to - from))
                val length = hypot(b.x - a.x, b.y - a.y)
                if (length > 0) {
                    val normal = Offset(a.y - b.y, b.x - a.x) * (tick / length)
                    ticks += (p - normal) to (p + normal)
                }
            }
        }
        val top = points[path.points.indices.maxBy { path.points[it].look.el }]
        Track(path.color, lit, dark, ticks, points.first() to points.last(), path.label, top)
    }
    val solid = Stroke(if (dial.detail) 2.5.dp.toPx() else 1.5.dp.toPx())
    val dashed = Stroke(solid.width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(solid.width * 2.5f, solid.width * 2)))
    onDrawBehind {
        val angle = -turn()
        rotate(angle, dial.center) {
            for (t in built) {
                drawPath(t.lit, t.color, style = solid)
                drawPath(t.dark, t.color, style = dashed)
                if (dial.detail) for ((a, b) in t.ticks) drawLine(t.color, a, b, 1.5.dp.toPx())
                val end = if (dial.detail) 4.dp.toPx() else 2.dp.toPx()
                drawCircle(t.color, end, t.ends.first)
                drawCircle(t.color, end, t.ends.second, style = Stroke(solid.width))
            }
        }
        if (dial.detail) for (t in built) {
            fun label(text: String, p: Offset, color: Color) {
                val layout = texts[text]
                val a = Math.toRadians(angle.toDouble())
                val d = p - dial.center
                val x = dial.center.x + (d.x * cos(a) - d.y * sin(a)).toFloat()
                val y = dial.center.y + (d.x * sin(a) + d.y * cos(a)).toFloat()
                drawText(layout, color, Offset((x + 5.dp.toPx()).coerceAtMost(size.width - layout.size.width).coerceAtLeast(0f),
                    (y - layout.size.height).coerceAtLeast(0f)))
            }
            label("AOS", t.ends.first, ink)
            label("LOS", t.ends.second, ink)
            if (t.label.isNotEmpty()) label(t.label, t.top, t.color)
        }
    }
}
