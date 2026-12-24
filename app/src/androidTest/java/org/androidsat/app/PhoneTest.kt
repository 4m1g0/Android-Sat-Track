package org.androidsat.app

import android.content.Intent
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Prefs
import org.androidsat.app.data.Selection
import org.androidsat.app.data.Tinygs
import org.androidsat.app.data.View
import org.androidsat.app.ui.declination
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * What only a real phone has: compass, position, all the screens at its size. It leaves the preferences as they were.
 * It presses through the accessibility tree: some phones do not let adb touch the screen, and the Compose test rule
 * would run the effects of the app in another thread.
 */
class PhoneTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var before: org.androidsat.app.data.PrefsData
    private lateinit var activity: android.app.Activity
    private fun text(id: Int) = activity.getString(id)

    @Before fun keep() {
        activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        before = Prefs.now
        waitFor("satellites", 30_000) { Catalog.now.all.isNotEmpty() }
    }

    @After fun restore() {
        Selection.set(null)
        Prefs.update { before }
        Thread.sleep(500)
        instrumentation.runOnMainSync { activity.finish() }
    }

    private fun waitFor(what: String, ms: Long = 8000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) {
            assertTrue("timeout: $what", System.currentTimeMillis() < end)
            Thread.sleep(200)
        }
    }

    private fun nodes(node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (node == null) emptyList() else listOf(node.apply { refresh() }) +      // the tree is cached, with old texts
            (0 until node.childCount).flatMap { i -> node.getChild(i)?.let { nodes(it) }.orEmpty() }

    private fun AccessibilityNodeInfo.says(label: String) = text?.toString() == label || contentDescription?.toString() == label

    private fun press(id: Int, last: Boolean = false) {
        val label = text(id)
        fun target() = nodes().filter { it.says(label) }.mapNotNull { n -> generateSequence(n) { it.parent }.firstOrNull { it.isClickable } }
            .let { if (last) it.lastOrNull() else it.firstOrNull() }
        waitFor(label) { target() != null }
        assertTrue("press $label", target()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Thread.sleep(700)
    }

    /** The bar of tabs is the last thing on the screen. */
    private fun tab(id: Int) = press(id, last = true)

    private fun shot(name: String, waitMs: Long = 1500) {
        Thread.sleep(waitMs)
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    @Test fun screens() {
        Prefs.update { it.copy(view = View.Source("fossa")) }
        tab(R.string.tab_passes); shot("passes", 4000)
        tab(R.string.tab_satellites); shot("satellites")
        tab(R.string.tab_more)
        press(R.string.station_control_title); shot("control")
        tab(R.string.tab_globe); shot("globe", 3000)
    }

    /** The three links of a satellite that TinyGS receives. */
    @Test fun links() {
        waitFor("list of TinyGS", 30_000) { Tinygs.flow.value.isNotEmpty() }
        val fossa = Catalog.now.bySource.getValue("fossa")
        Log.i("PhoneTest", "TinyGS: ${Tinygs.flow.value.size}; FOSSA without page: ${fossa.filter { it.noradId !in Tinygs.flow.value }.map { it.name }}")
        val name = fossa.first { it.noradId == 101140 }.name
        tab(R.string.tab_satellites)
        val field = nodes().first { it.isEditable }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "101140") })
        fun row() = nodes().filter { !it.isEditable && it.text?.toString() == name }
            .mapNotNull { n -> generateSequence(n) { it.parent }.firstOrNull { it.isClickable } }.firstOrNull()
        waitFor(name) { row() != null }
        row()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(2000)
        waitFor("link", 40_000) {
            nodes().any { it.text?.toString() == "TinyGS" } || false.also {
                nodes().filter { it.isScrollable }.maxByOrNull { n -> android.graphics.Rect().also { n.getBoundsInScreen(it) }.height() }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                Thread.sleep(500)
            }
        }
        shot("links")
    }

    @Suppress("DEPRECATION")
    private fun systemOrientation(): FloatArray {
        val manager = activity.getSystemService(SensorManager::class.java)
        val done = CountDownLatch(20)
        var last = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) { last = event.values.clone(); done.countDown() }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
        manager.registerListener(listener, manager.getDefaultSensor(Sensor.TYPE_ORIENTATION), SensorManager.SENSOR_DELAY_UI)
        assertTrue(done.await(10, TimeUnit.SECONDS))
        manager.unregisterListener(listener)
        return last
    }

    /** The azimuth of the top edge against the orientation that the system calculates on its own. */
    @Test fun compassAndPointing() {
        Prefs.update { it.copy(view = View.Source("fossa")) }
        Selection.set(Catalog.now.bySource.getValue("fossa").first().noradId)
        tab(R.string.tab_sky)
        press(R.string.station_sky_compass); shot("compass", 3000)
        press(R.string.station_sky_point)
        press(R.string.station_point_top); shot("point", 3000)
        val label = text(R.string.station_point_phone).substringBefore("%1")
        val shown = nodes().mapNotNull { it.text?.toString() }.first { label in it }
        val azimuth = Regex("-?\\d+").findAll(shown.substringAfter(label)).first().value.toDouble()
        val system = systemOrientation()
        val expected = (system[0] + declination(Prefs.station) + 360) % 360
        Log.i("PhoneTest", "$shown; system: azimuth $expected pitch ${system[1]} roll ${system[2]}")
        assertTrue("$azimuth and $expected", abs((azimuth - expected + 540) % 360 - 180) < 10 || abs(system[1]) > 60)
    }

    /** The permission is for the person to give, on the phone: here it only waits. */
    @Test fun position() {
        tab(R.string.tab_more)
        press(R.string.station_title)
        press(R.string.station_add)
        assertTrue("the form had a position already", !located())
        press(R.string.station_use_gps)
        waitFor("position", 75_000) {
            val texts = nodes().mapNotNull { it.text?.toString() }
            assertTrue("no position", text(R.string.station_gps_failed) !in texts && text(R.string.station_gps_off) !in texts)
            located()
        }
    }

    /** A latitude was written in the form. Its value is not logged: it is where the user lives. */
    private fun located() = nodes().any { it.isEditable && it.text?.matches(Regex("-?\\d+[.,]\\d{3,}")) == true }
}
