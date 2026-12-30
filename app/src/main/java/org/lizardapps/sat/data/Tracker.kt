package org.lizardapps.sat.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lizardapps.sat.appScope
import org.lizardapps.sat.core.Doppler
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Passes
import org.lizardapps.sat.core.RigClient
import org.lizardapps.sat.core.RotatorClient
import org.lizardapps.sat.core.RotatorPlan
import org.lizardapps.sat.core.Satellite
import org.lizardapps.sat.core.Transmitter
import kotlin.math.abs
import kotlin.math.roundToLong

/** Control of a rotator and a radio through Hamlib, in real time. It goes on while the application is open, whatever screen is shown. */
object Tracker {
    enum class Link { OFF, CONNECTING, ON }
    enum class RotatorStatus { IDLE, WAITING, TRACKING, FINISHED, NO_PASS, OUT_OF_RANGE }

    data class State(
        val noradId: Int? = null,
        val transmitterId: String? = null,
        val downOffset: Long = 0,
        val upOffset: Long = 0,

        val rotator: Link = Link.OFF,
        val rotatorError: String? = null,
        val tracking: Boolean = false,
        val status: RotatorStatus = RotatorStatus.IDLE,
        val target: Pair<Double, Double>? = null,       // last command: az, el
        val position: Pair<Double, Double>? = null,     // what the rotator answers
        val threshold: Double = 2.0,
        val park: Boolean = false,                      // after the pass: park instead of stop

        val rig: Link = Link.OFF,
        val rigError: String? = null,
        val tuning: Boolean = false,
        val rigHz: Long? = null,
        val cycleMs: Long = 1000,
        val minChangeHz: Long = 10,
    )

    private const val RETRY_MS = 3000L
    private val state = MutableStateFlow(State())
    val flow: StateFlow<State> = state

    private val rotatorLock = Mutex()                   // one exchange at a time, and no command after a stop
    @Volatile private var rotator: RotatorClient? = null
    private var rotatorJob: Job? = null
    private var rigJob: Job? = null

    fun select(noradId: Int?, transmitterId: String?) {
        if (noradId != state.value.noradId) {
            stop()
            state.update { it.copy(noradId = noradId, target = null, status = RotatorStatus.IDLE) }
        }
        if (transmitterId != state.value.transmitterId) state.update { it.copy(transmitterId = transmitterId, downOffset = 0, upOffset = 0) }
    }

    fun offsets(down: Long, up: Long) = state.update { it.copy(downOffset = down, upOffset = up) }
    fun rotatorOptions(threshold: Double, park: Boolean) = state.update { it.copy(threshold = threshold, park = park) }
    fun rigOptions(cycleMs: Long, minChangeHz: Long) = state.update { it.copy(cycleMs = cycleMs, minChangeHz = minChangeHz) }
    fun track(on: Boolean) = if (on) state.update { it.copy(tracking = true, status = RotatorStatus.IDLE) } else stop()
    fun tune(on: Boolean) = state.update { it.copy(tuning = on) }

    /** Stops the rotator and leaves both devices alone. */
    fun stop() {
        state.update { it.copy(tracking = false, tuning = false, status = RotatorStatus.IDLE) }
        appScope.launch { rotatorLock.withLock { rotator?.stop()?.let { error -> state.update { it.copy(rotatorError = error) } } } }
    }

    /** What to tune now: receive and transmit, Hz, corrected with [rangeRate]. */
    fun frequencies(t: Transmitter, rangeRate: Double, downOffset: Long, upOffset: Long): Pair<Long?, Long?> {
        val low = t.downlinkLow
        val high = t.downlinkHigh
        val down = low?.let { (if (high != null) (it + high) / 2 else it) + downOffset }
        val up = down?.let { Doppler.transponderUplink(t, it) } ?: t.uplinkLow
        return down?.let { Doppler.downlink(it.toDouble(), rangeRate).roundToLong() } to
            up?.let { Doppler.uplink((it + upOffset).toDouble(), rangeRate).roundToLong() }
    }

