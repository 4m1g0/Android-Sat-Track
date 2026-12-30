package org.lizardapps.sat.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Locale
import kotlin.concurrent.thread

class HamlibTest {
    private val received = Collections.synchronizedList(mutableListOf<String>())
    private var server: ServerSocket? = null

    /** [answer] returns what to write for a command; null closes the connection, "" stays silent. */
    private fun serve(answer: (String) -> String?): Int {
        val s = ServerSocket(0)
        server = s
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val client: Socket = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        client.use {
                            val reader = it.getInputStream().bufferedReader()
                            while (true) {
                                val line = reader.readLine() ?: break
                                received += line
                                val reply = answer(line) ?: break
                                it.getOutputStream().write(reply.toByteArray())
                                it.getOutputStream().flush()
                            }
                        }
                    }
                }
            }
        }
        return s.localPort
    }

    @After fun stop() {
        server?.close()
    }

    @Test fun rotatorCommandsWithDotWhateverTheLocale() = runBlocking {
        val port = serve { if (it == "p") "123.500000\n45.000000\n" else "RPRT 0\n" }
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            val rotator = RotatorClient("127.0.0.1", port)
            assertNull(rotator.connect())
            assertNull(rotator.set(12.5, 3.0))
            assertEquals(123.5 to 45.0, rotator.get())
            assertNull(rotator.stop())
            rotator.close()
            assertEquals(listOf("P 12.50 3.00", "p", "S"), received.toList())
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun rigCommands() = runBlocking {
        val port = serve { if (it == "f") "145800000\n" else "RPRT 0\n" }
        val rig = RigClient("127.0.0.1", port)
        assertNull(rig.connect())
        assertNull(rig.setFrequency(145_800_000))
        assertEquals(145_800_000L, rig.getFrequency())
        assertNull(rig.setSplit(435_000_000))
        assertNull(rig.setSplit(null))
        assertNull(rig.setMode("FM", 15000))
        assertNotNull(rig.setMode("FM\nF 1"))
        rig.close()
        assertEquals(listOf("F 145800000", "f", "S 1 VFOB", "I 435000000", "S 0 VFOA", "M FM 15000"), received.toList())
    }

    @Test fun errorAnswerKeepsTheConnection() = runBlocking {
        val port = serve { if (it == "F 1" || it == "f" || it.startsWith("S 1")) "RPRT -1\n" else "RPRT 0\n" }
        val rig = RigClient("127.0.0.1", port)
        assertNull(rig.connect())
        assertTrue(rig.setFrequency(1)!!.contains("RPRT -1"))
        assertNull(rig.getFrequency())
        assertNotNull(rig.setSplit(5))
        assertTrue("I must not follow a failed S", received.none { it.startsWith("I") })
        assertNull(rig.setFrequency(2))
    }

    @Test fun garbageDropsTheConnectionAndReconnectWorks() = runBlocking {
        var bad = true
        val port = serve { if (bad) "<html>\nfoo\n" else "RPRT 0\n" }
        val rotator = RotatorClient("127.0.0.1", port)
        assertNull(rotator.connect())
        assertTrue(rotator.set(1.0, 2.0)!!.startsWith("Unexpected answer"))
        assertEquals("Not connected", rotator.stop())
        assertNull(rotator.connect())
        assertNull(rotator.get())
        bad = false
        assertNull(rotator.connect())
        assertNull(rotator.stop())
    }

    @Test fun serverThatStopsAnsweringTimesOut() = runBlocking {
        val port = serve { "" }
        val rotator = RotatorClient("127.0.0.1", port)
        assertNull(rotator.connect(300))
        val start = System.currentTimeMillis()
        assertTrue(rotator.stop()!!.contains("timeout"))
        assertTrue(System.currentTimeMillis() - start in 250..2000)
    }

    @Test fun dribblingServerCannotStretchTheLimit() = runBlocking {
        val s = ServerSocket(0)
        server = s
        thread(isDaemon = true) {
            runCatching {
                s.accept().use {
                    repeat(100) { _ ->
                        it.getOutputStream().write('1'.code)
                        Thread.sleep(100)
                    }
                }
            }
        }
        val rig = RigClient("127.0.0.1", s.localPort)
        assertNull(rig.connect(500))
        val start = System.currentTimeMillis()
        assertNull(rig.getFrequency())
        assertTrue(System.currentTimeMillis() - start < 2000)
    }

    @Test fun serverClosesThenNextConnectionWorks() = runBlocking {
        var close = true
        val port = serve { if (close) null else "RPRT 0\n" }
        val rotator = RotatorClient("127.0.0.1", port)
        assertNull(rotator.connect())
        assertTrue(rotator.stop()!!.startsWith("Connection lost"))
        close = false
        assertNull(rotator.connect())
        assertNull(rotator.stop())
    }

    @Test fun closeUnblocksAPendingRead() = runBlocking {
        val port = serve { "" }
        val rotator = RotatorClient("127.0.0.1", port)
        assertNull(rotator.connect(20_000))
        val start = System.currentTimeMillis()
        val pending = async { rotator.stop() }
        while (received.isEmpty()) delay(10)
        rotator.close()
        rotator.close()
        assertEquals("Connection closed", pending.await())
        assertTrue(System.currentTimeMillis() - start < 5000)
    }

    @Test fun nobodyListening() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(RigClient("127.0.0.1", port).connect()!!.startsWith("Cannot connect"))
        assertEquals("Not connected", RigClient("127.0.0.1", port).setFrequency(1))
        assertNotNull(RotatorClient("no-such-host.invalid").connect())
        assertNotNull(RotatorClient("127.0.0.1", 700_000).connect())
    }

    @Test fun concurrentCallsDoNotMix() = runBlocking {
        val port = serve { if (it == "p") "1.0\n2.0\n" else "RPRT 0\n" }
        val rotator = RotatorClient("127.0.0.1", port)
        assertNull(rotator.connect())
        val results = (1..20).map { async { if (it % 2 == 0) rotator.get() == 1.0 to 2.0 else rotator.stop() == null } }.awaitAll()
        assertTrue(results.all { it })
    }

    private fun installed(name: String) = System.getenv("PATH").split(File.pathSeparator).map { File(it, name) }.firstOrNull { it.canExecute() }

    /** Runs the real daemon with the dummy model, when Hamlib is installed. */
    private fun withDaemon(name: String, test: suspend (Int) -> Unit) {
        val program = installed(name)
        assumeTrue("$name not installed", program != null)
        val port = ServerSocket(0).use { it.localPort }
        val process = ProcessBuilder(program!!.path, "-m", "1", "-T", "127.0.0.1", "-t", "$port")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            runBlocking { test(port) }
        } finally {
            process.destroy()
        }
    }

    @Test fun realRotctld() = withDaemon("rotctld") { port ->
        val rotator = RotatorClient("127.0.0.1", port)
        var error = rotator.connect()
        repeat(50) { if (error != null) { delay(100); error = rotator.connect() } }
        assertNull(error)
        assertNull(rotator.set(10.0, 20.0))
        assertNotNull(rotator.get())
        assertNull(rotator.stop())
    }

    @Test fun realRigctld() = withDaemon("rigctld") { port ->
        val rig = RigClient("127.0.0.1", port)
        var error = rig.connect()
        repeat(50) { if (error != null) { delay(100); error = rig.connect() } }
        assertNull(error)
        assertNull(rig.setFrequency(145_800_000))
        assertEquals(145_800_000L, rig.getFrequency())
        assertNull(rig.setSplit(435_000_000))
        assertNull(rig.setSplit(null))
        assertNull(rig.setMode("FM"))
    }

    /** RotatorPlan: azimuths every [step] degrees from [from] to [to], elevation rising and falling. */
    private fun track(from: Int, to: Int, step: Int = 5): List<PassPoint> {
        val az = if (to > from) (from..to step step).toList() else (from downTo to step step).toList()
        return az.mapIndexed { i, a ->
            val el = 40.0 - 40.0 * kotlin.math.abs(2.0 * i / (az.size - 1) - 1)
            PassPoint(i * 10_000L, Look(a.mod(360).toDouble(), el, 1000.0, 0.0), true)
        }
    }

    private fun check(
        points: List<PassPoint>, plan: List<Triple<Long, Double, Double>>, min: Double, max: Double, flipped: Boolean = false,
    ) {
        assertEquals(points.size, plan.size)
        points.zip(plan).forEach { (p, c) ->
            assertTrue("az ${c.second} out of $min..$max", c.second in min..max)
            assertEquals(p.tMs, c.first)
            val wanted = if (flipped) p.look.az + 180 else p.look.az
            assertEquals("az for ${p.look.az}", 0.0, (c.second - wanted + 180).mod(360.0) - 180, 1e-9)
            assertEquals(if (flipped) 180 - p.look.el else p.look.el, c.third, 1e-9)
        }
    }

    private fun jumps(plan: List<Triple<Long, Double, Double>>) = plan.zipWithNext().count { (a, b) -> kotlin.math.abs(b.second - a.second) > 180 }

    @Test fun northCrossingWithPlainRotatorUnwindsOnce() {
        for (points in listOf(track(320, 400), track(40, -40))) {
            val plan = RotatorPlan.plan(points)
            check(points, plan, 0.0, 360.0)
            assertEquals(1, jumps(plan))
        }
    }

    @Test fun northCrossingWithFlip() {
        val points = track(320, 400)
        val plan = RotatorPlan.plan(points, flip = true)
        check(points, plan, 0.0, 360.0, flipped = true)
        assertEquals(0, jumps(plan))
    }

    @Test fun northCrossingWith450() {
        for (points in listOf(track(320, 400), track(40, -40))) {
            val plan = RotatorPlan.plan(points, 0.0, 450.0, flip = true)
            check(points, plan, 0.0, 450.0)
            assertEquals(0, jumps(plan))
        }
    }

    @Test fun northCrossingWithHalfTurnRange() {
        val points = track(320, 400)
        val plan = RotatorPlan.plan(points, -180.0, 180.0)
        check(points, plan, -180.0, 180.0)
        assertEquals(0, jumps(plan))
        assertEquals(-40.0, plan.first().second, 1e-9)
    }

    @Test fun southCrossingWithHalfTurnRange() {
        val points = track(140, 220)
        val plan = RotatorPlan.plan(points, -180.0, 180.0)
        check(points, plan, -180.0, 180.0)
        assertEquals(1, jumps(plan))
        val flipped = RotatorPlan.plan(points, -180.0, 180.0, flip = true)
        check(points, flipped, -180.0, 180.0, flipped = true)
        assertEquals(0, jumps(flipped))
    }

    @Test fun hoveringAtTheStopDoesNotSpin() {
        val points = listOf(359.9, 0.1, 359.8, 0.2, 359.9).mapIndexed { i, az -> PassPoint(i * 1000L, Look(az, 30.0, 1000.0, 0.0), true) }
        val plan = RotatorPlan.plan(points)
        assertEquals(0, jumps(plan))
        assertTrue(plan.all { it.second in 0.0..360.0 })
    }

    @Test fun narrowRangeStaysInside() {
        assertTrue(RotatorPlan.plan(track(0, 355), 90.0, 270.0).all { it.second in 90.0..270.0 })
        assertEquals(emptyList<Any>(), RotatorPlan.plan(emptyList()))
    }
}
