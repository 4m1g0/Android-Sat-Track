package org.lizardapps.sat.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.lizardapps.sat.appScope
import org.lizardapps.sat.core.TinygsParser
import java.io.File
import java.io.IOException

/** Pages of the satellites that TinyGS receives. */
object Tinygs {
    private const val WEEK_MS = 7 * 86_400_000L
    private val state = MutableStateFlow<Map<Int, String>>(emptyMap())
    /** Address by NORAD number. */
    val flow: StateFlow<Map<Int, String>> = state
    private lateinit var file: File
    private val lock = Mutex()

    fun load(context: Context) {
        file = File(context.filesDir, "tinygs.txt")
        appScope.launch(Dispatchers.IO) {
            // The list that comes with the app serves until the first download.
            val own = context.assets.open("tinygs.txt").use { TinygsParser.names(it.readBytes().decodeToString()) }
            lock.withLock { state.value = Files.read(file) { TinygsParser.pages(it) }.orEmpty().ifEmpty { own } }
            update()
        }
    }

    /** At most once a week. Without network the stored list stays; the next time tries again. */
    suspend fun update() = lock.withLock {
        if (System.currentTimeMillis() - file.lastModified() in 0 until WEEK_MS) return@withLock
        try {
            val bytes = Http.get(TinygsParser.LIST).body ?: return@withLock
            val pages = TinygsParser.pages(bytes.decodeToString())
            if (pages.isEmpty()) return@withLock
            state.value = pages
            Files.write(file) { bytes }
        } catch (_: IOException) {
        }
    }
}
