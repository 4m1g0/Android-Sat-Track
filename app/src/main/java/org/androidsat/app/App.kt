package org.androidsat.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.PassStore
import org.androidsat.app.data.Prefs
import org.androidsat.app.data.Radios
import org.androidsat.app.data.Tinygs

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
