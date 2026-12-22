package com.au12.glovebox.canary

import android.content.Context
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.TimeZone

/**
 * CANary sending to Glovebox by itself: over its own Wi-Fi, and, before 0.8, through the phone. The phone gives it
 * what it needs for that (this phone's server address, the car, and a key Glovebox makes for it), so nothing is typed
 * into CANary's own page. From 0.8 the phone collects and delivers the drives without any of it ([Courier],
 * [Carrier]), so this is only done once a Wi-Fi network is added.
 *
 * The same as the iPhone app's `CanarySetup.swift`.
 */
object CanarySetup {

    /** Where CANary sends its drives, as its settings say. */
    data class Uploads(val url: String, val vehicleId: Int, val keySet: Boolean)

    /** What CANary says about sending to Glovebox (its /api/status), over the link. */
    data class DeviceSync(
        val configured: Boolean,
        val busy: Boolean,
        /** Unix seconds of its last complete upload, by its own clock; 0 if none since it started. */
        val lastOk: Long,
        val lastError: String,
        val pending: Int,
        val vin: String,
        val throughPhone: Boolean,
    )

    /** What Glovebox says about the car's CANary (/api/app/canary/status, Glovebox 0.8+). */
    data class ServerView(
        val enabled: Boolean,
        val canEnable: Boolean,
        val auth: Boolean,
        val serverTime: Long,
        val hasDevice: Boolean,
        /** Unix seconds, server clock, of the device's last check-in; 0 for never. */
        val seenAt: Long,
        val drives: Int,
        val pending: Int,
        val firmware: String,
        val keyInUse: Boolean,
        val keyless: Boolean,
        /** The last odometer CANary wrote to the car (the car's unit) and when (unix seconds); 0 for none yet. */
        val odometer: Int = 0,
        val odometerAt: Long = 0,
        val recordsOdometer: Boolean = true,
    )

    /** How giving CANary this server's details went. */
    sealed interface Result {
        /** CANary took the settings; [since] is the server's clock at that moment, for [verify]. */
        data class Sent(val since: Long) : Result
        /** CANary is switched off on the server; [canEnable] when this account may switch it on. */
        data class Off(val canEnable: Boolean, val message: String) : Result
        data class Failed(val message: String) : Result
    }

    /** How waiting for Glovebox to hear from CANary went. */
    sealed interface Verified {
        data object Heard : Verified
        /** Not within the wait; [why] is CANary's own reason when it gave one, in plain words. */
        data class NotYet(val why: String?) : Verified
    }

    /** CANary's upload settings over the link, or null when it isn't connected or didn't say. */
    suspend fun uploads(): Uploads? {
        val r = CanaryLinkService.api("GET", "/api/config", null, null) ?: return null
        if (r.status != 200) return null
        val g = runCatching { JSONObject(String(r.body, Charsets.UTF_8)).optJSONObject("config")?.optJSONObject("glovebox") }.getOrNull() ?: return null
        return Uploads(g.optString("url"), g.optInt("vehicle_id"), g.optBoolean("api_key_set"))
    }

    /** CANary's own account of its uploads, or null when it isn't connected. */
    suspend fun deviceSync(): DeviceSync? {
        val r = CanaryLinkService.api("GET", "/api/status", null, null) ?: return null
        if (r.status != 200) return null
        val o = runCatching { JSONObject(String(r.body, Charsets.UTF_8)) }.getOrNull() ?: return null
        val sync = o.optJSONObject("sync") ?: JSONObject()
        val net = o.optJSONObject("net") ?: JSONObject()
        return DeviceSync(
            configured = sync.optBoolean("configured"),
            busy = sync.optBoolean("busy"),
            lastOk = sync.optLong("last_ok", 0),
            lastError = sync.optString("last_error"),
            pending = sync.optInt("pending_trips"),
            vin = o.optJSONObject("vehicle")?.optString("vin").orEmpty().trim(),
            throughPhone = net.optString("ssid") == "phone",
        )
    }

    /** Glovebox's side, or null when the server can't be reached or is older than 0.8. */
    suspend fun serverView(context: Context, vehicleId: Int = Settings.get(context).current.vehicleId): ServerView? = withContext(Dispatchers.IO) {
        if (vehicleId <= 0) return@withContext null
        val o = runCatching { JSONObject(GloveboxClient(Settings.get(context).current).canaryStatus(vehicleId)) }.getOrNull() ?: return@withContext null
        val device = o.optJSONObject("device")
        val key = o.optJSONObject("key")
        ServerView(
            enabled = o.optBoolean("enabled"),
            canEnable = o.optBoolean("canEnable"),
            auth = o.optBoolean("auth"),
            serverTime = o.optLong("serverTime"),
            hasDevice = device != null,
            seenAt = device?.optLong("seenAt", 0) ?: 0,
            drives = device?.optInt("drives") ?: 0,
            pending = device?.optInt("pendingTrips") ?: 0,
            firmware = device?.optString("firmware").orEmpty(),
            keyInUse = key?.optBoolean("inUse") ?: false,
            keyless = o.optBoolean("keyless"),
            odometer = device?.optInt("odometer", 0)?.coerceAtLeast(0) ?: 0,
            odometerAt = device?.optLong("odometerAt", 0)?.coerceAtLeast(0) ?: 0,
            recordsOdometer = device?.optBoolean("recordsOdometer", true) ?: true,
        )
    }

