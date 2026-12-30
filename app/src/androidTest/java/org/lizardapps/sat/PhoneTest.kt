package org.lizardapps.sat

import android.content.Intent
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.data.Tinygs
import org.lizardapps.sat.data.View
import org.lizardapps.sat.ui.declination
import kotlinx.coroutines.runBlocking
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
    private lateinit var before: org.lizardapps.sat.data.PrefsData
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
        runBlocking { PassAlarms.reschedule(context) }     // the alarms of the user, as before the changes of a test
        instrumentation.runOnMainSync { activity.finish() }
    }

    private fun waitFor(what: String, ms: Long = 8000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) {
            if (System.currentTimeMillis() >= end) throw AssertionError("timeout: $what; on the screen: " +
                nodes().mapNotNull { n -> (n.text ?: n.contentDescription)?.let { "$it${if (n.isClickable) "*" else ""}" } })
            Thread.sleep(200)
        }
    }

    private fun nodes(node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (node == null) emptyList() else listOf(node.apply { refresh() }) +      // the tree is cached, with old texts
            (0 until node.childCount).flatMap { i -> node.getChild(i)?.let { nodes(it) }.orEmpty() }

    /** What has to be pressed for each node that is [wanted]. Not with node.parent, which sometimes gives an old one. */
    private fun pressable(node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow, above: AccessibilityNodeInfo? = null,
                          wanted: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        if (node == null) return emptyList()
        node.refresh()
        val button = if (node.isClickable) node else above
        return listOfNotNull(button.takeIf { wanted(node) }) + (0 until node.childCount).flatMap { pressable(node.getChild(it) ?: return@flatMap emptyList(), button, wanted) }
    }

    private fun AccessibilityNodeInfo.says(label: String) = text?.toString() == label || contentDescription?.toString() == label

    private fun press(id: Int, last: Boolean = false) {
        val label = text(id)
        fun target() = pressable { it.says(label) }.let { if (last) it.lastOrNull() else it.firstOrNull() }
        waitFor(label) { target() != null }
        assertTrue("press $label", target()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Thread.sleep(700)
    }

    /** The bar of tabs is the last thing on the screen. */
    private fun tab(id: Int) = press(id, last = true)

    private fun shot(name: String, waitMs: Long = 1500) {
        Thread.sleep(waitMs)
        val picture = instrumentation.uiAutomation.takeScreenshot()
        // The second place is the one that phone.sh can copy.
        for (dir in listOf(context.getExternalFilesDir(null), File(context.filesDir, "screens").apply { mkdirs() }))
            File(dir, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun open() = instrumentation.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    private fun shows(label: String) = nodes().any { it.text?.toString()?.contains(label) == true }

    private fun back() {
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        Thread.sleep(700)
    }

    /** Scrolls the biggest list until [id] can be pressed. */
    private fun reach(id: Int) = waitFor(text(id), 20_000) {
        pressable { it.says(text(id)) }.isNotEmpty() || false.also {
            nodes().filter { it.isScrollable }.maxByOrNull { n -> android.graphics.Rect().also { n.getBoundsInScreen(it) }.height() }
                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            Thread.sleep(500)
        }
    }

    /** First use, the card of the next pass, its help and what it leads to. With the position of Madrid: nothing of the user is in the pictures. */
    @Test fun firstUseAndNextPass() {
        val memory = context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        val welcomed = memory.getBoolean("welcomed", false)
        try {
            memory.edit().remove("welcomed").commit()
            Prefs.update { PrefsData(imagery = "offline") }
            activity = open()
            waitFor("welcome") { shows(text(R.string.welcome_where)) }
            shot("first_1")
            press(R.string.welcome_type)
            val fields = nodes().filter { it.isEditable }
            for ((field, value) in fields.drop(1).zip(listOf("40.4168", "-3.7038"))) field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })
            press(R.string.station_save)
            waitFor("second step") { shows(text(R.string.welcome_what)) }
            assertTrue("station", Prefs.now.stationChosen && abs(Prefs.station.lat - 40.4168) < 1e-6)
            shot("first_2")
            press(R.string.welcome_stations)
            assertTrue("welcome goes away", !shows(text(R.string.welcome_what)))
            waitFor("card on the globe", 30_000) { shows(text(R.string.next_more)) }
            shot("next_globe", 4000)
            tab(R.string.tab_passes)
            waitFor("card", 30_000) { shows(text(R.string.next_title)) }
            shot("next_passes", 3000)
            press(R.string.help_title)
            shot("help")
            press(R.string.station_close)
            press(R.string.next_more)
            waitFor("pass", 20_000) { shows(text(R.string.passes_do)) || shows(text(R.string.passes_sets)) }
            shot("pass", 4000)
            reach(R.string.passes_more)
            shot("pass_actions")
            back()
            waitFor("card again") { shows(text(R.string.next_title)) }
            press(R.string.next_point)
            waitFor("pointing") { shows(text(R.string.point_how)) }
            shot("next_point", 3000)
            tab(R.string.tab_more)
            shot("more")
            press(R.string.station_settings)
            shot("settings")
            back()
            press(R.string.station_control_title)
            waitFor("no hardware") { shows(text(R.string.control_set_up)) }
            shot("control_none")
            back()
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            Thread.sleep(2000)
            tab(R.string.tab_passes)
            shot("land_passes", 4000)
            tab(R.string.tab_globe)
            shot("land_globe", 6000)
        } finally {
            memory.edit().putBoolean("welcomed", welcomed).commit()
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

    /** The pictures of the README: the ISS over the station that comes by default (not that of the user), and the page of that pass. */
    @Test fun picturesOfTheReadme() {
        Prefs.update { it.copy(stations = PrefsData().stations, station = 0, stationChosen = true, followGps = false, secondStation = null,
            utc = true, imagery = "offline", lighting = true, labels = true, view = View.Source("stations")) }
        val now = System.currentTimeMillis()
        val pass = runBlocking { PassStore.of(25544, now, now + 5 * 86_400_000L) }.maxBy { it.maxEl }
        Selection.focus(25544, pass.aosMs..pass.losMs)
        Clock.set(pass.tcaMs - 60_000, 1.0)
        shot("readme_globe", 12_000)
        context.startActivity(Intent(context, MainActivity::class.java).setAction(PassAlarms.ACTION_SHOW_PASS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(PassAlarms.EXTRA_NORAD_ID, 25544).putExtra(PassAlarms.EXTRA_TCA_MS, pass.tcaMs))
        shot("readme_pass", 5000)
        Clock.live()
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
        fun row() = pressable { !it.isEditable && it.text?.toString() == name }.firstOrNull()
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

    /** A new station with a tap on the globe. It is not saved. */
    @Test fun positionOnTheMap() {
        tab(R.string.tab_more)
        press(R.string.station_title)
        press(R.string.station_add)
        press(R.string.station_map)
        waitFor("panel") { shows(text(R.string.station_map_hint)) }
        Thread.sleep(8000)          // the globe may be loading
        val screen = context.resources.displayMetrics
        val at = android.os.SystemClock.uptimeMillis()
        for ((action, ms) in listOf(android.view.MotionEvent.ACTION_DOWN to 0L, android.view.MotionEvent.ACTION_UP to 60L)) instrumentation.uiAutomation
            .injectInputEvent(android.view.MotionEvent.obtain(at, at + ms, action, screen.widthPixels / 2f, screen.heightPixels / 2f, 0)
                .apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }, true)
        waitFor("place") { pressable { it.says(text(R.string.station_map_use)) }.any { it.isEnabled } }
        shot("place_on_map")
        press(R.string.station_map_use)
        waitFor("coordinates in the form") { located() }
        press(R.string.station_map)
        waitFor("panel again") { shows(text(R.string.station_map_hint)) }
        back()
        waitFor("the form as it was") { located() }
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
