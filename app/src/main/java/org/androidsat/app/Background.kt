package org.androidsat.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Prefs
import java.util.concurrent.TimeUnit

/** Periodic update of the sources (WorkManager) and alarms before the passes. */
object Background {
    private val requests = MutableStateFlow(0)
    private var watching = false

    /** Idempotent: called at each start, and when the preferences or the passes change. */
    fun schedule(context: Context) {
        val app = context.applicationContext
        enqueueUpdates(app)
        // Without network the update does not run, and a day without passes breaks the chain of alarms.
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(
            "alarms", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<AlarmWorker>(12, TimeUnit.HOURS).build())
        requests.update { it + 1 }
        watch(app)
    }

    /** Recalculates the alarms soon, in a worker: safe to call from a broadcast. */
    fun alarms(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork("alarms-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AlarmWorker>().build())
    }

    private fun enqueueUpdates(context: Context) {
        val network = if (Prefs.now.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(2, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    // The screens only change Prefs and Catalog: what matters for the alarms and the constraints is watched here.
    @Synchronized
    private fun watch(context: Context) {
        if (watching) return
        watching = true
        appScope.launch {
            combine(Prefs.flow, Catalog.flow, requests) { p, c, n ->
                listOf(
                    p.notify, p.notifyMinutes, p.notifyMinEl, p.notifyQuietFrom, p.notifyQuietTo, p.mask, p.utc, p.wifiOnly, Prefs.station,
                    p.favourites.mapNotNull { c.all[it]?.elements }, n,
                )
            }.distinctUntilChanged().collectLatest {
                delay(2000)
                enqueueUpdates(context)
                PassAlarms.reschedule(context)
            }
        }
    }
}
