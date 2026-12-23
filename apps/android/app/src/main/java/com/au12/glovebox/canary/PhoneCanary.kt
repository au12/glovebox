package com.au12.glovebox.canary

import android.content.Context
import android.provider.Settings.Secure
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.ble.SerialLink
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.debug.DeviceTrace
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.service.CanaryLinkService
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
 * CANary on the phone, for a car with an OBD dongle instead of a CANary device. The trip service stays in charge
 * of the connection and of when a drive starts and ends; while one is on, the engine has the dongle ([driveFor])
 * and the trip service asks it for the odometer and whether the engine runs ([now]). When the drive ends the engine
 * finishes its recording and uploads it to Glovebox like a WiCAN Pro would.
 *
 * On for a car with a dongle, on a phone signed in to a Glovebox with CANary switched on; Settings > Car device can
 * switch it off, and then the dongle only reads the odometer. The engine only reads: its read-only check runs before
 * any request reaches the dongle.
 */
object PhoneCanary {
    /** One engine for the life of the app process; the dongle connection under it comes and goes. */
    private var handle = 0L
    private val transport = EngineTransport()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var syncJob: Job? = null

    fun enabled(context: Context): Boolean {
        val s = Settings.get(context).current
        return s.phoneCanary && s.dongleMac != null && s.signedIn && s.vehicleId > 0 && CanaryNative.loaded && serverTakesIt(context, s.vehicleId)
    }

