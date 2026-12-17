package com.au12.glovebox.canary

import android.content.Context
import android.provider.Settings.Secure
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.obd.Elm327
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * CANary's checks run on the phone, with the OBD dongle in the car (an ELM327, the one the odometer
 * uses). The trip service stays in charge of when a drive starts and ends; while one is on, it
 * hands the dongle to the engine between its own odometer reads ([driveFor]). When the drive ends
 * the engine finishes its recording, and afterwards uploads it to Glovebox like a WiCAN Pro would.
 *
 * Off unless switched on in Settings, and only on a phone signed in to Glovebox with a car chosen.
 * The engine only reads: its read-only check runs before any request reaches the dongle.
 */
object PhoneCanary {
    /** One engine for the life of the app process; the dongle connection under it comes and goes. */
    private var handle = 0L
    private val transport = ElmTransport()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var syncJob: Job? = null

    fun enabled(context: Context): Boolean {
        val s = Settings.get(context).current
        return s.phoneCanary && s.signedIn && s.vehicleId > 0 && CanaryNative.loaded
    }

    private fun dir(context: Context) = File(context.filesDir, "canary")

    /** Copies the vehicle profiles out of the app once per app version, with an index the engine lists. */
    private fun profiles(context: Context): File {
        val target = File(dir(context), "profiles")
        val stamp = File(target, ".version")
        val version = "${BuildConfig.VERSION_NAME}-${BuildConfig.VERSION_CODE}"
        if (stamp.exists() && stamp.readText() == version) return target
        target.mkdirs()
        target.listFiles()?.forEach { it.delete() }
        val index = JSONArray()
        context.assets.list("canary/profiles").orEmpty().filter { it.endsWith(".json") }.sorted().forEach { name ->
            val text = context.assets.open("canary/profiles/$name").bufferedReader().use { it.readText() }
            File(target, name).writeText(text)
            runCatching {
                val o = JSONObject(text)
                index.put(JSONObject().put("id", name.removeSuffix(".json")).put("name", o.optString("name"))
                    .put("description", o.optString("description")))
            }
        }
        File(target, "index.json").writeText(index.toString())
        stamp.writeText(version)
        return target
    }

    @Synchronized
    private fun ensure(context: Context, elm: Elm327?): Boolean {
        if (elm != null) transport.elm = elm
        if (handle != 0L) return true
        if (!CanaryNative.loaded) return false
        val d = dir(context).apply { mkdirs() }
        val id = "phone-" + (Secure.getString(context.contentResolver, Secure.ANDROID_ID) ?: "android").takeLast(8)
        handle = CanaryNative.create(d.path, profiles(context).path, id, transport)
        if (handle == 0L) {
            EventLog.log("CANary: the engine did not start on this phone")
            return false
        }
        EventLog.log("CANary: running on the phone")
        configure(context)
        return true
    }

    /** Starts the engine without a dongle, to show its pages and upload what it recorded. */
    fun start(context: Context): Boolean = enabled(context) && ensure(context, null).also { if (it) uploadSoon(context) }

    /** The dongle connection closed; the engine sees no replies until the next one. */
    fun dongleGone() { transport.elm = null }

    /** Points the engine at this phone's Glovebox server, token and car. */
    fun configure(context: Context) {
        if (handle == 0L) return
        val s = Settings.get(context).current
        val cfg = JSONObject()
            .put("device_name", "Glovebox app")
            .put("gb_url", s.baseUrl)
            .put("gb_api_key", s.apiKey)
            .put("gb_vehicle_id", s.vehicleId)
            .put("gb_upload_logs", true)
            .put("send_odometer", false) // the trip service records the odometer itself
            .put("profile", "auto")
            .put("log_enabled", true)
            .put("retention_days", 30)
            .put("sleep_enabled", false)
            .put("units_imperial", s.uploadUnit.name == "MILES")
            .put("tz_offset_min", java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
        api("POST", "/api/config", null, cfg.toString())
    }

    /**
     * Lets the engine use the dongle for up to [ms]. Returns early when [stop] says so (the trip
     * service has something to do). Each step blocks for at most a few hundred milliseconds.
     */
    suspend fun driveFor(context: Context, elm: Elm327, ms: Long, stop: () -> Boolean) {
        if (!enabled(context)) return
        withContext(Dispatchers.IO) {
            if (!ensure(context, elm)) return@withContext
            val until = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < until && !stop() && isActive) {
                CanaryNative.vehicleStep(handle)
            }
            elm.forgetSetup()
            // Critical findings alert once, with sound.
            val (status, findings) = api("GET", "/api/findings", null, null)
            if (status == 200) CriticalAlerts.post(context, CriticalAlerts.fromFindings(findings))
        }
    }

    /** The drive is over: the engine closes its recording, then uploads while the phone has a connection. */
    fun driveEnded(context: Context, reason: String) {
        if (handle == 0L) return
        CanaryNative.endDrive(handle, reason)
        uploadSoon(context)
    }

    /** Runs the engine's upload side for a few minutes, never during a drive. */
    fun uploadSoon(context: Context) {
        if (handle == 0L || syncJob?.isActive == true) return
        syncJob = scope.launch {
            val until = System.currentTimeMillis() + 30 * 60_000L
            while (isActive && System.currentTimeMillis() < until) {
                // Like the odometer upload: never mid-drive, and only on Wi-Fi when the phone is set that way.
                val wifiOnly = Settings.get(context).current.wifiOnly
                if (LiveStatus.current.phase != TripPhase.ACTIVE && handle != 0L && (!wifiOnly || unmetered(context))) {
                    CanaryNative.syncStep(handle)
                }
                delay(2_000)
            }
        }
    }

    private fun unmetered(context: Context): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** The engine's own API (status, live readings, codes): the same one the WiCAN Pro's pages use. */
    fun api(method: String, path: String, query: String?, body: String?): Pair<Int, String> {
        if (handle == 0L) return 503 to "{\"error\":\"CANary isn't running on this phone right now\"}"
        val bytes = CanaryNative.api(handle, method, path, query, body)
        val text = String(bytes, Charsets.UTF_8)
        val nl = text.indexOf('\n')
        return (text.substring(0, nl.coerceAtLeast(0)).toIntOrNull() ?: 500) to text.substring(nl + 1)
    }
}
