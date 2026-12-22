package com.au12.glovebox.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.au12.glovebox.canary.LinkCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToLong

enum class AuthMode { API_KEY, BASIC }
enum class UploadUnit(val label: String) { MILES("mi"), KILOMETERS("km") }

/** A CANary this phone is paired with. [device] is its own id, known after the first connection. */
data class PairedCanary(val mac: String, val name: String, val device: String = "")

data class SettingsSnapshot(
    val baseUrl: String = "",
    val authMode: AuthMode = AuthMode.API_KEY,
    val apiKey: String = "",
    val username: String = "",
    val password: String = "",
    val vehicleId: Int = 0,
    val vehicleName: String = "",
    val dongleMac: String? = null,
    val dongleName: String? = null,
    /** "ble" or "classic": how the dongle is reached. */
    val dongleKind: String = "ble",
    val dongleNamePattern: String = DEFAULT_NAME_PATTERN,
    val carBtMacs: Set<String> = emptySet(),
    val useAndroidAuto: Boolean = true,
    val voltageThreshold: Float = 13.1f,
    val uploadUnit: UploadUnit = UploadUnit.MILES,
    val offset: Int = 0,
    val minDelta: Int = 1,
    val tag: String = "obd",
    val notes: String = "Auto: OBD odometer (Glovebox app)",
    val wifiOnly: Boolean = false,
    val odoSource: String? = null,
    val bmwVariableDlc: Boolean = false,
    /** Who the phone is signed in as on the Glovebox server (empty: not signed in, or a plain API key). */
    val accountName: String = "",
    /** Keep every document attached to records on the phone, not only the ones opened. */
    val offlineDocs: Boolean = true,
    /** Run CANary's checks on the phone during drives, with the OBD dongle (an ELM327). */
    val phoneCanary: Boolean = true,
    /** The CANarys (WiCAN Pros) paired with this phone: one for each car that has one. */
    val canaries: List<PairedCanary> = emptyList(),
    /** The one in the car the phone was in last: what the screens show. */
    val canaryMac: String? = null,
    val canaryName: String? = null,
    /** This phone's key for CANary devices, made once; the device keeps it after the first pairing. */
    val canaryLinkKey: String = "",
    /** Debug mode: records in detail what the app, CANary and the server do. Unix seconds until when; 0 is off. */
    val debugUntil: Long = 0,
    /** The CANary whose own record this phone switched on, to be switched off again; and whether it switched on the server's. */
    val canaryDebugByUs: String = "",
    val serverDebugByUs: Boolean = false,
) {
    val signedIn: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    val lubeLoggerConfigured: Boolean get() = baseUrl.isNotBlank() && vehicleId != 0 &&
        (if (authMode == AuthMode.API_KEY) apiKey.isNotBlank() else username.isNotBlank())

    /** Converts the car's internal kilometre count into the value LubeLogger should store. */
    fun toUploadValue(km: Long): Long = when (uploadUnit) {
        UploadUnit.MILES -> (km * KM_TO_MI).roundToLong() + offset
        UploadUnit.KILOMETERS -> km + offset
    }

    companion object {
        const val KM_TO_MI = 0.621371
        const val DEFAULT_NAME_PATTERN = "(?i).*(veepeak|obd|elm|vlink).*"
    }
}

