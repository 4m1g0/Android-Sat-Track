package org.androidsat.app.data

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The time of the simulation, shared by all the screens: real time, or any moment of the past or future at any speed, also backwards. */
object Clock {
    /** At [realMs] (elapsedRealtime) it was [simMs], and it advances [rate] seconds a second. [live]: it is the time of the phone. */
    data class State(val live: Boolean = true, val simMs: Long = 0, val realMs: Long = 0, val rate: Double = 1.0)

    private val state = MutableStateFlow(State())
    val flow: StateFlow<State> = state

    fun now(s: State = state.value): Long =
        if (s.live) System.currentTimeMillis() else s.simMs + ((SystemClock.elapsedRealtime() - s.realMs) * s.rate).toLong()

    fun live() { state.value = State() }
    fun set(tMs: Long, rate: Double = state.value.rate.takeIf { !state.value.live } ?: 1.0) {
        state.value = State(false, tMs, SystemClock.elapsedRealtime(), rate)
    }
    /** 0 pauses; negative goes backwards. */
    fun rate(rate: Double) = set(now(), rate)
}

/** The satellite chosen in any screen: NORAD number or null. */
object Selection {
    /** The globe must go to the satellite; [arc] is AOS and LOS of the pass to mark. Not a data class: asking twice for the same is two requests. */
    class Focus(val noradId: Int, val arc: LongRange?)

    private val state = MutableStateFlow<Int?>(null)
    val flow: StateFlow<Int?> = state
    private val focusState = MutableStateFlow<Focus?>(null)
    val focus: StateFlow<Focus?> = focusState

    fun set(noradId: Int?) { state.value = noradId }
    fun focus(noradId: Int, arc: LongRange? = null) {
        state.value = noradId
        focusState.value = Focus(noradId, arc)
    }
}
