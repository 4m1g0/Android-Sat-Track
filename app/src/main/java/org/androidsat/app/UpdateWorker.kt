package org.androidsat.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Radios
import org.androidsat.app.data.Tinygs

/** Downloads what is due and calculates the alarms with the new elements. Failures are stored in each source: the next period tries again. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Catalog.updateDue()
        Radios.update()
        Tinygs.update()
        PassAlarms.reschedule(applicationContext)
        return Result.success()
    }
}

class AlarmWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        PassAlarms.reschedule(applicationContext)
        return Result.success()
    }
}
