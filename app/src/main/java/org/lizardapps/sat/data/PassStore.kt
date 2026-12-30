package org.lizardapps.sat.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lizardapps.sat.appScope
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Passes
import org.lizardapps.sat.core.Satellite
import org.lizardapps.sat.core.Station
import java.util.concurrent.atomic.AtomicInteger

/** Passes of the satellites of the view over the active station, calculated in the background. */
object PassStore {
    const val MAX_SATELLITES = 400              // more than this takes too long on a phone: only the first ones are calculated
    private const val REFRESH_MS = 600_000L
    private const val WORKERS = 4

    data class State(
        val passes: List<Pass> = emptyList(),   // by AOS
        val fromMs: Long = 0,
        val toMs: Long = 0,
        val busy: Boolean = false,
        val progress: Float = 0f,
        val truncated: Boolean = false,         // there were more than MAX_SATELLITES
    )

    private val state = MutableStateFlow(State())
    val flow: StateFlow<State> = state

    private val windowStart = MutableStateFlow<Long?>(null)

    private data class Inputs(
        val satellites: List<Satellite>, val station: Station, val mask: Double, val minMaxEl: Double, val hours: Int, val fromMs: Long?,
    )

    /**
     * Keeps [flow] up to date: calculates again when the shown satellites, the station, the mask, the hours or the window change,
     * and every 10 minutes when the window is "from now".
     */
    @OptIn(FlowPreview::class)
    fun start() {
        appScope.launch {
            val prefs = Prefs.flow.map { p ->
                val station = p.stations.getOrNull(p.station) ?: p.stations.first()
                Inputs(emptyList(), station, p.mask, p.minMaxEl, p.passHours, null)
            }
            combine(Catalog.flow.map { it.shown }, prefs, windowStart) { shown, i, from -> i.copy(satellites = shown, fromMs = from) }
                .distinctUntilChanged()
                .debounce(300)
                .collectLatest { inputs ->
                    calculate(inputs, partial = true)
                    while (inputs.fromMs == null) {
                        delay(REFRESH_MS)
                        state.subscriptionCount.first { it > 0 }
                        // The list on screen stays complete until the new one is ready
                        calculate(inputs, partial = false)
                    }
                }
        }
    }

    private suspend fun calculate(inputs: Inputs, partial: Boolean) = withContext(Dispatchers.Default) {
        val from = inputs.fromMs ?: System.currentTimeMillis()
        val to = from + inputs.hours * 3_600_000L
        val satellites = inputs.satellites.take(MAX_SATELLITES)
        val truncated = inputs.satellites.size > MAX_SATELLITES
        val found = ArrayList<Pass>()
        val next = AtomicInteger()
        var done = 0
        state.update { it.copy(busy = true, progress = 0f) }
        fun publish(busy: Boolean) {
            val (passes, progress) = synchronized(found) {
                found.sortedBy { it.aosMs } to if (busy) done.toFloat() / satellites.size.coerceAtLeast(1) else 1f
            }
            state.value = State(passes, from, to, busy, progress, truncated)
        }
        coroutineScope {
            val publisher = launch {
                while (true) {
                    delay(500)
                    if (partial) publish(true)
                    else state.update { it.copy(progress = synchronized(found) { done.toFloat() / satellites.size.coerceAtLeast(1) }) }
                }
            }
            coroutineScope {
                repeat(WORKERS) {
                    launch {
                        while (isActive) {
                            val sat = satellites.getOrNull(next.getAndIncrement()) ?: break
                            val passes = Passes.predict(sat, inputs.station, from, to, inputs.mask, inputs.minMaxEl) { !isActive }
                            synchronized(found) {
                                found.addAll(passes)
                                done++
                            }
                        }
                    }
                }
            }
            publisher.cancel()
        }
        ensureActive()
        publish(false)
    }

    /** Start of the window: null is now. The length is [PrefsData.passHours]. To look at past days or far ahead. */
    fun window(fromMs: Long?) {
        windowStart.value = fromMs
    }

    /** Passes of one satellite, for its page. */
    suspend fun of(noradId: Int, fromMs: Long, toMs: Long): List<Pass> {
        val sat = Catalog.satellite(noradId) ?: return emptyList()
        val prefs = Prefs.now
        val station = Prefs.station
        return withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            Passes.predict(sat, station, fromMs, toMs, prefs.mask, prefs.minMaxEl) { !context.isActive }
        }
    }
}