    fun connectRotator() {
        val previous = rotatorJob
        rotatorJob = appScope.launch {
            previous?.cancelAndJoin()
            while (isActive) {
                state.update { it.copy(rotator = Link.CONNECTING) }
                val client = RotatorClient(Prefs.now.rotatorHost, Prefs.now.rotatorPort)
                try {
                    val error = client.connect()
                    state.update { it.copy(rotatorError = error) }
                    if (error == null) {
                        rotator = client
                        state.update { it.copy(rotator = Link.ON) }
                        drive(client)
                    }
                } finally {
                    withContext(NonCancellable) {
                        rotatorLock.withLock {
                            client.stop()
                            rotator = null
                            client.close()
                        }
                    }
                    state.update { it.copy(rotator = Link.OFF, position = null, target = null) }
                }
                delay(RETRY_MS)
            }
        }
    }

    fun disconnectRotator() {
        state.update { it.copy(tracking = false, status = RotatorStatus.IDLE, rotatorError = null) }
        rotatorJob?.cancel()
    }

    private data class Plan(val key: List<Any>, val pass: Pass?, val commands: List<Triple<Long, Double, Double>>, val madeMs: Long)

    private fun plan(sat: Satellite, key: List<Any>, now: Long): Plan {
        val prefs = Prefs.now
        val station = Prefs.station
        val pass = Passes.predict(sat, station, now, now + 48 * 3_600_000L, prefs.mask).firstOrNull { it.losMs > now }
        val commands = if (pass == null || pass.continuous) emptyList() else RotatorPlan.plan(
            Passes.track(sat, station, pass, maxOf(1000L, pass.durationMs / 2000)), prefs.rotatorMinAz, prefs.rotatorMaxAz, prefs.rotatorFlip)
        return Plan(key, pass, commands, now)
    }

    /** Cycle of one second until the connection fails. */
    private suspend fun drive(client: RotatorClient) {
        var plan: Plan? = null
        var sent: Pair<Double, Double>? = null
        var inPass = false
        // The rotator may still be moving to a command of before the connection was lost.
        rotatorLock.withLock { if (!state.value.tracking) client.stop() }
        while (true) {
            val s = state.value
            val sat = s.noradId?.let { Catalog.satellite(it) }
            val now = System.currentTimeMillis()
            if (s.tracking && sat != null) {
                val prefs = Prefs.now
                val key = listOf(sat.elements, Prefs.station, prefs.mask, prefs.rotatorMinAz, prefs.rotatorMaxAz, prefs.rotatorFlip)
                var current = plan
                if (inPass && current?.pass != null && now >= current.pass.losMs && current.key == key) {
                    finish(client, s.park)
                    inPass = false
                    plan = null
                    sent = null
                } else {
                    val over = current?.pass?.let { now >= it.losMs } ?: (current != null && now - current.madeMs > 60_000)
                    if (current == null || current.key != key || over) current = plan(sat, key, now).also { plan = it }
                    val pass = current.pass
                    inPass = pass != null && !pass.continuous && now >= pass.aosMs
                    val wanted = when {
                        pass == null -> null
                        pass.continuous -> sat.look(Prefs.station, now)?.let { look -> turn(look.az)?.let { it to look.el.coerceAtLeast(0.0) } }
                        else -> (current.commands.lastOrNull { it.first <= now } ?: current.commands.firstOrNull())?.let { it.second to it.third }
                    }
                    val valid = wanted != null && wanted.first in prefs.rotatorMinAz..prefs.rotatorMaxAz
                    val command = wanted?.let { it.first to it.second.coerceIn(0.0, if (prefs.rotatorFlip) 180.0 else 90.0) }
                    val status = when {
                        pass == null -> RotatorStatus.NO_PASS
                        !valid -> RotatorStatus.OUT_OF_RANGE
                        inPass || pass.continuous -> RotatorStatus.TRACKING
                        else -> RotatorStatus.WAITING
                    }
                    state.update { if (it.tracking) it.copy(status = status) else it }
                    val last = sent
                    if (valid && command != null && (last == null || abs(command.first - last.first) >= s.threshold ||
                            abs(command.second - last.second) >= s.threshold)) {
                        rotatorLock.withLock {
                            if (state.value.tracking && state.value.noradId == s.noradId) {
                                val error = client.set(command.first, command.second)
                                if (error == null) sent = command
                                state.update { it.copy(rotatorError = error, target = command) }
                            }
                        }
                    }
                }
            } else {
                sent = null
                inPass = false
                plan = null
            }
            val position = rotatorLock.withLock { client.get() }
            if (position == null) {
                state.update { it.copy(rotatorError = it.rotatorError ?: "no answer from the rotator") }
                return
            }
            state.update { it.copy(position = position) }
            delay(1000)
        }
    }

