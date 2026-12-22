package com.au12.glovebox.debug

import android.content.Context
import android.os.Build
import android.os.Process
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL

/**
 * Debug mode: one switch that makes this phone, the CANary it is connected to and (for an admin) the Glovebox server
 * record in detail what they do. Off until someone switches it on, and off again by itself after a week. What it
 * records is in [Trace]; [DebugReport] puts everything into the one file to send.
 */
object DebugMode {
    const val AUTO_OFF_DAYS = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun folder(context: Context) = File(context.filesDir, "debug")
    fun crashFile(context: Context) = File(folder(context), "crash.txt")

    /** At every start of the app: goes on recording if it was, and keeps what a crash looked like, debug mode or not. */
    fun start(context: Context) {
        val app = context.applicationContext
        val settings = Settings.get(app)
        val on = settings.current.debugUntil * 1000 > System.currentTimeMillis()
        if (!on && settings.current.debugUntil > 0) settings.update { remove("debugUntil") }
        hide(app)
        Trace.open(folder(app), on)
        Trace.log("app") { "started: Glovebox ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), process ${Process.myPid()}" }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                Trace.write("crash", "${thread.name}: ${e.stackTraceToString()}")
                Trace.flush()
                folder(app).mkdirs()
                crashFile(app).writeText("${Trace.time(System.currentTimeMillis())} Glovebox ${BuildConfig.VERSION_NAME} on ${thread.name}\n${Trace.clean(e.stackTraceToString()).replace("⏎", "\n")}\n\n" +
                    Trace.recent().takeLast(60).joinToString("\n"))
            }
            before?.uncaughtException(thread, e)
        }
    }

    /** What must never be written down: where the server is, and every key. */
    fun hide(context: Context) {
        val s = Settings.get(context).current
        Trace.secrets = listOfNotNull(runCatching { URL(GloveboxClient.normalise(s.baseUrl)).host }.getOrNull(), s.apiKey, s.password, s.canaryLinkKey)
        Trace.names = listOf(s.accountName, s.username)
    }

    /** Switches it on for a week, or off. The server's follows if this account may; CANary's follows when it is connected. */
    fun set(context: Context, on: Boolean, said: (String?) -> Unit = {}) {
        val app = context.applicationContext
        hide(app)
        if (on) Settings.get(app).update { putLong("debugUntil", System.currentTimeMillis() / 1000 + AUTO_OFF_DAYS * 86_400L) } else Settings.get(app).update { remove("debugUntil") }
        Trace.set(on)
        EventLog.log("Debug mode ${if (on) "on" else "off"}")
        com.au12.glovebox.canary.PhoneCanary.configure(app)
        scope.launch {
            val r = server(app, on)
            withContext(Dispatchers.Main) { said(r) }
        }
    }

    /**
     * Switches the server's record too. Null when that worked, else why not. One that someone else switched on stays
     * on when this phone is done.
     */
    private fun server(context: Context, on: Boolean): String? {
        val settings = Settings.get(context)
        val s = settings.current
        if (!s.signedIn) return if (on) "Signed out: only this phone records." else null
        val client = GloveboxClient(s)
        if (!on && !s.serverDebugByUs) return null
        val already = on && client.send("GET", "/api/app/debug").let { it.status == 200 && it.json().optBoolean("on") }
        val r = if (already) return null else client.send("POST", "/api/app/debug", "application/json", JSONObject().put("on", on).toString().toByteArray())
        if (r.status == 200) settings.update { putBoolean("serverDebugByUs", on) }
        return if (!on) null else when (r.status) {
            200 -> null
            0 -> "The server can't be reached, so only this phone and CANary record."
            403 -> "Only an admin can make the server record too. This phone and CANary do."
            404, 405 -> "The server is older than 0.12 and keeps no such record. This phone and CANary do."
            else -> "The server didn't switch its record (${r.status}). This phone and CANary do."
        }
    }

    /** Marks this moment in the record, so what happened then is easy to find. */
    fun mark(note: String) {
        Trace.write("mark", note.ifBlank { "moment marked" })
        val body = JSONObject().put("note", note.take(60)).toString()
        scope.launch { com.au12.glovebox.service.CanaryLinkService.api("POST", "/api/mark", null, body) ?: com.au12.glovebox.canary.PhoneCanary.api("POST", "/api/mark", null, body) }
    }
}
