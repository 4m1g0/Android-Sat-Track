package org.lizardapps.sat.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.Selection
import org.lizardapps.sat.core.ElementsParser
import org.lizardapps.sat.core.Satellite

private const val TAG = "Globe"
private const val ORIGIN = "https://appassets.androidplatform.net"
private const val PAGE = "$ORIGIN/assets/globe/index.html"
private val mimeTypes = mapOf(
    "js" to "text/javascript", "json" to "application/json", "wasm" to "application/wasm", "css" to "text/css", "glb" to "model/gltf-binary",
)

/** What `globe.setOptions` of the page receives. */
data class GlobeOptions(
    val imagery: String,
    val lighting: Boolean,
    val labels: String,
    val orbits: String,
    val footprints: String,
    val tracks: Int,
    val mode: String,
    val passArc: LongRange?,
)

enum class GlobeProblem { NO_WEBVIEW, OLD_WEBVIEW, PAGE, CRASHED }

data class GlobeError(val problem: GlobeProblem, val detail: String = "", val webViewVersion: String = "")

/** The page of the globe, as seen from the screen. */
@Stable
class GlobeController {
    /** 0 while there is no page; a new number each time one is ready, so that everything is sent to it again. */
    var page by mutableIntStateOf(0)
        private set
    var camera by mutableStateOf("free")
        private set
    var error by mutableStateOf<GlobeError?>(null)

    internal var view: WebView? = null
    internal var generation by mutableIntStateOf(0)
    @Volatile internal var satellites = ByteArray(0)
    internal var satellitesVersion = 0
    private var loads = 0
    private var lastDeathMs = 0L
    private var deaths = 0

    fun camera(kind: String) {
        camera = if (kind == "home") "free" else kind
        js("window.__camera=null;globe.camera('$kind')")
    }

    /** The satellite may not be in the page yet: then it is done when it arrives. */
    fun flyTo(noradId: Int) {
        camera = "free"      // the page leaves the other cameras to fly there
        // With its time: the page may still have the one of before.
        js("globe.setClock(${Clock.now()},${Clock.flow.value.let { if (it.live) 1.0 else it.rate }});window.__fly=$noradId;globe.select($noradId);globe.flyTo($noradId);setTimeout(()=>window.__fly=null,3000)")
    }

    internal fun js(script: String) {
        if (page != 0) view?.evaluateJavascript(script, null)
    }

    internal fun message(text: String) {
        val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        fun field(name: String) = message[name]?.jsonPrimitive
        when (field("type")?.contentOrNull) {
            "ready" -> page = ++loads
            "pick" -> Selection.set(field("id")?.intOrNull)
            "place" -> PlaceOnMap.tapped(field("lat")?.doubleOrNull ?: return, field("lon")?.doubleOrNull ?: return)
            "camera" -> camera = field("kind")?.contentOrNull ?: "free"
            "error" -> fail(GlobeProblem.PAGE, field("message")?.contentOrNull.orEmpty())
        }
    }

    internal fun fail(problem: GlobeProblem, detail: String = "", context: Context? = view?.context) {
        Log.e(TAG, "$problem $detail")
        val version = context?.let { WebViewCompat.getCurrentWebViewPackage(it)?.versionName }.orEmpty()
        error = GlobeError(problem, detail, version)
    }

    /** A new WebView replaces the dead one, unless it dies again and again. */
    internal fun rendererGone() {
        val now = SystemClock.elapsedRealtime()
        deaths = if (now - lastDeathMs < 60_000) deaths + 1 else 1
        lastDeathMs = now
        page = 0
        if (deaths >= 3) fail(GlobeProblem.CRASHED)
        view = null
        generation++
    }

    fun retry() {
        deaths = 0
        error = null
        generation++
    }
}