    /**
     * CANary is switched on there, and the car has no CANary device that does all of this better. A car has one OBD port,
     * so with a CANary in it the dongle is in another one; a server that goes by the VIN (0.14) finds out which. Unless
     * this phone has that CANary connected right now: then both are here, on a splitter.
     */
    private fun serverTakesIt(context: Context, vehicleId: Int): Boolean {
        val g = Garage.get(context).current
        val device = g.vehicle(vehicleId)?.canaryDevice?.takeIf { !it.onPhone } ?: return g.canaryOnServer
        return g.canaryOnServer && g.canaryByVin && CanaryLinkService.states.value.values.none { it is LinkState.Ready && it.deviceId == device.id }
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
    private fun ensure(context: Context, link: SerialLink?): Boolean {
        if (handle != 0L) {
            if (link != null) attach(link)
            return true
        }
        if (!CanaryNative.loaded) return false
        val d = dir(context).apply { mkdirs() }
        val id = "phone-" + (Secure.getString(context.contentResolver, Secure.ANDROID_ID) ?: "android").takeLast(8)
        handle = CanaryNative.create(d.path, profiles(context).path, id, transport)
        if (handle == 0L) {
            EventLog.log("CANary: the engine did not start on this phone")
            return false
        }
        EventLog.log("CANary: running on the phone")
        CanaryNative.phoneName(handle, Settings.get(context).phoneName)
        configure(context)
        if (link != null) attach(link)
        return true
    }

    private fun attach(link: SerialLink) {
        if (transport.link === link) return
        CanaryNative.dongle(handle, CanaryNative.GONE)
        transport.link = link
        CanaryNative.dongle(handle, CanaryNative.CONNECTED)
        CanaryNative.dongle(handle, CanaryNative.WAKE)
    }

    /** Starts the engine without a dongle, to show its pages and upload what it recorded. */
    fun start(context: Context): Boolean = enabled(context) && ensure(context, null).also { if (it) uploadSoon(context) }

    /** The dongle connection closed; the engine sees no replies until the next one. */
    fun dongleGone() {
        if (handle != 0L) CanaryNative.dongle(handle, CanaryNative.GONE)
        transport.link = null
    }

    /** The trip service asked the car something itself: the dongle is not set up the way the engine left it. */
    fun shared() { if (handle != 0L) CanaryNative.dongle(handle, CanaryNative.SHARED) }

    /** CANary's pages are open for the dongle: the engine reads the car although no drive is on. */
    @Volatile var viewing = false

    /** Whether "Open" means the engine on this phone (true) or the CANary device in the car: whichever the phone is with. */
    fun pagesHere(context: Context): Boolean = enabled(context) && CanaryLinkService.state.value !is LinkState.Ready || Settings.get(context).current.canaryMac == null

    /** Look for the car again now. */
    fun wake() { if (handle != 0L) CanaryNative.dongle(handle, CanaryNative.WAKE) }

    /** What the engine knows about the car; null while it isn't running. */
    fun now(): EngineNow? = if (handle == 0L) null else EngineNow.of(CanaryNative.now(handle))

    /** The VIN of the car the dongle is in; "?" while it may be another car than before, "" when it isn't known. */
    fun vin(): String = if (handle == 0L) "" else String(CanaryNative.vin(handle), Charsets.US_ASCII)

    /** Points the engine at this phone's Glovebox server, token and car. */
    fun configure(context: Context) {
        if (handle == 0L) return
        val s = Settings.get(context).current
        val cfg = JSONObject()
            .put("device_name", s.dongleName?.take(32) ?: "OBD dongle")
            .put("glovebox", JSONObject().put("url", s.baseUrl).put("api_key", s.apiKey).put("vehicle_id", s.vehicleId).put("upload_logs", true)
                .put("odometer_unit", if (s.uploadUnit.name == "MILES") "mi" else "km"))
            .put("send_odometer", false) // the trip service records the odometer itself
            .put("vehicle", JSONObject().put("profile", "auto"))
            .put("log", JSONObject().put("enabled", true).put("retention_days", 30))
            .put("power", JSONObject().put("sleep_enabled", false))
            .put("units_imperial", s.uploadUnit.name == "MILES")
            .put("debug", JSONObject().put("on", Trace.on).put("until", s.debugUntil))
            .put("tz_offset_min", java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
        api("POST", "/api/config", null, cfg.toString())
    }

    /**
     * Lets the engine use the dongle for up to [ms]. Returns early when [stop] says so. Each step blocks for a few
     * hundred milliseconds; only looking for a new car's bus takes longer (up to 20 seconds).
     */
    suspend fun driveFor(context: Context, link: SerialLink, ms: Long, stop: () -> Boolean) {
        withContext(Dispatchers.IO) {
            if (!ensure(context, link)) return@withContext
            val until = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < until && !stop() && isActive && link.connected.value) {
                CanaryNative.vehicleStep(handle)
            }
        }
    }

    /** Whether the car behind the dongle is awake; its odometer too, where it gives one within a few seconds. */
    suspend fun lookForCar(context: Context, link: SerialLink, stop: () -> Boolean): EngineNow? {
        withContext(Dispatchers.IO) { if (ensure(context, link)) CanaryNative.dongle(handle, CanaryNative.WAKE) }
        val began = System.currentTimeMillis()
        var awakeAt = 0L
        driveFor(context, link, 40_000) {
            val n = now()
            if (n?.awake == true && awakeAt == 0L) awakeAt = System.currentTimeMillis()
            stop() || (n?.off == true && System.currentTimeMillis() - began > 2_000) ||
                (awakeAt > 0 && (n?.let { it.odometerAt * 1000 >= began } == true || System.currentTimeMillis() - awakeAt > 12_000))
        }
        return now()
    }

    /** Debug mode: the engine's record of its talk with the dongle, into the phone's own. */
    suspend fun trace() {
        if (handle != 0L && Trace.on) DeviceTrace.read("phone", handle.toString()) { api("GET", "/api/trace", it, null).second }
    }

    /** Drives recorded here that aren't in Glovebox yet, and why the last one didn't get there. */
    fun waiting(): Pair<Int, String> {
        if (handle == 0L) return 0 to ""
        val o = runCatching { JSONObject(api("GET", "/api/status", null, null).second).optJSONObject("sync") }.getOrNull() ?: return 0 to ""
        return o.optInt("pending_trips") to o.optString("last_error")
    }

    /** The last odometer reading of a drive, before the dongle is let go. */
    suspend fun lastOdometer(context: Context, link: SerialLink) {
        if (handle == 0L) return
        val since = System.currentTimeMillis() / 1000
        CanaryNative.dongle(handle, CanaryNative.ODOMETER)
        driveFor(context, link, 4_000) { now()?.let { it.odometerAt >= since || !it.readsOdometer } ?: true }
    }

    /** Critical findings alert once, with sound. */
    fun alerts(context: Context) {
        val (status, findings) = api("GET", "/api/findings", null, null)
        if (status == 200) CriticalAlerts.post(context, CriticalAlerts.fromFindings(findings))
    }

    /** The drive is over: the engine closes its recording, then uploads while the phone has a connection. */
    fun driveEnded(context: Context, reason: String) {
        if (handle == 0L) return
        CanaryNative.endDrive(handle, reason)
        uploadSoon(context)
    }

    /** Runs the engine's upload side for a few minutes, never during a drive. */
    fun uploadSoon(context: Context) {
        if (handle == 0L) return
        api("POST", "/api/sync", null, null) // now, not when it would next try
        if (syncJob?.isActive == true) return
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
