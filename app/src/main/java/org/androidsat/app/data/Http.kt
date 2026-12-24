package org.androidsat.app.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

internal class HttpStatusException(val code: Int, val line: String) : IOException(if (line.isEmpty()) "HTTP $code" else "HTTP $code: $line")

internal object Http {
    const val MAX_BYTES = 30 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    var userAgent = "Android-sat"

    /** For a conditional request. */
    class Validator(val etag: String?, val lastModified: String?)

    /** [body] is null when the server says that nothing changed. */
    class Response(val body: ByteArray?, val validator: Validator)

    /** Throws IOException with a text for the user. */
    suspend fun get(address: String, user: String = "", password: String = "", validator: Validator? = null): Response =
        withContext(Dispatchers.IO) {
            coroutineScope {
                var connection: HttpURLConnection? = null
                // Blocking sockets do not notice the cancellation: close them
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { connection?.disconnect() }
                }
                try {
                    var url = URL(address)
                    var authorize = user.isNotEmpty() || password.isNotEmpty()
                    var redirects = 0
                    var response: Response? = null
                    while (response == null) {
                        ensureActive()
                        if (url.protocol != "http" && url.protocol != "https") throw MalformedURLException()
                        val c = url.openConnection() as HttpURLConnection
                        connection = c
                        c.instanceFollowRedirects = false
                        c.connectTimeout = 20_000
                        c.readTimeout = 60_000
                        c.setRequestProperty("User-Agent", userAgent)
                        c.setRequestProperty("Accept-Encoding", "gzip")
                        if (authorize) {
                            c.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray()))
                        }
                        validator?.etag?.let { c.setRequestProperty("If-None-Match", it) }
                        validator?.lastModified?.let { c.setRequestProperty("If-Modified-Since", it) }
                        val code = c.responseCode
                        if (code in listOf(301, 302, 303, 307, 308)) {
                            val next = URL(url, c.getHeaderField("Location") ?: throw HttpStatusException(code, "redirect without address"))
                            if (++redirects > MAX_REDIRECTS) throw IOException("Too many redirects")
                            authorize = authorize && keepCredentials(url, next)
                            c.disconnect()
                            url = next
                            continue
                        }
                        val received = Validator(c.getHeaderField("ETag"), c.getHeaderField("Last-Modified"))
                        if (code == HttpURLConnection.HTTP_NOT_MODIFIED && validator != null) response = Response(null, validator)
                        else if (code != HttpURLConnection.HTTP_OK) throw HttpStatusException(code, firstLine(c))
                        else {
                            val stream = c.inputStream.let { if (c.contentEncoding.equals("gzip", true)) GZIPInputStream(it) else it }
                            response = Response(stream.use { readLimited(it) { ensureActive() } }, received)
                        }
                    }
                    response
                } catch (e: IOException) {
                    ensureActive()
                    throw when (e) {
                        is MalformedURLException -> IOException("Invalid address")
                        is UnknownHostException -> IOException("Host not found: ${e.message}")
                        is SocketTimeoutException -> IOException("Timed out")
                        is SSLException -> IOException("TLS error: ${e.message}")
                        else -> e
                    }
                } finally {
                    watcher.cancel()
                }
            }
        }

    fun readLimited(input: InputStream, check: () -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            check()
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > MAX_BYTES) throw IOException("Larger than 30 MB")
            out.write(buffer, 0, n)
        }
    }

    private fun firstLine(c: HttpURLConnection): String {
        val stream = c.errorStream ?: return ""
        return try {
            val raw = if (c.contentEncoding.equals("gzip", true)) GZIPInputStream(stream) else stream
            raw.bufferedReader().use { r ->
                val chars = CharArray(2000)
                val n = r.read(chars)
                String(chars, 0, n.coerceAtLeast(0)).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            }.takeUnless { it.startsWith("<") }.orEmpty().take(200)
        } catch (_: IOException) {
            ""
        }
    }
}
