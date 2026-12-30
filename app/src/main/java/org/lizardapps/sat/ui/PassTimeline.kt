package org.lizardapps.sat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Station
import java.time.Instant

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private val tickSteps = longArrayOf(5 * MINUTE, 15 * MINUTE, 30 * MINUTE, HOUR, 2 * HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR, 24 * HOUR, 48 * HOUR)
private val nameWidth = 104.dp

/** The visible part of the time axis. A span of zero: not chosen yet. */
class TimeAxis(start: Long = 0, span: Float = 0f) {
    var startMs by mutableLongStateOf(start)
        private set
    var spanMs by mutableFloatStateOf(span)
        private set
    private var fromMs = 0L
    private var toMs = 0L
    var width = 1

    fun bounds(from: Long, to: Long) {
        fromMs = from
        toMs = to.coerceAtLeast(from + HOUR)
        if (spanMs == 0f) move(from, 12f * HOUR) else move(startMs, spanMs)
    }

    private fun move(start: Long, span: Float) {
        val length = toMs - fromMs
        spanMs = span.coerceIn(HOUR.toFloat().coerceAtMost(length.toFloat()), length.toFloat())
        startMs = start.coerceIn(fromMs, (toMs - spanMs.toLong()).coerceAtLeast(fromMs))
    }

    fun pan(px: Float) = move(startMs - (px * spanMs / width).toLong(), spanMs)

    /** [atPx] stays in its place. */
    fun zoom(factor: Float, atPx: Float) {
        val at = startMs + (atPx / width * spanMs).toLong()
        val span = (spanMs / factor).coerceIn(HOUR.toFloat(), (toMs - fromMs).toFloat().coerceAtLeast(HOUR.toFloat()))
        move(at - (atPx / width * span).toLong(), span)
    }

    fun x(tMs: Long, widthPx: Float) = (tMs - startMs) / spanMs * widthPx
}

@Composable
fun rememberTimeAxis(key: Any?): TimeAxis =
    rememberSaveable(key, saver = listSaver({ listOf(it.startMs, it.spanMs) }, { TimeAxis(it[0] as Long, it[1] as Float) })) { TimeAxis() }