    /** The car a VIN belongs to among this account's cars, by Glovebox's records; null when none or the server can't say. */
    suspend fun vehicleFor(context: Context, vin: String): Pair<Int, String>? = withContext(Dispatchers.IO) {
        if (vin.length != 17) return@withContext null
        val o = runCatching { JSONObject(GloveboxClient(Settings.get(context).current).canaryVehicleFor(vin)) }.getOrNull() ?: return@withContext null
        val id = if (o.isNull("vehicleId")) 0 else o.optInt("vehicleId")
        if (id > 0) id to o.optString("vehicleName") else null
    }

    /** The Wi-Fi networks CANary knows (names only; it never sends passwords back), or null when it isn't connected. */
    suspend fun wifiNetworks(): List<String>? {
        val r = CanaryLinkService.api("GET", "/api/config", null, null) ?: return null
        if (r.status != 200) return null
        val list = runCatching { JSONObject(String(r.body, Charsets.UTF_8)).optJSONObject("config")?.optJSONObject("wifi")?.optJSONArray("networks") }.getOrNull()
            ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("ssid")?.takeIf { s -> s.isNotBlank() } }
    }

    /**
     * Adds a Wi-Fi network to CANary (first in its list, so it is kept when the list is full; CANary keeps
     * four). The others keep their passwords: CANary keeps a saved password when only the name is sent.
     */
    suspend fun addWifi(ssid: String, password: String): String? {
        val known = wifiNetworks() ?: return "CANary isn't connected. Switch the ignition on and try again."
        val list = org.json.JSONArray().put(JSONObject().put("ssid", ssid).put("pass", password))
        known.filter { it != ssid }.take(3).forEach { list.put(JSONObject().put("ssid", it)) }
        val r = CanaryLinkService.api("POST", "/api/config", null, JSONObject().put("wifi", JSONObject().put("networks", list)).toString())
            ?: return "CANary isn't connected any more."
        if (r.status != 200) return "CANary didn't take it (${r.status})."
        EventLog.log("CANary: Wi-Fi network added")
        return null
    }

    /**
     * Makes sure a CANary with Wi-Fi of its own knows where to send [vehicleId]'s drives. Quietly: the phone brings
     * them either way. Null when it is set up (or has no Wi-Fi to use it with), else why not.
     */
    suspend fun ownWay(context: Context, vehicleId: Int): String? {
        if (vehicleId <= 0) return null
        if (wifiNetworks().isNullOrEmpty()) return null
        val u = uploads() ?: return null
        if (isOurs(context, u, vehicleId)) return null
        return when (val r = connect(context, vehicleId)) {
            is Result.Sent -> null
            is Result.Off -> r.message
            is Result.Failed -> r.message
        }
    }

    /** Whether [u] already sends [vehicleId]'s drives to this phone's Glovebox. */
    fun isOurs(context: Context, u: Uploads, vehicleId: Int): Boolean {
        val s = Settings.get(context).current
        val auth = Garage.get(context).current.serverAuth
        return u.url.isNotBlank() && LinkCodec.sameServer(u.url, s.baseUrl) && vehicleId > 0 && u.vehicleId == vehicleId && (u.keySet || !auth)
    }

    /** Switches CANary on for the server (the owner account only). Null when it worked, else why not. */
    suspend fun enableOnServer(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            GloveboxClient(Settings.get(context).current).canaryEnable()
            EventLog.log("CANary switched on for the Glovebox server")
            runCatching { SyncWorker.now(context) }
            null
        } catch (e: GloveboxClient.HttpError) {
            when (e.code) {
                403 -> "Only the owner account can switch CANary on. Ask whoever runs this Glovebox to do it under Admin > CANary."
                404, 405 -> "This Glovebox is older than 0.8. Switch CANary on in its Settings > Server on the web."
                else -> e.message ?: "Glovebox refused (${e.code})."
            }
        } catch (e: Exception) {
            "Glovebox didn't answer: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Gives CANary this server's address, the car and a key of its own, then asks it to check in. */
    suspend fun connect(context: Context, vehicleId: Int = Settings.get(context).current.vehicleId): Result = withContext(Dispatchers.IO) {
        val s = Settings.get(context).current
        if (vehicleId <= 0) return@withContext Result.Failed("Choose the car first.")
        val setup = try {
            JSONObject(GloveboxClient(s).canarySetup(vehicleId))
        } catch (e: GloveboxClient.HttpError) {
            val body = runCatching { JSONObject(e.body) }.getOrNull()
            return@withContext when {
                body?.optString("code") == "canary_off" -> Result.Off(body?.optBoolean("canEnable") == true, e.message.orEmpty())
                /* a 0.7.1 server answers 404 when CANary is off, with the same words */
                e.code == 404 && e.message?.startsWith("CANary is switched off") == true -> Result.Off(false, e.message.orEmpty())
                e.code == 405 || (e.code == 404 && e.message?.startsWith("Not found on this server") == true) ->
                    Result.Failed("Glovebox is older than 0.7.1. Update the server, or enter the address and key on CANary's own page.")
                e.code == 403 && e.message?.startsWith("Sign in to make a key") == true ->
                    Result.Failed("This Glovebox (0.7.1) can't make a key for the owner account. Update it to 0.8, or sign the app in as another user.")
                else -> Result.Failed(e.message ?: "Glovebox refused (${e.code}).")
            }
        } catch (e: Exception) {
            return@withContext Result.Failed("Glovebox didn't answer: ${e.message ?: e.javaClass.simpleName}. Is the phone online?")
        }
        val gb = JSONObject().put("url", GloveboxClient.normalise(s.baseUrl)).put("vehicle_id", vehicleId)
        setup.optString("odometerUnit").takeIf { it == "km" || it == "mi" }?.let { gb.put("odometer_unit", it) }
        if (!setup.isNull("apiKey")) setup.optString("apiKey").takeIf { it.isNotBlank() }?.let { gb.put("api_key", it) }
        val r = CanaryLinkService.api("POST", "/api/config", null, JSONObject().put("glovebox", gb).toString())
            ?: return@withContext Result.Failed("CANary isn't connected any more. Is the ignition still on?")
        if (r.status != 200) return@withContext Result.Failed("CANary didn't take the settings (${r.status}).")
        val now = System.currentTimeMillis()
        CanaryLinkService.api("POST", "/api/time", null,
            JSONObject().put("unix", now / 1000).put("tz_offset_min", TimeZone.getDefault().getOffset(now) / 60_000).toString())
        CanaryLinkService.api("POST", "/api/sync", null, "{}")
        EventLog.log("CANary can send to Glovebox by itself now")
        /* an older server sends no clock: then any check-in from a minute ago on counts */
        Result.Sent(setup.optLong("serverTime").takeIf { it > 0 }?.minus(5) ?: (now / 1000 - 60))
    }

    /**
     * Waits until Glovebox hears from CANary after [since] (server clock), up to [seconds]. [progress] gets a
     * line to show meanwhile. On a server older than 0.8 there's no way to ask, so CANary's own word counts.
     */
    suspend fun verify(context: Context, vehicleId: Int, since: Long, seconds: Int = 60, progress: (String) -> Unit = {}): Verified {
        val deadline = System.currentTimeMillis() + seconds * 1000L
        var why: String? = null
        var oldServer = false
        var sawBusy = false
        while (System.currentTimeMillis() < deadline) {
            val server = serverView(context, vehicleId)
            if (server == null) oldServer = true
            if (server != null && server.seenAt >= since) return Verified.Heard
            val device = deviceSync()
            if (device != null) {
                if (device.busy) sawBusy = true
                why = device.lastError.takeIf { it.isNotBlank() }?.let(::friendly)
                progress(when {
                    device.busy && device.throughPhone -> "CANary is checking in through this phone…"
                    device.busy -> "CANary is checking in…"
                    why != null -> why!!
                    else -> "Waiting for CANary to check in…"
                })
                if (oldServer && sawBusy && !device.busy && device.lastError.isBlank() && device.lastOk > 0) return Verified.Heard
                /* CANary gave up with a reason it won't get past by itself (a refused key, a wrong address) */
                if (sawBusy && !device.busy && why != null && !device.lastError.contains("not reachable")) return Verified.NotYet(why)
            }
            delay(3000)
        }
        return Verified.NotYet(why)
    }

    /** CANary's reasons for a failed upload (au12/CANary sync.c), in plain words with what to do. */
    fun friendly(error: String): String {
        val e = error.removePrefix("odometer: ").trim()
        return when {
            e.isBlank() -> ""
            e.startsWith("server not reachable") -> "CANary couldn't reach Glovebox. Check that this phone is online, or that Glovebox is reachable from CANary's Wi-Fi."
            e.startsWith("API key rejected") || e.contains("API key was not accepted") -> "Glovebox turned CANary's key down. Setting it up again gives it a new one."
            e.contains("needs an API key") -> "Glovebox asks for a key and CANary has none. Setting it up again gives it one."
            e.contains("moved to https") -> "Glovebox's address needs https://. Set it under Admin > Server on the web, then set CANary up again."
            e.contains("redirects elsewhere") -> "CANary's Glovebox address sends it somewhere else. Check the server address under Admin > Server, then set CANary up again."
            e.startsWith("not found") -> "Glovebox didn't recognise CANary's car or address. Set CANary up again."
            e.startsWith("sync did not complete") || e.startsWith("unexpected reply") -> "The last upload didn't finish. CANary tries again by itself."
            else -> "CANary says: $e"
        }
    }
}
