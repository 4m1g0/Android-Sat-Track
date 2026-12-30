package org.lizardapps.sat

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.data.Tinygs

/** Lives as long as the process: the work that must not stop when a screen closes. */
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.load(this)
        Catalog.load(this)
        Radios.load(this)
        Tinygs.load(this)
        PassStore.start()
        Background.schedule(this)
        appScope.launch { Radios.update() }
    }
}