/** Plain SharedPreferences: synchronous reads are handy from receivers and the service. */
class Settings private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<SettingsSnapshot> = _flow.asStateFlow()
    val current: SettingsSnapshot get() = _flow.value

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> _flow.value = read() }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun read(): SettingsSnapshot = SettingsSnapshot(
        baseUrl = prefs.getString("baseUrl", "")!!,
        authMode = runCatching { AuthMode.valueOf(prefs.getString("authMode", AuthMode.API_KEY.name)!!) }
            .getOrDefault(AuthMode.API_KEY),
        apiKey = prefs.getString("apiKey", "")!!,
        username = prefs.getString("username", "")!!,
        password = prefs.getString("password", "")!!,
        vehicleId = prefs.getInt("vehicleId", 0),
        vehicleName = prefs.getString("vehicleName", "")!!,
        dongleMac = prefs.getString("dongleMac", null),
        dongleName = prefs.getString("dongleName", null),
        dongleKind = prefs.getString("dongleKind", "ble")!!,
        dongleNamePattern = prefs.getString("dongleNamePattern", SettingsSnapshot.DEFAULT_NAME_PATTERN)!!,
        carBtMacs = prefs.getStringSet("carBtMacs", emptySet())!!.toSet(),
        useAndroidAuto = prefs.getBoolean("useAndroidAuto", true),
        voltageThreshold = prefs.getFloat("voltageThreshold", 13.1f),
        uploadUnit = runCatching { UploadUnit.valueOf(prefs.getString("uploadUnit", UploadUnit.MILES.name)!!) }
            .getOrDefault(UploadUnit.MILES),
        offset = prefs.getInt("offset", 0),
        minDelta = prefs.getInt("minDelta", 1),
        tag = prefs.getString("tag", "obd")!!,
        notes = prefs.getString("notes", "Auto: OBD odometer (Glovebox app)")!!,
        wifiOnly = prefs.getBoolean("wifiOnly", false),
        odoSource = prefs.getString("odoSource", null),
        bmwVariableDlc = prefs.getBoolean("bmwVariableDlc", false),
        accountName = prefs.getString("accountName", "")!!,
        offlineDocs = prefs.getBoolean("offlineDocs", true),
        phoneCanary = prefs.getBoolean("phoneCanary", true),
        canaries = readCanaries(),
        canaryMac = prefs.getString("canaryMac", null),
        canaryName = prefs.getString("canaryName", null),
        canaryLinkKey = prefs.getString("canaryLinkKey", "")!!,
        debugUntil = prefs.getLong("debugUntil", 0),
        canaryDebugByUs = prefs.getString("canaryDebugByUs", "")!!,
        serverDebugByUs = prefs.getBoolean("serverDebugByUs", false),
    )

    /** An app from before 0.12 knew one CANary, by its address and name. */
    private fun readCanaries(): List<PairedCanary> {
        val text = prefs.getString("canaries", null)
            ?: return listOfNotNull(prefs.getString("canaryMac", null)?.let { PairedCanary(it, prefs.getString("canaryName", null) ?: "CANary") })
        val a = runCatching { org.json.JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("mac").isNotBlank() }
            .map { PairedCanary(it.optString("mac"), it.optString("name").ifBlank { "CANary" }, it.optString("device")) }
    }

    private fun keepCanaries(list: List<PairedCanary>, shown: PairedCanary?) = update {
        val a = org.json.JSONArray()
        list.forEach { a.put(org.json.JSONObject().put("mac", it.mac).put("name", it.name).put("device", it.device)) }
        putString("canaries", a.toString())
        if (shown == null) { remove("canaryMac"); remove("canaryName") } else { putString("canaryMac", shown.mac); putString("canaryName", shown.name) }
    }

    /** A CANary was paired, or the phone just connected to one: it is the one the screens show now. */
    @Synchronized
    fun sawCanary(mac: String, name: String, device: String) {
        val before = current.canaries.firstOrNull { it.mac == mac }
        val now = PairedCanary(mac, name.ifBlank { before?.name ?: "CANary" }, device.ifBlank { before?.device.orEmpty() })
        if (now == before && current.canaryMac == mac) return
        keepCanaries(if (before == null) current.canaries + now else current.canaries.map { if (it.mac == mac) now else it }, now)
    }

    /** Which CANary the screens show. */
    @Synchronized
    fun showCanary(mac: String) { current.canaries.firstOrNull { it.mac == mac }?.let { keepCanaries(current.canaries, it) } }

    @Synchronized
    fun dropCanary(mac: String) {
        val left = current.canaries.filter { it.mac != mac }
        keepCanaries(left, left.firstOrNull { it.mac == current.canaryMac } ?: left.firstOrNull())
    }

    /** This phone's key for the CANary link, made the first time it is needed. */
    @Synchronized
    fun canaryKey(): String {
        current.canaryLinkKey.takeIf { it.length >= 16 }?.let { return it }
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        val key = (1..32).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        update { putString("canaryLinkKey", key) }
        return key
    }

    /** What CANary calls this phone. */
    val phoneName: String by lazy { LinkCodec.phoneName(Build.MODEL, canaryKey()) }

    fun update(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _flow.value = read()
    }

    companion object {
        @Volatile private var instance: Settings? = null
        fun get(context: Context): Settings = instance ?: synchronized(this) {
            instance ?: Settings(context.applicationContext).also { instance = it }
        }
    }
}
