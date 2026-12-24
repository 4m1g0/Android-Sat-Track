package org.androidsat.app.data

import android.util.Log
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors

/** Storage in files. Writes and deletes are atomic and run one after another, in the order they were asked. */
internal object Files {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val writer = Executors.newSingleThreadExecutor()

    /** [content] is evaluated when the write runs, so it can give the newest value. */
    fun write(file: File, content: () -> ByteArray) {
        writer.execute {
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                FileOutputStream(tmp).use {
                    it.write(content())
                    it.fd.sync()
                }
                if (!tmp.renameTo(file)) throw IOException("rename failed")
            } catch (e: IOException) {
                Log.e("Files", "Cannot write ${file.name}", e)
            }
        }
    }

    fun delete(file: File) {
        writer.execute { file.delete() }
    }

    /** Null when the file is not there or is corrupt; a corrupt one is kept aside as .bad. */
    fun <T> read(file: File, decode: (String) -> T): T? {
        if (!file.exists()) return null
        return try {
            decode(file.readText())
        } catch (e: Exception) {
            Log.e("Files", "Corrupt ${file.name}", e)
            setAside(file)
            null
        }
    }

    fun setAside(file: File) {
        file.renameTo(File(file.path + ".bad"))
    }
}
