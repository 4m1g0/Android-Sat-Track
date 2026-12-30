package org.lizardapps.sat.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import kotlin.math.abs

private const val NOT_CONNECTED = "Not connected"
private const val MAX_LINE = 256

/** Line protocol of the Hamlib daemons over one socket. A connection that times out or answers nonsense is dropped: it may be out of step. */
private class HamlibLink(private val host: String, private val port: Int) {
    private val mutex = Mutex()
    @Volatile private var socket: Socket? = null
    private var timeoutMs = 3000

    suspend fun connect(timeout: Int): String? = locked {
        close()
        val s = Socket()
        socket = s      // before connecting, so that close() can interrupt it
        timeoutMs = timeout
        try {
            s.connect(InetSocketAddress(host, port), timeout)
            null
        } catch (e: Exception) {
            close()
            "Cannot connect to $host:$port: ${if (e is SocketTimeoutException) "timeout" else e.message}"
        }
    }

    /** Sends a command answered with "RPRT n". */
    suspend fun command(line: String): String? = locked { send(line) }

    suspend fun commands(vararg lines: String): String? = locked { lines.firstNotNullOfOrNull { send(it) } }

    /** Sends a query answered with [count] lines of numbers, or "RPRT n" on error. */
    suspend fun query(line: String, count: Int): List<Double>? = locked {
        exchange(line, { null }) { read ->
            val values = mutableListOf<Double>()
            while (values.size < count) {
                val reply = read()
                if (reply.startsWith("RPRT ")) return@exchange null
                values += reply.toDoubleOrNull()?.takeIf { it.isFinite() } ?: run { close(); return@exchange null }
            }
            values
        }
    }

    fun close() {
        val s = socket ?: return
        socket = null
        runCatching { s.close() }
    }

    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private fun send(line: String): String? = exchange(line, { it }) { read ->
        val reply = read()
        val code = reply.removePrefix("RPRT ").takeIf { it != reply }?.trim()?.toIntOrNull()
        when (code) {
            0 -> null
            null -> {
                close()
                "Unexpected answer: ${reply.take(40)}"
            }
            else -> "Rejected by the server (RPRT $code)"
        }
    }

    private fun <T> exchange(line: String, failed: (String) -> T, reply: (read: () -> String) -> T): T {
        val s = socket ?: return failed(NOT_CONNECTED)
        return try {
            s.getOutputStream().apply { write("$line\n".toByteArray(Charsets.US_ASCII)); flush() }
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            reply { readLine(s, deadline) }
        } catch (e: IOException) {
            val closedHere = socket !== s
            close()
            failed(
                when {
                    closedHere -> "Connection closed"
                    e is SocketTimeoutException -> "The server does not answer (timeout)"
                    else -> "Connection lost: ${e.message}"
                },
            )
        }
    }

    // Byte by byte: the deadline covers the whole answer, so a server that dribbles cannot hang the caller.
    private fun readLine(s: Socket, deadline: Long): String {
        val input = s.getInputStream()
        val text = StringBuilder()
        while (text.length < MAX_LINE) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException()
            s.soTimeout = left.toInt()
            when (val b = input.read()) {
                -1 -> throw IOException("closed by the server")
                '\n'.code -> return text.toString().trim()
                else -> text.append(b.toChar())
            }
        }
        throw IOException("answer too long")
    }
}

/** Clients of rotctld and rigctld (Hamlib), the same that Gpredict uses. One TCP connection; the calls are suspend, run on IO and never throw. */
class RotatorClient(val host: String, val port: Int = 4533) {
    private val link = HamlibLink(host, port)

    /** Null when it worked, the reason when it did not. */
    suspend fun connect(timeoutMs: Int = 3000): String? = link.connect(timeoutMs)

    suspend fun set(az: Double, el: Double): String? =
        if (az.isFinite() && el.isFinite()) link.command(String.format(Locale.ROOT, "P %.2f %.2f", az, el)) else "Invalid position"

    suspend fun get(): Pair<Double, Double>? = link.query("p", 2)?.let { it[0] to it[1] }

    suspend fun stop(): String? = link.command("S")

