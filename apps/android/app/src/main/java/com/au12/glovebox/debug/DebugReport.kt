package com.au12.glovebox.debug

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Checkup
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.canary.Verdict
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.service.CarBtState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The one file to send when something is wrong. It starts with a summary that already says where a drive gets
 * stuck; then the records of the phone, CANary and the server in one timeline, and how each of them stands.
 * Works with debug mode off too, with less to tell.
 */
object DebugReport {
    private const val TIMELINE = 12 * 1024 * 1024

    /** Makes the report. [progress] says what it is doing. */
    suspend fun make(context: Context, progress: (String) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        DebugMode.hide(app)
        progress("Looking at each step")
        val asked = FactsNow.ask(app)
        val facts = FactsNow.now(app, asked, names = false)
        val checks = Checkup.run(facts)
        Trace.log("app") { "report: " + checks.joinToString("; ") { "${it.title}: ${it.verdict}" } }

        val parts = LinkedHashMap<String, String>()
        if (facts.link is LinkState.Ready) {
            progress("Asking CANary for its side")
            canary(progress).forEach { (name, text) -> parts["canary/$name"] = text }
        }
        PhoneCanary.trace()
        PhoneCanary.api("GET", "/api/support/bundle", null, null).takeIf { it.first == 200 }?.let { parts["dongle/bundle.json"] = Trace.clean(it.second) }
        progress("Asking the server for its side")
        val (server, serverSaid) = server(app)
        server.forEach { (name, text) -> parts["server/$name"] = text }

        progress("Putting it together")
        Trace.flush()
        parts["phone/state.json"] = state(app).toString(2)
        parts["phone/activity.log"] = EventLog.dump().lineSequence().joinToString("\n") { Trace.clean(it) }
        DebugMode.crashFile(app).takeIf { it.exists() }?.let { parts["phone/crash.txt"] = it.readText() }
        parts["phone/logcat.txt"] = logcat()
        parts += traces(app)
        val timeline = timeline(listOf("phone" to Trace.files("phone"), "canary" to Trace.files("canary")), server["server.log"])
        parts["timeline.log"] = timeline
        parts["checks.json"] = JSONArray(checks.map { JSONObject().put("step", it.title).put("verdict", it.verdict.name).put("text", it.text) }).toString(2)

        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val name = "glovebox-report-${Settings.get(app).phoneName.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')}-$stamp.zip"
        val dir = File(app.cacheDir, "reports").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
        val file = File(dir, name)
        ZipOutputStream(file.outputStream().buffered()).use { z ->
            fun add(path: String, text: String) { z.putNextEntry(ZipEntry(path)); z.write(text.toByteArray()); z.closeEntry() }
            add("summary.md", summary(app, checks, timeline, serverSaid, parts.keys, listOfNotNull(
                parts["phone/crash.txt"]?.let { "The app's last crash: ${it.lineSequence().take(2).joinToString(": ")}. More in `phone/crash.txt`." },
                crashOf(parts["canary/bundle.json"])?.let { "CANary's last crash: $it. Where in the code is in `canary/bundle.json`." })))
            parts.forEach { (path, text) -> add(path, text) }
            add("README.txt", README)
        }
        file
    }

    /** The first part on its own, for pasting into a message. */
    suspend fun summaryText(context: Context): String = withContext(Dispatchers.IO) {
        DebugMode.hide(context)
        Trace.flush()
        val checks = Checkup.run(FactsNow.now(context, FactsNow.ask(context), names = false))
        summary(context, checks, timeline(listOf("phone" to Trace.files("phone")), null), null, emptySet())
    }

    // ───────── the summary ─────────

    /** What CANary says of its last crash, in one line; null when it never crashed. */
    private fun crashOf(bundle: String?): String? = bundle?.let { runCatching { JSONObject(it).optJSONArray("crash")?.optString(0) }.getOrNull() }?.ifBlank { null }