/** The WebView with the globe. It must stay composed for the life of the activity: loading takes seconds. */
@Composable
fun GlobeWeb(controller: GlobeController, visible: Boolean, options: GlobeOptions, selected: Int?, modifier: Modifier = Modifier) {
    if (controller.error?.problem.let { it != GlobeProblem.CRASHED && it != GlobeProblem.NO_WEBVIEW && it != GlobeProblem.OLD_WEBVIEW }) {
        key(controller.generation) {
            AndroidView(
                factory = { createView(it, controller) },
                modifier = modifier,
                onRelease = {
                    if (controller.view === it) controller.view = null
                    (it as? WebView)?.destroy()
                },
            )
        }
    }

    val started = remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) {
        started.value = true
        onStopOrDispose { started.value = false }
    }
    val active = visible && started.value
    val page = controller.page

    LaunchedEffect(page, active) {
        if (active) controller.view?.onResume()
        controller.js("globe.setVisible($active)")
        if (!active) controller.view?.onPause()
    }

    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val clock by Clock.flow.collectAsStateWithLifecycle()

    // A satellite chosen in another screen may not be of the view: it is shown as well.
    val extra = remember(catalog.shown, catalog.all, selected) {
        selected?.takeIf { id -> catalog.shown.none { it.id == id } }?.let { catalog.all[it] }
    }
    LaunchedEffect(page, catalog.shown, extra) {
        if (page == 0) return@LaunchedEffect
        val shown = catalog.shown
        controller.satellites = withContext(Dispatchers.Default) { satellitesJson(shown + listOfNotNull(extra)) }
        val version = ++controller.satellitesVersion
        controller.js(
            "window.__version=$version;fetch('$ORIGIN/data/satellites.json?v=$version').then(r=>r.json()).then(s=>{" +
                "if(window.__version!==$version)return;globe.setSatellites(s);globe.select(window.__selected??null);" +
                "if(window.__camera){globe.camera(window.__camera);window.__camera=null}" +
                "if(window.__fly){globe.flyTo(window.__fly);window.__fly=null}})",
        )
    }
    // Also on return to the screen: the clock of a paused page may have drifted.
    LaunchedEffect(page, clock, active) {
        controller.js("globe.setClock(${Clock.now(clock)},${if (clock.live) 1.0 else clock.rate})")
    }
    LaunchedEffect(page, prefs.stations, prefs.station) {
        val current = prefs.stations.indices.let { if (prefs.station in it) prefs.station else 0 }
        val json = buildJsonArray {
            prefs.stations.forEachIndexed { i, s ->
                addJsonObject { put("name", s.name); put("lat", s.lat); put("lon", s.lon); put("altM", s.altM); put("active", i == current) }
            }
        }
        controller.js("globe.setStations(${jsLiteral(json.toString())})")
    }
    LaunchedEffect(page, options) {
        val json = buildJsonObject {
            put("imagery", options.imagery)
            put("lighting", options.lighting)
            put("labels", options.labels)
            put("orbits", options.orbits)
            put("footprints", options.footprints)
            put("tracks", options.tracks)
            put("mode", options.mode)
            val arc = options.passArc
            if (arc == null) put("passArc", null as String?) else putJsonObject("passArc") { put("fromMs", arc.first); put("toMs", arc.last) }
        }
        controller.js("globe.setOptions($json)")
    }
    val asking by PlaceOnMap.asking.collectAsStateWithLifecycle()
    LaunchedEffect(page, asking != null) {
        val place = asking?.place
        controller.js("globe.setPlacing(${if (asking == null) "null" else if (place == null) "{}" else "{lat:${place.first},lon:${place.second}}"})")
    }
    LaunchedEffect(page, selected) { controller.js("window.__selected=$selected;globe.select($selected)") }
    LaunchedEffect(page) {
        if (controller.camera != "free") controller.js("window.__camera=${jsLiteral(JsonPrimitive(controller.camera).toString())}")
    }
}

private fun satellitesJson(satellites: List<Satellite>): ByteArray = buildString {
    append('[')
    satellites.forEachIndexed { i, s ->
        if (i > 0) append(',')
        append("{\"id\":").append(s.id)
        append(",\"name\":").append(JsonPrimitive(s.name))
        append(",\"color\":\"#%06x\"".format(satelliteColor(s.id).toArgb() and 0xffffff))
        append(",\"omm\":").append(ElementsParser.toOmmJson(s.elements)).append('}')
    }
    append(']')
}.toByteArray()

/** JSON is not completely JavaScript, and "</" must not appear in a script. */
private fun jsLiteral(json: String) = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("</", "<\\/")

@SuppressLint("SetJavaScriptEnabled")
private fun createView(context: Context, controller: GlobeController): View {
    val view = try {
        WebView(context)
    } catch (e: Exception) {
        controller.fail(GlobeProblem.NO_WEBVIEW, e.message.orEmpty(), context)
        return View(context)
    }
    controller.view = view
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        controller.fail(GlobeProblem.OLD_WEBVIEW)
        return view
    }
    view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    view.setBackgroundColor(Color.BLACK)
    view.settings.apply {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
    }
    WebViewCompat.addWebMessageListener(view, "host", setOf(ORIGIN)) { _, message, _, isMainFrame, _ ->
        if (isMainFrame) message.data?.let(controller::message)
    }
    view.webViewClient = client(context, controller)
    view.webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                Log.e(TAG, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
            }
            return true
        }
    }
    view.loadUrl(PAGE)
    return view
}

private fun client(context: Context, controller: GlobeController): WebViewClient {
    val assets = WebViewAssetLoader.AssetsPathHandler(context)
    val loader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/") { path -> assets.handle(path)?.also { r -> mimeTypes[path.substringAfterLast('.')]?.let { r.mimeType = it } } }
        .addPathHandler("/data/") { path ->
            if (path != "satellites.json") null
            else WebResourceResponse("application/json", "utf-8", controller.satellites.inputStream())
                .apply { responseHeaders = mapOf("Cache-Control" to "no-store") }
        }
        .build()
    return object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = loader.shouldInterceptRequest(request.url)

        // Nothing replaces the page: the links of the credits go to the browser.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (request.hasGesture() && url.scheme in listOf("http", "https") && !url.toString().startsWith(ORIGIN)) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (e: ActivityNotFoundException) {
                    Log.w(TAG, "No browser for $url", e)
                }
            }
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) controller.fail(GlobeProblem.PAGE, error.description.toString())
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.e(TAG, "Render process gone, crashed: ${detail.didCrash()}")
            controller.rendererGone()
            return true
        }
    }
}