/** One row for each satellite: its passes on a common time axis, taller the higher they go. Night at the station is shaded. */
@Composable
fun PassTimeline(
    passes: List<Pass>, fromMs: Long, toMs: Long, station: Station, favourites: Set<Int>, now: State<Long>, axis: TimeAxis,
    onPass: (Pass) -> Unit, onSatellite: (Int) -> Unit, modifier: Modifier = Modifier,
) {
    axis.bounds(fromMs, toMs)
    val rows = remember(passes) { passes.groupBy { it.noradId }.values.sortedBy { it.first().aosMs } }
    val nights by produceState(emptyList<LongRange>(), fromMs, toMs, station) {
        value = withContext(Dispatchers.Default) { nights(station, fromMs, toMs) }
    }
    val measurer = rememberTextMeasurer()
    val labels = remember(measurer, zone()) { HashMap<Long, TextLayoutResult>() }
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val night = Color.Black.copy(alpha = 0.55f)
    val day = MaterialTheme.colorScheme.surfaceContainerHigh
    val nowColor = MaterialTheme.colorScheme.error

    val gestures = Modifier
        .pointerInput(axis) {
            // Two fingers, seen before the list and the drag: those give up when the changes are consumed.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) {
                        axis.zoom(event.calculateZoom(), event.calculateCentroid().x - nameWidth.toPx())
                        axis.pan(event.calculatePan().x)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
        .draggable(rememberDraggableState { axis.pan(it) }, Orientation.Horizontal)

    Column(modifier.then(gestures)) {
        Row(Modifier.fillMaxWidth().height(24.dp)) {
            Spacer(Modifier.width(nameWidth))
            Canvas(Modifier.weight(1f).fillMaxSize().clipToBounds().onSizeChanged { axis.width = it.width.coerceAtLeast(1) }) {
                forTicks(axis, size.width, 64.dp.toPx()) { t, x, midnight ->
                    val text = labels.getOrPut(t) { measurer.measure(if (midnight) day(t) else hm(t), TextStyle(fontSize = 11.sp)) }
                    drawText(text, ink, Offset(x - text.size.width / 2, (size.height - text.size.height) / 2))
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows, key = { it.first().noradId }) { row ->
                val id = row.first().noradId
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (id in favourites) "★ " else "") + row.first().name,
                        Modifier.width(nameWidth).clickable { onSatellite(id) }.padding(horizontal = 8.dp, vertical = 14.dp),
                        color = satelliteColor(id), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                    )
                    Canvas(
                        Modifier.weight(1f).fillMaxSize().clipToBounds().pointerInput(row, axis) {
                            detectTapGestures { p ->
                                val width = size.width.toFloat()
                                fun distance(it: Pass) = maxOf(axis.x(it.aosMs, width) - p.x, p.x - axis.x(it.losMs, width), 0f)
                                row.minByOrNull(::distance)?.takeIf { distance(it) <= 24.dp.toPx() }?.let(onPass)
                            }
                        },
                    ) {
                        val top = 2.dp.toPx()
                        val height = size.height - 2 * top
                        fun band(from: Long, to: Long, color: Color) {
                            val a = axis.x(from, size.width).coerceIn(0f, size.width)
                            val b = axis.x(to, size.width).coerceIn(0f, size.width)
                            if (b > a) drawRect(color, Offset(a, top), Size(b - a, height))
                        }
                        band(fromMs, toMs, day)
                        for (n in nights) band(n.first, n.last, night)
                        forTicks(axis, size.width, 64.dp.toPx()) { _, x, _ -> drawLine(grid, Offset(x, 0f), Offset(x, size.height)) }
                        for (p in row) {
                            val a = axis.x(p.aosMs, size.width)
                            val width = (axis.x(p.losMs, size.width) - a).coerceAtLeast(2.dp.toPx())
                            if (a > size.width || a + width < 0) continue
                            val h = height * (0.25f + 0.75f * (p.maxEl / 90).toFloat())
                            drawRect(elevationColor(p.maxEl), Offset(a, top + height - h), Size(width, h))
                        }
                        val x = axis.x(now.value, size.width)
                        if (x in 0f..size.width) drawLine(nowColor, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                    }
                }
            }
        }
    }
}

/** Round times of the zone, at least [spacing] pixels apart. */
private inline fun forTicks(axis: TimeAxis, width: Float, spacing: Float, action: (tMs: Long, x: Float, midnight: Boolean) -> Unit) {
    if (width <= 0 || axis.spanMs <= 0) return
    val least = axis.spanMs * spacing / width
    val step = tickSteps.firstOrNull { it >= least } ?: tickSteps.last()
    val offset = zone().rules.getOffset(Instant.ofEpochMilli(axis.startMs)).totalSeconds * 1000L
    var t = Math.floorDiv(axis.startMs + offset, step) * step - offset
    while (t <= axis.startMs + axis.spanMs.toLong() + step) {
        action(t, axis.x(t, width), Math.floorMod(t + offset, 24 * HOUR) == 0L)
        t += step
    }
}

/** When the sun is more than 6 degrees under the horizon, to 5 minutes. */
private fun nights(station: Station, fromMs: Long, toMs: Long): List<LongRange> {
    val result = ArrayList<LongRange>()
    var since: Long? = null
    var t = fromMs
    while (t <= toMs) {
        val dark = Astro.lookAtBody(station, Astro.sun(t.toDouble()), t.toDouble()).el < -6
        if (dark && since == null) since = t
        if (!dark && since != null) {
            result += since..t
            since = null
        }
        t += 5 * MINUTE
    }
    since?.let { result += it..toMs }
    return result
}