    fun close() = link.close()
}

class RigClient(val host: String, val port: Int = 4532) {
    private val link = HamlibLink(host, port)

    suspend fun connect(timeoutMs: Int = 3000): String? = link.connect(timeoutMs)

    suspend fun setFrequency(hz: Long): String? = link.command("F $hz")

    suspend fun getFrequency(): Long? = link.query("f", 1)?.let { it[0].toLong() }

    /** Transmit frequency when the radio works in split; hz null turns split off. */
    suspend fun setSplit(hz: Long?): String? = if (hz == null) link.command("S 0 VFOA") else link.commands("S 1 VFOB", "I $hz")

    suspend fun setMode(mode: String, passbandHz: Int = 0): String? =
        if (mode.matches(Regex("[A-Za-z0-9-]+"))) link.command("M $mode $passbandHz") else "Invalid mode"

    fun close() = link.close()
}

/** Azimuths for rotators: chooses the turn that does not cross the stop in the middle of a pass. */
object RotatorPlan {
    // A satellite hovering around the stop must not make the rotator spin back and forth.
    private const val STOP_SLACK = 1.0

    /**
     * Commands (az, el) for a whole pass. [minAz]..[maxAz] is the range of the rotator (0..360, -180..180 or 0..450);
     * [flip] allows elevations up to 180 with the azimuth on the other side, when that avoids the stop.
     */
    fun plan(points: List<PassPoint>, minAz: Double = 0.0, maxAz: Double = 360.0, flip: Boolean = false): List<Triple<Long, Double, Double>> {
        if (points.isEmpty()) return emptyList()
        val range = minAz..maxAz
        val az = unwrap(points)
        val el = points.map { it.look.el.coerceIn(0.0, 90.0) }
        fun commands(a: List<Double>, e: List<Double>) = points.indices.map { Triple(points[it].tMs, a[it], e[it]) }

        whole(az, range)?.let { return commands(it, el) }
        if (flip) whole(az.map { it + 180 }, range)?.let { a -> return commands(a, el.map { 180 - it }) }
        val starts = turns(az[0], range).ifEmpty { listOf(nearest(az[0], az[0], range)) }
        return commands(starts.map { follow(az, it, range) }.minBy(::travel), el)
    }

    /** Azimuths without the jump at north: each one within half a turn of the previous. */
    private fun unwrap(points: List<PassPoint>): List<Double> {
        var last = points[0].look.az.mod(360.0)
        return points.map { p ->
            last += (p.look.az - last + 180).mod(360.0) - 180
            last
        }
    }

    /** The whole pass moved by full turns so that it fits, preferring the smallest move. */
    private fun whole(az: List<Double>, range: ClosedFloatingPointRange<Double>): List<Double>? {
        val low = az.min()
        val high = az.max()
        val offset = listOf(0.0, -360.0, 360.0, -720.0, 720.0).firstOrNull { low + it >= range.start && high + it <= range.endInclusive }
        return offset?.let { o -> az.map { it + o } }
    }

    private fun turns(az: Double, range: ClosedFloatingPointRange<Double>) = (-3..3).map { az + 360 * it }.filter { it in range }

    /** The command in the range closest to [from] that points at [az], or the closest limit if the rotator cannot get there. */
    private fun nearest(az: Double, from: Double, range: ClosedFloatingPointRange<Double>): Double =
        turns(az, range).minByOrNull { abs(it - from) }
            ?: listOf(range.start, range.endInclusive).minBy { abs((it - az + 180).mod(360.0) - 180) }

    /** Keeps the same turn while it can; unwinds only when the stop is reached. */
    private fun follow(az: List<Double>, start: Double, range: ClosedFloatingPointRange<Double>): List<Double> {
        var offset = start - az[0]
        return az.map { a ->
            val wanted = a + offset
            val held = wanted.coerceIn(range)
            if (abs(wanted - held) <= STOP_SLACK) {
                held
            } else {
                nearest(a, held, range).also { offset = it - a }
            }
        }
    }

    private fun travel(az: List<Double>) = az.zipWithNext { a, b -> abs(b - a) }.sum()
}
