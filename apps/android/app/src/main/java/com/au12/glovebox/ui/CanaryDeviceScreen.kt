package com.au12.glovebox.ui

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.text.DateFormat
import java.util.Date

private const val ORIGIN = "https://canary.phone"

/** Where the pages' /api calls go: the car's CANary device over Bluetooth, or the engine on this phone. */
private fun interface CanaryApi {
    fun call(method: String, path: String, query: String?, body: String?): Triple<Int, String, ByteArray>
}

/**
 * CANary's own pages (the ones a WiCAN Pro serves): live readings, checks, codes, the car's own
 * tests. The pages come from the app; their calls to /api go to the car's CANary device over the
 * Bluetooth link when this phone has one paired, otherwise to the engine running on the phone with
 * the OBD dongle. Nothing else loads in this view.
 */
@Composable
fun CanaryDeviceScreen(onExit: () -> Unit) {
    val ctx = LocalContext.current
    val settings by Settings.get(ctx).flow.collectAsState()
    if (settings.canaryMac == null) {
        val running = remember { PhoneCanary.start(ctx) }
        if (!running) {
            Hint("No CANary on this phone yet. Set up the car's CANary in Settings › CANary. A car with only an OBD dongle can run CANary's checks on the phone instead: Settings › OBD dongle.", Modifier.padding(16.dp))
            return
        }
        CanaryPages(onExit, onPhone = true) { m, p, q, b -> PhoneCanary.api(m, p, q, b).let { (s, t) -> Triple(s, "application/json", t.toByteArray()) } }
        return
    }
    // Hold the link open while the pages are showing, even outside the car.
    DisposableEffect(Unit) {
        CanaryLinkService.send(ctx, CanaryLinkService.ACTION_VIEW) { putExtra(CanaryLinkService.EXTRA_ON, true) }
        onDispose { CanaryLinkService.send(ctx, CanaryLinkService.ACTION_VIEW) { putExtra(CanaryLinkService.EXTRA_ON, false) } }
    }
    val state by CanaryLinkService.state.collectAsState()
    when (val st = state) {
        is LinkState.Ready -> CanaryPages(onExit) { m, p, q, b ->
            val r = runBlocking { CanaryLinkService.api(m, p, q, b) }
            if (r == null) Triple(503, "application/json", "{\"ok\":false,\"error\":\"CANary isn't connected\"}".toByteArray())
            else Triple(r.status, r.contentType.ifBlank { "application/json" }, r.body)
        }
        is LinkState.Refused -> CodeEntry(st.reason) { code -> CanaryPairing.retry(ctx, code) }
        is LinkState.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint(st.reason)
            Button(onClick = { CanaryPairing.retry(ctx, null) }) { Text("Try again") }
        }
        else -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Hint(if (st == LinkState.Pairing) "Signing in to ${settings.canaryName ?: "CANary"}…"
                else "Connecting to ${settings.canaryName ?: "CANary"} over Bluetooth. The car's ignition needs to be on, or CANary still awake after a drive.")
        }
    }
}

@Composable
private fun CodeEntry(reason: String, onCode: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Hint("$reason. Enter the 6-digit code from CANary's page under Settings › Phone app. Glovebox fills it in by itself once CANary has checked in over Wi-Fi.")
        OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
        Button(onClick = { onCode(code) }, enabled = code.length == 6) { Text("Pair") }
    }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
