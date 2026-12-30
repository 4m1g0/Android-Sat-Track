package org.lizardapps.sat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lizardapps.sat.R
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Doppler
import org.lizardapps.sat.core.PassPoint
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Elevation and, when there is a frequency, Doppler shift of a pass, on the same time axis. Touching one reads both at that moment. */
@Composable
fun PassCharts(points: List<PassPoint>, downlinkHz: Long?, color: Color, modifier: Modifier = Modifier) {
    if (points.size < 2) return
    var cursor by remember(points) { mutableLongStateOf(points[points.size / 2].tMs) }
    val at = points.minBy { abs(it.tMs - cursor) }
    val move = { fraction: Float ->
        cursor = points.first().tMs + (fraction.coerceIn(0f, 1f) * (points.last().tMs - points.first().tMs)).toLong()
    }
    Column(modifier) {
        Text(stringResource(R.string.passes_chart_elevation, hms(at.tMs), at.look.el, at.look.az, Astro.compass(at.look.az)),
            style = MaterialTheme.typography.bodySmall)
        Chart(points, remember(points) { FloatArray(points.size) { points[it].look.el.toFloat() } }, at.tMs, color, { "${it.roundToInt()}°" }, move)
        if (downlinkHz != null) {
            val shift = Doppler.downlink(downlinkHz.toDouble(), at.look.rangeRate) - downlinkHz
            val tune = mhz(downlinkHz + shift.toLong())
            Text(stringResource(R.string.passes_chart_doppler, tune, kHz(shift)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.passes_chart_link, at.look.rangeRate, at.look.range, Doppler.pathLoss(downlinkHz.toDouble(), at.look.range)),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            val shifts = remember(points, downlinkHz) {
                FloatArray(points.size) { (Doppler.downlink(downlinkHz.toDouble(), points[it].look.rangeRate) - downlinkHz).toFloat() }
            }
            Chart(points, shifts, at.tMs, MaterialTheme.colorScheme.secondary, { kHz(it.toDouble()) }, move)
        }
        Row(Modifier.fillMaxWidth()) {
            Text(hm(points.first().tMs), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
            Text(hm(points.last().tMs), style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun kHz(hz: Double) = String.format(Locale.getDefault(), "%+.2f kHz", hz / 1000)

@Composable
private fun Chart(points: List<PassPoint>, values: FloatArray, cursorMs: Long, color: Color, format: (Float) -> String, onMove: (Float) -> Unit) {
    val measurer = rememberTextMeasurer()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val low = values.min().coerceAtMost(0f)
    val high = values.max().coerceAtLeast(low + 1)
    val from = points.first().tMs
    val span = (points.last().tMs - from).coerceAtLeast(1)
    val top = remember(high) { measurer.measure(format(high), TextStyle(fontSize = 11.sp)) }
    val bottom = remember(low) { measurer.measure(format(low), TextStyle(fontSize = 11.sp)) }
    // The line is built once for a size: moving the cursor only draws it again.
    val line = remember(points, values, color) {
        Modifier.drawWithCache {
            val path = Path()
            points.forEachIndexed { i, p ->
                val x = (p.tMs - from).toFloat() / span * size.width
                val y = size.height * (high - values[i]) / (high - low)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val stroke = Stroke(2.dp.toPx())
            onDrawBehind { drawPath(path, color, style = stroke) }
        }
    }
    Canvas(
        Modifier.fillMaxWidth().height(120.dp)
            .pointerInput(points) { detectTapGestures { onMove(it.x / size.width) } }
            .pointerInput(points) { detectHorizontalDragGestures { change, _ -> onMove(change.position.x / size.width) } }
            .then(line),
    ) {
        drawLine(grid, Offset.Zero, Offset(size.width, 0f))
        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height))
        val zero = size.height * high / (high - low)
        drawLine(grid, Offset(0f, zero), Offset(size.width, zero))
        val x = (cursorMs - from).toFloat() / span * size.width
        val y = size.height * (high - values[points.indexOfFirst { it.tMs == cursorMs }.coerceAtLeast(0)]) / (high - low)
        drawLine(ink, Offset(x, 0f), Offset(x, size.height))
        drawCircle(color, 4.dp.toPx(), Offset(x, y))
        drawText(top, ink, Offset(0f, 0f))
        drawText(bottom, ink, Offset(0f, size.height - bottom.size.height))
    }
}
