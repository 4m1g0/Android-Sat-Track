package org.androidsat.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow
import org.androidsat.app.ui.MainScreen
import org.androidsat.app.ui.refreshGps

/** A pass that must be opened: it comes from a notification. */
data class PassRequest(val noradId: Int, val tcaMs: Long)

class MainActivity : ComponentActivity() {
    private val request = MutableStateFlow<PassRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)       // the theme is always dark
        enableEdgeToEdge(bars, bars)
        window.attributes = window.attributes.apply { preferredRefreshRate = 60f }      // the globe draws every frame: 144 a second only spend battery
        if (savedInstanceState == null) {
            read(intent)
            refreshGps(this)
        }
        setContent { MainScreen(request) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        if (intent.action != PassAlarms.ACTION_SHOW_PASS) return
        request.value = PassRequest(intent.getIntExtra(PassAlarms.EXTRA_NORAD_ID, 0), intent.getLongExtra(PassAlarms.EXTRA_TCA_MS, 0))
    }
}
