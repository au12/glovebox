package com.au12.glovebox.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.Settings

/**
 * A page of Glovebox on the web, inside the app and already signed in: the first request carries the
 * phone's token to /api/app/web, which sets the normal sign-in cookie. Links to other sites open in the browser.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(page: String, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val client = remember { GloveboxClient(Settings.get(ctx).current) }
    val host = remember { Uri.parse(client.base).host }
    var loading by remember { mutableStateOf(true) }
    var view by remember { mutableStateOf<WebView?>(null) }
    BackHandler { val w = view; if (w != null && w.canGoBack()) w.goBack() else onExit() }
    Box(Modifier.fillMaxSize()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val u = request.url
                        if (u.host == host) return false
                        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return true
                    }
                    override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) { loading = true }
                    override fun onPageFinished(v: WebView, url: String?) { loading = false }
                }
                loadUrl(client.webUrl(page), client.webHeaders())
                view = this
            }
        })
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
    }
}