private fun CanaryPages(onExit: () -> Unit, onPhone: Boolean = false, api: CanaryApi) {
    val ctx = LocalContext.current
    var view: WebView? = null
    BackHandler { val w = view; if (w != null && w.canGoBack()) w.goBack() else onExit() }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(Bridge(ctx.applicationContext, api), "CanaryBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !r.url.toString().startsWith(ORIGIN)
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                    val url = r.url
                    if (!url.toString().startsWith(ORIGIN)) return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", null, ByteArrayInputStream(ByteArray(0)))
                    val path = url.path.orEmpty().trimStart('/').ifBlank { "index.html" }
                    if (path.startsWith("api/")) {
                        val (status, type, body) = api.call("GET", "/$path", url.query, null)
                        // a part of a big answer says how big the whole is ("…; total=N"), for the page's progress
                        val headers = mutableMapOf("Cache-Control" to "no-store")
                        Regex("total=(\\d+)").find(type)?.let { headers["X-Canary-Total"] = it.groupValues[1] }
                        return WebResourceResponse(type.substringBefore(';'), "utf-8", status, if (status in 200..299) "OK" else "Error",
                            headers, ByteArrayInputStream(body))
                    }
                    if (path.contains("..")) return null
                    val bytes = runCatching { c.assets.open("canary/web/$path").use { it.readBytes() } }.getOrNull()
                        ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, ByteArrayInputStream(ByteArray(0)))
                    val type = when (path.substringAfterLast('.')) {
                        "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"
                        "svg" -> "image/svg+xml"; "png" -> "image/png"; "woff2" -> "font/woff2"; "webmanifest" -> "application/manifest+json"
                        else -> "application/octet-stream"
                    }
                    val data = if (path == "index.html") inject(String(bytes), onPhone).toByteArray() else bytes
                    return WebResourceResponse(type, "utf-8", ByteArrayInputStream(data))
                }
            }
            loadUrl("$ORIGIN/index.html")
            view = this
        }
    })
}

/** Sends the pages' changes (POST and the like); GETs come through shouldInterceptRequest. */
private class Bridge(private val context: Context, private val api: CanaryApi) {
    @JavascriptInterface
    fun api(method: String, url: String, body: String?): String {
        if (!url.startsWith(ORIGIN) && !url.startsWith("/")) return "403\n{\"ok\":false,\"error\":\"not allowed\"}"
        val u = android.net.Uri.parse(url)
        val path = u.path ?: "/"
        val (status, _, bytes) = api.call(method.uppercase(), path, u.query, body)
        val text = String(bytes, Charsets.UTF_8)
        if (path == "/api/codes/clear" && status == 200) noteCleared(text)
        return "$status\n$text"
    }

    /** Saving files, opening links and fetching CANary releases: see [CanaryAppCalls]. */
    @JavascriptInterface
    fun call(kind: String, args: String): String = runCatching { CanaryAppCalls.call(context, kind, JSONObject(args)) }
        .getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "That didn't work") }.toString()

    /** Clearing codes goes into the car's history in Glovebox (through the outbox, so it survives being offline). */
    private fun noteCleared(reply: String) {
        val s = Settings.get(context).current
        if (s.vehicleId <= 0) return
        val codes = runCatching { JSONObject(reply).optJSONArray("cleared") }.getOrNull()
        val list = (0 until (codes?.length() ?: 0)).map { codes!!.optString(it) }.filter { it.isNotBlank() }
        val text = "Cleared from the Glovebox app with CANary on " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date()) +
            (if (list.isEmpty()) ". No stored codes were listed at the time." else ": ${list.joinToString(", ")}.") +
            " Permanent codes stay until the car has re-tested itself."
        Outbox.get(context).add("note", s.vehicleId, JSONObject().put("description", "Trouble codes cleared").put("noteText", text)
            .put("tags", org.json.JSONArray().put("canary")).put("pinned", false))
        SyncWorker.now(context)
        EventLog.log("CANary: trouble codes cleared${if (list.isEmpty()) "" else " (${list.joinToString(" ")})"}")
    }
}

/** Routes the pages' non-GET API calls through the bridge, since WebView can't see request bodies. */
private fun inject(html: String, onPhone: Boolean): String {
    val script = """<script>window.CANARY_APP=true;window.CANARY_APP_FEATURES=${CanaryAppCalls.FEATURES};${if (onPhone) "window.CANARY_APP_ENGINE=true;" else ""}(function(){const f=window.fetch.bind(window);window.fetch=function(input,init){init=init||{};
const m=(init.method||'GET').toUpperCase();const url=typeof input==='string'?input:input.url;
if(m==='GET'||!/^(\/|https:\/\/canary\.phone\/)api\//.test(url))return f(input,init);
const r=CanaryBridge.api(m,url,typeof init.body==='string'?init.body:null);const i=r.indexOf('\n');
return Promise.resolve(new Response(r.slice(i+1),{status:parseInt(r.slice(0,i),10)||500,headers:{'Content-Type':'application/json'}}));};})();</script>"""
    val i = html.indexOf("<head>")
    return if (i >= 0) html.substring(0, i + 6) + script + html.substring(i + 6) else script + html
}
