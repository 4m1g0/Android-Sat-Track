package org.lizardapps.sat

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData
import org.lizardapps.sat.ui.hms
import org.lizardapps.sat.core.Astro
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Passes
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** Alarms before the passes of the favourites. Only the next few are set; each one that fires sets the following. */
object PassAlarms {
    const val ACTION_SHOW_PASS = "org.lizardapps.sat.SHOW_PASS"
    const val EXTRA_NORAD_ID = "noradId"        // Int
    const val EXTRA_TCA_MS = "tcaMs"            // Long

    private const val SLOTS = 8
    private const val HORIZON_MS = 36 * 3_600_000L
    private const val CHANNEL = "passes"
    private val mutex = Mutex()

    suspend fun reschedule(context: Context) = mutex.withLock {
        withContext(Dispatchers.Default) {
            val prefs = Prefs.now
            if (!prefs.notify || prefs.favourites.isEmpty()) return@withContext set(context, emptyList(), prefs)
            // The elements are read in the background: after a boot they may not be there yet. Then the alarms of before stay.
            val catalog = withTimeoutOrNull(30_000) { Catalog.flow.first { it.all.isNotEmpty() } } ?: return@withContext
            val now = System.currentTimeMillis()
            val done = notified(context)
            val passes = prefs.favourites.mapNotNull { catalog.all[it] }.flatMap { sat ->
                Passes.predict(sat, Prefs.station, now, now + HORIZON_MS, prefs.mask, prefs.notifyMinEl) { !isActive }
            }.filter { pass ->
                !pass.continuous && pass.aosMs > now && !quiet(maxOf(now, fireMs(pass, prefs)), prefs) &&
                    done.none { it.first == pass.noradId && abs(it.second - pass.aosMs) < 600_000 }
            }.sortedBy { it.aosMs }.take(SLOTS)
            if (isActive) set(context, passes, prefs)
        }
    }

    private fun fireMs(pass: Pass, prefs: PrefsData) = pass.aosMs - prefs.notifyMinutes * 60_000L

    private fun quiet(ms: Long, prefs: PrefsData): Boolean {
        val from = prefs.notifyQuietFrom ?: return false
        val to = prefs.notifyQuietTo ?: return false
        val hour = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).hour
        return if (from <= to) hour in from until to else hour >= from || hour < to
    }

    private fun alarmIntent(context: Context, slot: Int) = Intent(context, PassReceiver::class.java).setData(Uri.parse("alarm://pass/$slot"))

    private fun set(context: Context, passes: List<Pass>, prefs: PrefsData) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val exact = canBeExact(context)
        for (slot in 0 until SLOTS) {
            val pass = passes.getOrNull(slot)
            if (pass == null) {
                PendingIntent.getBroadcast(context, 0, alarmIntent(context, slot), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                    ?.let { alarms.cancel(it); it.cancel() }
                continue
            }
            val intent = alarmIntent(context, slot)
                .putExtra(EXTRA_NORAD_ID, pass.noradId).putExtra(EXTRA_TCA_MS, pass.tcaMs)
                .putExtra("name", pass.name).putExtra("aos", pass.aosMs).putExtra("los", pass.losMs).putExtra("maxEl", pass.maxEl)
                .putExtra("aosAz", pass.aosAz).putExtra("tcaAz", pass.tcaAz).putExtra("losAz", pass.losAz)
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val at = maxOf(System.currentTimeMillis() + 1000, fireMs(pass, prefs))
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    fun canBeExact(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun store(context: Context) = context.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    /** (satellite, AOS) of the passes already notified, so that a recalculation does not notify them again. */
    private fun notified(context: Context): List<Pair<Int, Long>> = store(context).getStringSet("notified", null).orEmpty()
        .map { it.substringBefore(':').toInt() to it.substringAfter(':').toLong() }

    internal fun fire(context: Context, intent: Intent) {
        val noradId = intent.getIntExtra(EXTRA_NORAD_ID, 0)
        val aos = intent.getLongExtra("aos", 0)
        val los = intent.getLongExtra("los", 0)
        val now = System.currentTimeMillis()
        val kept = notified(context).filter { it.second > now - 86_400_000 } + (noradId to aos)
        store(context).edit().putStringSet("notified", kept.map { "${it.first}:${it.second}" }.toSet()).commit()
        if (now >= los) return

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.station_channel), NotificationManager.IMPORTANCE_HIGH))
        val show = Intent(context, MainActivity::class.java).setAction(ACTION_SHOW_PASS).setData(Uri.parse("pass://$noradId"))
            .putExtra(EXTRA_NORAD_ID, noradId).putExtra(EXTRA_TCA_MS, intent.getLongExtra(EXTRA_TCA_MS, 0))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val name = intent.getStringExtra("name").orEmpty()
        val minutes = ((aos - now) / 60_000.0).roundToInt()
        val title = if (minutes > 0) context.getString(R.string.station_notify_in, name, minutes)
        else context.getString(R.string.station_notify_now, name)
        val direction = { key: String -> Astro.compass(intent.getDoubleExtra(key, 0.0)) }
        val text = context.getString(
            R.string.station_notify_text, intent.getDoubleExtra("maxEl", 0.0).roundToInt(), hms(aos),
            direction("aosAz"), direction("tcaAz"), direction("losAz"))
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, 0, show, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setCategory(Notification.CATEGORY_EVENT)
            .setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(los - now)
            .build()
        manager.notify(noradId, notification)        // ignored by the system without the permission
    }
}

/** An alarm of a pass, or an event after which the alarms have to be set again. */
class PassReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.data?.scheme == "alarm") PassAlarms.fire(context, intent)
        Background.alarms(context)
    }
}