    private fun summary(context: Context, checks: List<com.au12.glovebox.canary.Check>, timeline: String, serverSaid: String?, files: Set<String>, crashes: List<String> = emptyList()): String {
        val b = StringBuilder()
        fun l(s: String = "") { b.append(s).append('\n') }
        val s = Settings.get(context).current
        l("# Glovebox phone report, ${Trace.time(System.currentTimeMillis()).take(16).replace('T', ' ')}Z")
        l()
        l("Glovebox ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}, patch ${Build.VERSION.SECURITY_PATCH}); server ${Garage.get(context).current.serverVersion.ifBlank { "unknown" }}. " +
            "The phone's clock is ${TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000} minutes from UTC.")
        l(if (Trace.on) "Debug mode is on until ${Trace.time(s.debugUntil * 1000).take(16).replace('T', ' ')}Z; ${Trace.bytes() / 1024} KB recorded." else "Debug mode is off, so there is little detail. ${if (Trace.bytes() > 0) "What was recorded before is included." else ""}")
        serverSaid?.let { l("The server's side is missing: $it") }
        crashes.forEach { l(it) }
        l()
        l("## From the car to Glovebox, step by step")
        l()
        l("| Step | | What it says |")
        l("|---|---|---|")
        checks.forEach { l("| ${it.title} | ${when (it.verdict) { Verdict.GOOD -> "good"; Verdict.BUSY -> "busy"; Verdict.WARN -> "**look**"; Verdict.BAD -> "**PROBLEM**"; Verdict.UNKNOWN -> "unknown" }} | ${it.text} |") }
        val ends = ends(context).filter { it.timestamp > System.currentTimeMillis() - 7 * 86_400_000L }
        if (ends.isNotEmpty()) {
            l()
            l("## How the app ended in the last week")
            l()
            l("${ends.groupingBy { ended(it.reason) }.eachCount().entries.sortedByDescending { it.value }.joinToString("; ") { "${it.value}x ${it.key}" }}. The last: ${ended(ends.first().reason)}, ${Trace.time(ends.first().timestamp).take(19)}Z.")
        }
        val carried = Carrier.store(context).all()
        carried.forEach { c ->
            l()
            l("## Carried from ${c.device}")
            l()
            l("Car ${c.vehicleId}${if (c.picked) " (picked by hand)" else ""}, CANary ${c.firmware.ifBlank { "?" }}, last list ${if (c.seenAt > 0) Trace.time(c.seenAt) else "never"}, check-in taken ${if (c.checkinAt > 0) Trace.time(c.checkinAt * 1000) else "never"} and ${if (c.checkinDelivered) "delivered" else "NOT delivered"}; ${c.waiting} still on CANary.")
            if (c.drives.isNotEmpty()) {
                l()
                l("| Drive | Stage | On the phone | At the server | Tries | Error |")
                l("|---|---|---|---|---|---|")
                c.drives.take(25).forEach { d -> l("| ${d.id}${if (d.recording) " (recording)" else ""} | ${d.stage}${if (d.told) ", CANary told" else ""} | ${d.have} of ${d.size} B | ${d.sent} B | ${d.tries} | ${d.error} |") }
            }
        }
        val lines = timeline.lineSequence().filter { it.isNotBlank() }.toList()
        val drops = lines.filter { it.contains(" ble state=0 ") || it.contains("dropping the connection") }
        val reasons = drops.mapNotNull { Regex("\\((.*)\\)$").find(it)?.groupValues?.get(1) ?: it.substringAfter("dropping the connection: ", "").ifBlank { null } }.groupingBy { it }.eachCount()
        if (lines.isNotEmpty()) {
            l()
            l("## In the record")
            l()
            l("${lines.size} lines, from ${lines.first().take(24)} to ${lines.last().take(24)}.")
            l("Connections made: ${lines.count { it.contains(" ble ready after ") }}; ended: ${drops.size}${if (reasons.isEmpty()) "" else " (" + reasons.entries.sortedByDescending { it.value }.joinToString("; ") { "${it.value}x ${it.key}" } + ")"}.")
            val slow = lines.filter { it.contains(" link ") && Regex(" in (\\d+) ms$").find(it)?.groupValues?.get(1)?.toLongOrNull().let { ms -> ms != null && ms > 8000 } }
            if (slow.isNotEmpty()) l("Answers that took over 8 s: ${slow.size}.")
            l("Requests to the server: ${lines.count { it.contains(" http id=") && it.contains("phone ") }}, failed: ${lines.count { l -> l.contains("phone ") && l.contains(" http id=") && Regex("-> (0|[45]\\d\\d)").containsMatchIn(l) }}.")
            val bad = lines.filter { l -> listOf("stopped:", "failed", "refused", "no answer", "starting over", "crash", "damaged", " error ", "dropping").any { l.contains(it) } }.takeLast(25)
            if (bad.isNotEmpty()) {
                l()
                l("The newest lines that look like trouble:")
                l()
                bad.forEach { l("    ${it.take(260)}") }
            }
        }
        if (files.isNotEmpty()) {
            l()
            l("## Files")
            l()
            files.forEach { l("- `$it`") }
        }
        return b.toString()
    }

    // ───────── the parts ─────────

    /** All records in one order by time, each line saying whose it is. The newest that fit. */
    private fun timeline(records: List<Pair<String, List<File>>>, server: String?): String {
        val all = ArrayList<String>()
        for ((who, files) in records) files.forEach { f -> f.useLines { ls -> ls.forEach { if (it.length > 24) all += it.take(24) + " " + who.padEnd(6) + it.drop(24) } } }
        server?.lineSequence()?.forEach { if (it.length > 24) all += it.take(24) + " server" + it.drop(24) }
        all.sortWith(compareBy { it.take(24) })
        var size = 0
        var from = all.size
        while (from > 0 && size < TIMELINE) { from--; size += all[from].length + 1 }
        return all.subList(from, all.size).joinToString("\n")
    }

