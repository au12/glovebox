package com.au12.glovebox.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * What CANary's pages ask of the app beyond the device's /api: saving a file to Downloads, opening a
 * link in the phone's browser, and fetching a CANary release from GitHub so the phone can carry an
 * update to a device without internet. The pages learn these from window.CANARY_APP_FEATURES.
 */
object CanaryAppCalls {
    /** 'link': the app itself says when the connection to CANary is gone. */
    const val FEATURES = "['save','open','fetch','link']"
    private const val MAX_FETCH = 8 * 1024 * 1024

    private class Job {
        @Volatile var got = 0L
        @Volatile var size = 0L
        @Volatile var done = false
        @Volatile var error: String? = null
        @Volatile var data = ByteArray(0)
    }
    private val jobs = ConcurrentHashMap<String, Job>()

    fun call(ctx: Context, kind: String, a: JSONObject): JSONObject = when (kind) {
        "save" -> save(ctx, a)
        "open" -> open(ctx, a.optString("url"))
        "fetchStart" -> fetchStart(a.optString("url"))
        "fetchStatus" -> jobs[a.optString("id")]?.let { j ->
            JSONObject().put("got", j.got).put("size", j.size).put("done", j.done).apply { j.error?.let { put("error", it) } }
        } ?: fail("The download is gone. Try again.")
        "fetchChunk" -> jobs[a.optString("id")]?.let { j ->
            val from = a.optInt("offset").coerceIn(0, j.data.size)
            val to = (from + a.optInt("length")).coerceIn(from, j.data.size)
            JSONObject().put("data", Base64.encodeToString(j.data, from, to - from, Base64.NO_WRAP))
        } ?: fail("The download is gone. Try again.")
        "fetchDone" -> { jobs.remove(a.optString("id")); JSONObject().put("ok", true) }
        else -> fail("This app can't do that.")
    }

    private fun fail(why: String) = JSONObject().put("ok", false).put("error", why)

    /** Into the phone's Downloads, where a browser can attach it to a GitHub issue. */
    private fun save(ctx: Context, a: JSONObject): JSONObject {
        val name = a.optString("name").replace(Regex("[^\\p{L}\\p{N}._-]"), "-").trim('-').ifBlank { "canary.txt" }.take(100)
        val bytes = Base64.decode(a.optString("data"), Base64.DEFAULT)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, a.optString("mime").ifBlank { "application/octet-stream" })
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return fail("The phone would not make the file.")
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return fail("The phone would not write the file.")
        return JSONObject().put("ok", true).put("where", "Downloads")
    }

    private fun open(ctx: Context, url: String): JSONObject {
        val u = Uri.parse(url)
        if (u.scheme != "https") return fail("Only web links open from here.")
        ctx.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return JSONObject().put("ok", true)
    }

    /** Only CANary-style releases: a repo's latest-release record, and files attached to a release. */
    internal fun allowed(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        if (u.protocol != "https" || u.query != null) return false
        return (u.host == "api.github.com" && Regex("^/repos/[\\w.-]+/[\\w.-]+/releases/latest$").matches(u.path)) ||
            (u.host == "github.com" && Regex("^/[\\w.-]+/[\\w.-]+/releases/download/[\\w.+-]+/[\\w.+-]+$").matches(u.path))
    }

    private fun fetchStart(url: String): JSONObject {
        if (!allowed(url)) return fail("The app only downloads CANary releases from GitHub.")
        val id = UUID.randomUUID().toString()
        val job = Job()
        jobs[id] = job
        thread(name = "canary-fetch") {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = true // GitHub sends attachments from its own download host
                c.setRequestProperty("User-Agent", "Glovebox")
                if (url.startsWith("https://api.github.com/")) c.setRequestProperty("Accept", "application/vnd.github+json")
                if (c.responseCode !in 200..299) throw Exception("GitHub answered ${c.responseCode}.")
                job.size = c.contentLengthLong.coerceAtLeast(0)
                if (job.size > MAX_FETCH) throw Exception("That file is too big to be CANary's firmware.")
                val out = ByteArrayOutputStream()
                c.inputStream.use { input ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        job.got += n
                        if (job.got > MAX_FETCH) throw Exception("That file is too big to be CANary's firmware.")
                    }
                }
                job.data = out.toByteArray()
                job.size = job.data.size.toLong()
                job.done = true
            } catch (e: Exception) {
                job.error = e.message ?: "The download failed. Check the phone's internet."
            }
        }
        return JSONObject().put("id", id)
    }
}
