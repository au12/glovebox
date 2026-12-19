package com.au12.glovebox.canary

import android.content.Context
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.TimeZone

/**
 * The second half of setting up a CANary device from the phone: once the Bluetooth link is signed in,
 * the phone gives CANary what it needs to send this car's check-ins and drives to Glovebox (this
 * phone's server address, the car, and a key Glovebox makes for it), sets its clock, and asks it to
 * check in. Nothing is typed into CANary's own page.
 */
object CanarySetup {

    /** Where CANary sends its drives, as its settings say. */
    data class Uploads(val url: String, val vehicleId: Int, val keySet: Boolean)

    /** CANary's upload settings over the link, or null when it isn't connected or didn't say. */
    suspend fun uploads(): Uploads? {
        val r = CanaryLinkService.api("GET", "/api/config", null, null) ?: return null
        if (r.status != 200) return null
        val g = runCatching { JSONObject(String(r.body, Charsets.UTF_8)).optJSONObject("config")?.optJSONObject("glovebox") }.getOrNull() ?: return null
        return Uploads(g.optString("url"), g.optInt("vehicle_id"), g.optBoolean("api_key_set"))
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

    /** Whether [u] already sends this phone's car to this phone's Glovebox. */
    fun isOurs(context: Context, u: Uploads): Boolean {
        val s = Settings.get(context).current
        val auth = Garage.get(context).current.serverAuth
        return u.url.isNotBlank() && LinkCodec.sameServer(u.url, s.baseUrl) && s.vehicleId > 0 && u.vehicleId == s.vehicleId && (u.keySet || !auth)
    }

    /** Sets CANary up to send this phone's car to this phone's Glovebox. Null when it worked, else why not. */
    suspend fun connect(context: Context): String? = withContext(Dispatchers.IO) {
        val s = Settings.get(context).current
        if (s.vehicleId <= 0) return@withContext "Choose this phone's car first."
        val setup = try {
            JSONObject(GloveboxClient(s).canarySetup(s.vehicleId))
        } catch (e: GloveboxClient.HttpError) {
            return@withContext if (e.code == 405 || (e.code == 404 && e.message?.startsWith("Not found on this server") == true)) "Glovebox is older than 0.7.1. Update the server, or enter the address and key on CANary's own page."
            else e.message ?: "Glovebox refused (${e.code})."
        } catch (e: Exception) {
            return@withContext "Glovebox didn't answer: ${e.message ?: e.javaClass.simpleName}"
        }
        val gb = JSONObject().put("url", s.baseUrl.trimEnd('/')).put("vehicle_id", s.vehicleId).put("upload_logs", true)
        setup.optString("odometerUnit").takeIf { it == "km" || it == "mi" }?.let { gb.put("odometer_unit", it) }
        if (!setup.isNull("apiKey")) setup.optString("apiKey").takeIf { it.isNotBlank() }?.let { gb.put("api_key", it) }
        val r = CanaryLinkService.api("POST", "/api/config", null, JSONObject().put("glovebox", gb).toString())
            ?: return@withContext "CANary isn't connected any more. Is the ignition still on?"
        if (r.status != 200) return@withContext "CANary didn't take the settings (${r.status})."
        val now = System.currentTimeMillis()
        CanaryLinkService.api("POST", "/api/time", null,
            JSONObject().put("unix", now / 1000).put("tz_offset_min", TimeZone.getDefault().getOffset(now) / 60_000).toString())
        CanaryLinkService.api("POST", "/api/sync", null, "{}")
        EventLog.log("CANary set up to send ${s.vehicleName.ifBlank { "the car" }} to Glovebox")
        null
    }
}