    private suspend fun canary(progress: (String) -> Unit): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        suspend fun whole(path: String): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val r = CanaryLinkService.api("GET", path, "offset=${b.size()}&length=49152", null) ?: return null
                if (r.status != 200) return "HTTP ${r.status} ${String(r.body, Charsets.UTF_8)}"
                b.write(r.body)
                val total = Regex("total=(\\d+)").find(r.contentType)?.groupValues?.get(1)?.toIntOrNull() ?: b.size()
                if (r.body.isEmpty() || b.size() >= total) return b.toString("UTF-8")
                progress("CANary's side, ${100 * b.size() / total}%")
            }
        }
        withTimeoutOrNull(90_000) {
            for ((name, path) in listOf("outbox.json" to "/api/outbox", "link.json" to "/api/link", "bundle.json" to "/api/support/bundle")) whole(path)?.let { out[name] = withoutCode(it) }
        }
        return out
    }

    /** The pairing code is a key too. */
    private fun withoutCode(json: String) = json.replace(Regex("(\"(?:code|link_code)\"\\s*:\\s*\")\\d{6}"), "$1······")

    private fun server(context: Context): Pair<Map<String, String>, String?> {
        val s = Settings.get(context).current
        if (!s.signedIn) return emptyMap<String, String>() to "the phone is signed out."
        val r = GloveboxClient(s).send("GET", "/api/app/debug/server?since=${System.currentTimeMillis() / 1000 - 2 * 86_400}")
        if (r.status != 200) return emptyMap<String, String>() to when (r.status) { 0 -> "it can't be reached (${r.body})."; 403 -> "only an admin's phone may ask for it."; 404 -> "it is older than 0.12."; else -> "HTTP ${r.status}." }
        val a = r.json().optJSONArray("files") ?: JSONArray()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optString("name") to it.optString("text") } to null
    }

    /** The last times Android ended this app, or it ended itself. */
    private fun ends(context: Context): List<ApplicationExitInfo> =
        runCatching { context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 12) }.getOrDefault(emptyList())

    private fun ended(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "ended itself"
        ApplicationExitInfo.REASON_SIGNALED -> "ended by Android (a signal)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone was short of memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in native code"
        ApplicationExitInfo.REASON_ANR -> "hung"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "couldn't start"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission was changed"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android found it used too much"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the person, or updated"
        ApplicationExitInfo.REASON_USER_STOPPED -> "the phone's user was switched"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "something it used ended"
        14 -> "frozen by Android" // REASON_FREEZER, Android 14
        15, 16 -> "updated" // REASON_PACKAGE_STATE_CHANGE, REASON_PACKAGE_UPDATED, Android 14
        else -> "Android ended it (reason $reason)"
    }

    /** What Android wrote down when the app last hung, and when its native code last crashed. */
    private fun traces(context: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun take(reason: Int, name: String, text: (ByteArray) -> String) {
            val e = ends(context).firstOrNull { it.reason == reason } ?: return
            val bytes = runCatching { e.traceInputStream?.use { it.readBytes() } }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return
            out["phone/$name"] = "${Trace.time(e.timestamp)}\n" + text(bytes).lineSequence().joinToString("\n") { Trace.clean(it) }
        }
        take(ApplicationExitInfo.REASON_ANR, "hung.txt") { String(it, 0, minOf(it.size, 512 * 1024), Charsets.UTF_8) }
        take(ApplicationExitInfo.REASON_CRASH_NATIVE, "native-crash.txt") { Tombstone.text(it) }
        return out
    }

    private fun state(context: Context): JSONObject {
        val s = Settings.get(context).current
        val am = context.getSystemService(ActivityManager::class.java)
        val exits = JSONArray()
        ends(context).forEach { e ->
            exits.put(JSONObject().put("at", Trace.time(e.timestamp)).put("reason", ended(e.reason)).put("status", e.status).put("importance", e.importance).put("process", e.processName).put("what", Trace.clean(e.description ?: "")))
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        return JSONObject()
            .put("app", JSONObject().put("version", BuildConfig.VERSION_NAME).put("debugBuild", BuildConfig.DEBUG).put("pid", Process.myPid()))
            .put("phone", JSONObject().put("maker", Build.MANUFACTURER).put("model", Build.MODEL).put("device", Build.DEVICE).put("android", Build.VERSION.RELEASE).put("api", Build.VERSION.SDK_INT).put("patch", Build.VERSION.SECURITY_PATCH)
                .put("freeMb", context.filesDir.usableSpace / (1024 * 1024)).put("locale", Locale.getDefault().toLanguageTag()).put("timeZone", TimeZone.getDefault().id))
            .put("may", JSONObject().put("bluetooth", FactsNow.permission(context)).put("ignoresBatteryLimits", context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))
                .put("restrictedInBackground", am.isBackgroundRestricted).put("powerSave", context.getSystemService(PowerManager::class.java).isPowerSaveMode))
            .put("bluetooth", JSONObject().put("on", adapter?.isEnabled == true).put("twoMegabit", runCatching { adapter?.isLe2MPhySupported }.getOrNull()).put("carConnected", CarBtState.anyConnected()).put("carDevicesPicked", s.carBtMacs.size))
            .put("online", FactsNow.online(context))
            .put("signedIn", s.signedIn).put("phonesCar", s.vehicleId)
            .put("canaries", JSONArray(s.canaries.map { c -> JSONObject().put("address", "…:" + c.mac.takeLast(5)).put("name", c.name).put("device", c.device).put("link", (CanaryLinkService.states.value[c.mac] ?: LinkState.Off).toString()) }))
            .put("linkEnded", CanaryLinkService.ended(s.canaryMac))
            .put("dongle", if (s.dongleMac == null) JSONObject.NULL else JSONObject().put("name", Trace.clean(s.dongleName ?: "")).put("kind", s.dongleKind).put("state", LiveStatus.current.dongle.name).put("said", Trace.clean(LiveStatus.current.message))
                .put("answersAs", LiveStatus.current.elmVersion).put("volts", LiveStatus.current.voltage).put("msPerRequest", PhoneCanary.now()?.msPerRequest)).put("drivePhase", LiveStatus.current.phase.name).put("phoneCanary", s.phoneCanary)
            .put("delivery", Carrier.delivery.value.toString()).put("courierBytes", Carrier.store(context).bytes())
            .put("recordsWaiting", Outbox.get(context).items.value.size).put("lastSync", Garage.get(context).lastSync.value).put("lastSyncError", Trace.clean(Garage.get(context).lastError.value ?: ""))
            .put("processEnds", exits)
    }

    /** What Android itself said about this app, its Bluetooth calls included. */
    private fun logcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000", "--pid=${Process.myPid()}").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().useLines { ls -> ls.joinToString("\n") { Trace.clean(it) } }
    }.getOrElse { "not available: ${it.message}" }

    // ───────── sending it ─────────

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = android.content.ClipData.newRawUri(file.name, uri) }, "Send the report")
    }

    /** Into the phone's Downloads. */
    fun save(context: Context, file: File): Boolean = runCatching {
        val r = context.contentResolver
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }) ?: return false
        r.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
    }.getOrDefault(false)

    /** To the person's own server, where it shows up under Admin > Help and diagnostics. Null when it arrived. */
    suspend fun toServer(context: Context, file: File): String? = withContext(Dispatchers.IO) {
        val s = Settings.get(context).current
        if (!s.signedIn) return@withContext "This phone is signed out of Glovebox."
        val r = GloveboxClient(s).send("POST", "/api/app/debug/report", "application/zip", file.readBytes())
        when (r.status) {
            200 -> null
            0 -> "The server can't be reached: ${r.body}"
            404, 405 -> "The server is older than 0.12. Update it, or share the report another way."
            413 -> "Something in front of the server won't take a file this big. Share it another way."
            else -> r.json().optString("error").ifBlank { "HTTP ${r.status}" }
        }
    }

    private val README = """
        Glovebox debug report from a phone. Start with summary.md: it goes through a drive's way from the car to
        Glovebox and says where it gets stuck.

        summary.md            the steps, what the phone carries, and the newest lines that look like trouble
        timeline.log          the phone's record, CANary's and the server's in one order. UTC, whose line it is, a
                              category, what happened:
                                phone   ble (the radio: states, signal, how often the two talk), link (every request to
                                        CANary, its size and time), courier (drives copied), deliver and http (the
                                        server), app (starts, Bluetooth, being nearby), mark, crash
                                canary  link, ble, outbox, http, net, car, pwr, sys (memory, stacks, the longest step)
                                server  http (id= is the number in the phone's line), canary, log, warn, error
        checks.json           the steps as data
        phone/                state of the app and the phone, the activity list, Android's own log of this app, and if
                              there was one the last crash (crash.txt, native-crash.txt) and the last time it hung
        canary/               what CANary had to hand over, its connections, and its support bundle
        server/               the server's own report

        Left out: the server's address, keys, passwords, pairing codes, Wi-Fi names, the account's name, email
        addresses, full Bluetooth addresses and the last six characters of a VIN.
    """.trimIndent()
}