    /** The turn of [az] that the rotator can reach, or null. */
    private fun turn(az: Double): Double? =
        listOf(az, az + 360, az - 360).firstOrNull { it in Prefs.now.rotatorMinAz..Prefs.now.rotatorMaxAz }

    private suspend fun finish(client: RotatorClient, park: Boolean) = rotatorLock.withLock {
        if (!state.value.tracking) return@withLock
        val home = if (park) (turn(0.0) ?: Prefs.now.rotatorMinAz) to 0.0 else null
        val error = if (home != null) client.set(home.first, home.second) else client.stop()
        state.update { it.copy(tracking = false, status = RotatorStatus.FINISHED, rotatorError = error, target = home ?: it.target) }
    }

    fun connectRig() {
        val previous = rigJob
        rigJob = appScope.launch {
            previous?.cancelAndJoin()
            while (isActive) {
                state.update { it.copy(rig = Link.CONNECTING) }
                val client = RigClient(Prefs.now.rigHost, Prefs.now.rigPort)
                try {
                    val error = client.connect()
                    state.update { it.copy(rigError = error) }
                    if (error == null) {
                        state.update { it.copy(rig = Link.ON) }
                        tuneLoop(client)
                    }
                } finally {
                    client.close()
                    state.update { it.copy(rig = Link.OFF, rigHz = null) }
                }
                delay(RETRY_MS)
            }
        }
    }

    fun disconnectRig() {
        state.update { it.copy(tuning = false, rigError = null) }
        rigJob?.cancel()
    }

    private val rigModes = setOf("FM", "USB", "LSB", "CW", "AM")

    private suspend fun tuneLoop(client: RigClient) {
        var sentRx: Long? = null
        var sentTx: Long? = null
        var modeOf: String? = null
        var split = false
        try {
            while (true) {
                val s = state.value
                val sat = s.noradId?.let { Catalog.satellite(it) }
                val transmitter = s.noradId?.let { id -> Radios.of(id).find { it.id == s.transmitterId } }
                val look = sat?.look(Prefs.station, System.currentTimeMillis())
                var error: String? = null
                if (s.tuning && transmitter != null && look != null) {
                    val (rx, tx) = frequencies(transmitter, look.rangeRate, s.downOffset, s.upOffset)
                    if (modeOf != transmitter.id) {
                        val mode = transmitter.mode.uppercase()
                        if (mode in rigModes) error = client.setMode(mode)
                        modeOf = transmitter.id
                        sentRx = null
                        sentTx = null
                    }
                    if (rx != null && sentRx.let { it == null || abs(rx - it) >= s.minChangeHz }) {
                        val failed = client.setFrequency(rx)
                        if (failed == null) sentRx = rx else error = failed
                    }
                    if (Prefs.now.rigSplit && tx != null) {
                        if (sentTx.let { it == null || abs(tx - it) >= s.minChangeHz }) {
                            val failed = client.setSplit(tx)
                            if (failed == null) { sentTx = tx; split = true } else error = failed
                        }
                    } else if (split) {
                        error = client.setSplit(null)
                        split = false
                        sentTx = null
                    }
                    state.update { it.copy(rigError = error) }
                } else {
                    sentRx = null
                    sentTx = null
                    modeOf = null
                }
                val dial = client.getFrequency()
                if (dial == null) {
                    state.update { it.copy(rigError = it.rigError ?: "no answer from the radio") }
                    return
                }
                state.update { it.copy(rigHz = dial) }
                delay(s.cycleMs)
            }
        } finally {
            if (split) withContext(NonCancellable) { client.setSplit(null) }
        }
    }
}
