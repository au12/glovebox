package com.au12.glovebox.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.au12.glovebox.canary.PhoneCanary
import java.io.ByteArrayInputStream

private const val ORIGIN = "https://canary.phone"

/**
 * CANary's own pages (the ones a WiCAN Pro serves), for the engine running on this phone: live
 * readings, checks, codes, the car's own tests. The pages come from the app; their calls to /api go
 * straight to the engine through a bridge instead of the network. Nothing else loads in this view.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun CanaryDeviceScreen(onExit: () -> Unit) {
    val ctx = LocalContext.current
    val running = remember { PhoneCanary.start(ctx) }
    if (!running) {
        Hint("CANary isn't running on this phone. Switch on \"Run CANary's checks on the phone\" in Settings.", Modifier.padding(16.dp))
        return
    }
    var view: WebView? = null
    BackHandler { val w = view; if (w != null && w.canGoBack()) w.goBack() else onExit() }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(Bridge(), "CanaryBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !r.url.toString().startsWith(ORIGIN)
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                    val url = r.url
                    if (!url.toString().startsWith(ORIGIN)) return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", null, ByteArrayInputStream(ByteArray(0)))
                    val path = url.path.orEmpty().trimStart('/').ifBlank { "index.html" }
                    if (path.startsWith("api/")) {
                        val (status, body) = PhoneCanary.api("GET", "/" + path, url.query, null)
                        return WebResourceResponse("application/json", "utf-8", status, if (status in 200..299) "OK" else "Error",
                            mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(body.toByteArray()))
                    }
                    if (path.contains("..")) return null
                    val bytes = runCatching { c.assets.open("canary/web/$path").use { it.readBytes() } }.getOrNull()
                        ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, ByteArrayInputStream(ByteArray(0)))
                    val type = when (path.substringAfterLast('.')) {
                        "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"
                        "svg" -> "image/svg+xml"; "png" -> "image/png"; "woff2" -> "font/woff2"; "webmanifest" -> "application/manifest+json"
                        else -> "application/octet-stream"
                    }
                    val data = if (path == "index.html") inject(String(bytes)).toByteArray() else bytes
                    return WebResourceResponse(type, "utf-8", ByteArrayInputStream(data))
                }
            }
            loadUrl("$ORIGIN/index.html")
            view = this
        }
    })
}

/** Sends the pages' changes (POST and the like) to the engine; GETs come through shouldInterceptRequest. */
private class Bridge {
    @JavascriptInterface
    fun api(method: String, url: String, body: String?): String {
        val u = android.net.Uri.parse(url)
        if (!url.startsWith(ORIGIN) && !url.startsWith("/")) return "403\n{\"ok\":false,\"error\":\"not allowed\"}"
        val (status, text) = PhoneCanary.api(method.uppercase(), u.path ?: "/", u.query, body)
        return "$status\n$text"
    }
}

/** Routes the pages' non-GET API calls through the bridge, since WebView can't see request bodies. */
private fun inject(html: String): String {
    val script = """<script>(function(){const f=window.fetch.bind(window);window.fetch=function(input,init){init=init||{};
const m=(init.method||'GET').toUpperCase();const url=typeof input==='string'?input:input.url;
if(m==='GET'||!/^(\/|https:\/\/canary\.phone\/)api\//.test(url))return f(input,init);
const r=CanaryBridge.api(m,url,typeof init.body==='string'?init.body:null);const i=r.indexOf('\n');
return Promise.resolve(new Response(r.slice(i+1),{status:parseInt(r.slice(0,i),10)||500,headers:{'Content-Type':'application/json'}}));};})();</script>"""
    val i = html.indexOf("<head>")
    return if (i >= 0) html.substring(0, i + 6) + script + html.substring(i + 6) else script + html
}
