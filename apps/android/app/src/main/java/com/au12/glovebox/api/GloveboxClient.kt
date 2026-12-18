package com.au12.glovebox.api

import com.au12.glovebox.data.SettingsSnapshot
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Glovebox server's app routes (docs/apps.md) plus the upstream record API it shares with LubeLogger.
 * Everything authenticates with the phone's own token in the x-api-key header.
 */
class GloveboxClient(baseUrl: String, private val token: String) {

    constructor(s: SettingsSnapshot) : this(s.baseUrl, s.apiKey)

    class HttpError(val code: Int, msg: String) : IOException(msg)

    data class SignIn(val token: String, val userName: String, val serverJson: JSONObject)

    val base = normalise(baseUrl)

    /** Signs in with a user name and password (ignored by a server without sign-in) and returns the phone's token. */
    fun signIn(username: String, password: String, device: String): SignIn {
        val body = JSONObject().put("username", username).put("password", password).put("device", device)
        val json = JSONObject(request("POST", "/api/app/signin", body.toString(), auth = false))
        if (!json.optBoolean("ok")) throw IOException(json.optString("error", "Sign-in failed"))
        return SignIn(json.getString("token"), json.optJSONObject("user")?.optString("name").orEmpty(),
            json.optJSONObject("server") ?: JSONObject())
    }

    fun signOut() {
        request("POST", "/api/app/signout")
    }

    /** The offline bundle. Returns null when the server says nothing changed since [version]. */
    fun sync(version: String?): String? {
        val text = request("GET", "/api/app/sync" + (version?.let { "?version=${enc(it)}" } ?: ""))
        val json = JSONObject(text)
        return if (json.optBoolean("unchanged")) null else text
    }

    fun canary(vehicleId: Int, week: String? = null): String =
        request("GET", "/api/app/canary?vehicleId=$vehicleId" + (week?.let { "&week=${enc(it)}" } ?: ""))

    fun guide(): String = request("GET", "/api/app/guide")

    /** Downloads a document (a /documents/... address from the sync) to [target]. */
    fun download(path: String, target: File) {
        val conn = open("GET", path, auth = true)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpError(code, "HTTP $code while downloading")
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(target)) throw IOException("Could not save ${target.name}")
        } finally {
            conn.disconnect()
        }
    }

    /** The address that opens a web page inside the app, signed in (needs the token header, see [webHeaders]). */
    fun webUrl(page: String): String = "$base/api/app/web?to=${enc(page)}"
    fun webHeaders(): Map<String, String> = mapOf("x-api-key" to token)

    fun addOdometer(vehicleId: Int, odometer: Long, notes: String, tags: String, date: Date = Date()): String =
        add("odometer", vehicleId,
            JSONObject().put("date", day(date)).put("odometer", odometer).put("notes", notes).put("tags", tagList(tags)),
            "/api/vehicle/odometerrecords/add?vehicleId=$vehicleId", JSONObject()
                .put("date", day(date)).put("odometer", odometer.toString()).put("notes", notes).put("tags", tags))

    fun addFuel(vehicleId: Int, odometer: Long, fuel: Double, cost: Double, full: Boolean, missed: Boolean, notes: String, date: Date = Date()): String =
        add("fuel", vehicleId,
            JSONObject().put("date", day(date)).put("odometer", odometer).put("fuelConsumed", fuel).put("cost", cost)
                .put("isFillToFull", full).put("missedFuelUp", missed).put("notes", notes),
            "/api/vehicle/gasrecords/add?vehicleId=$vehicleId", JSONObject()
                .put("date", day(date)).put("odometer", odometer.toString()).put("fuelConsumed", num(fuel)).put("cost", num(cost))
                .put("isFillToFull", full.toString()).put("missedFuelUp", missed.toString()).put("notes", notes))

    fun addService(vehicleId: Int, odometer: Long, description: String, cost: Double, notes: String, date: Date = Date()): String =
        add("service", vehicleId,
            JSONObject().put("date", day(date)).put("odometer", odometer).put("description", description).put("cost", cost).put("notes", notes),
            "/api/vehicle/servicerecords/add?vehicleId=$vehicleId", JSONObject()
                .put("date", day(date)).put("odometer", odometer.toString()).put("description", description).put("cost", num(cost)).put("notes", notes))

    fun addNote(vehicleId: Int, description: String, text: String, tags: String): String =
        add("note", vehicleId,
            JSONObject().put("description", description).put("noteText", text).put("tags", tagList(tags)).put("pinned", false),
            "/api/vehicle/notes/add?vehicleId=$vehicleId", JSONObject()
                .put("description", description).put("noteText", text).put("tags", tags).put("pinned", "false"))

    /**
     * Adds a record through /api/app, where a number is a number: upstream's API reads "41.07" with the
     * server's language, and a server set to German or French stored it as 4107. A server older than
     * Glovebox 0.6 doesn't have /api/app's records (404) and gets upstream's API as before.
     */
    private fun add(kind: String, vehicleId: Int, typed: JSONObject, legacyPath: String, legacy: JSONObject): String {
        try {
            request("POST", "/api/app/vehicles/$vehicleId/records/$kind", typed.toString())
            return "Saved"
        } catch (e: HttpError) {
            if (e.code != 404 && e.code != 405) throw e
        }
        return post(legacyPath, legacy)
    }

    private fun post(path: String, body: JSONObject): String {
        val resp = request("POST", path, body.toString())
        val json = runCatching { JSONObject(resp) }.getOrNull()
        if (json != null && json.has("success") && !json.optBoolean("success")) {
            throw IOException(json.optString("message").ifBlank { "The server refused it" })
        }
        return json?.optString("message").orEmpty().ifBlank { "Saved" }
    }

    private fun open(method: String, path: String, auth: Boolean): HttpURLConnection {
        require(base.startsWith("http")) { "The server address must start with http:// or https://" }
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("culture-invariant", "true")
        if (auth) conn.setRequestProperty("x-api-key", token.trim())
        return conn
    }

    private fun request(method: String, path: String, jsonBody: String? = null, auth: Boolean = true): String {
        val conn = open(method, path, auth)
        try {
            if (jsonBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(jsonBody.toByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 300..399) throw HttpError(401, "Signed out on the server. Sign in again.")
            if (code !in 200..299) {
                val message = runCatching { JSONObject(text).optString("error") }.getOrNull().orEmpty()
                throw HttpError(code, message.ifBlank {
                    when (code) {
                        401, 403 -> "Signed out on the server. Sign in again."
                        404 -> "Not found on this server. Is it Glovebox 0.5 or later?"
                        else -> "HTTP $code"
                    }
                })
            }
            if (text.trimStart().startsWith("<")) throw HttpError(401, "Got a web page instead of data: sign in again.")
            return text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        /** The upstream API reads every field as text, with culture-invariant numbers. */
        fun num(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')
        fun day(d: Date): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
        /** "oil diy" → ["oil","diy"]: /api/app takes tags as a list. */
        fun tagList(tags: String): org.json.JSONArray = org.json.JSONArray(tags.split(' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct())

        /** "glovebox.example.com" → "https://glovebox.example.com"; trailing slashes dropped. */
        fun normalise(url: String): String {
            val t = url.trim().trimEnd('/')
            if (t.isEmpty()) return t
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }

        data class Link(val server: String, val token: String)

        /** Reads the "Link a phone" code: glovebox://link?server=…&token=… */
        fun parseLink(text: String): Link? {
            val t = text.trim()
            if (!t.startsWith("glovebox://link?")) return null
            val params = t.substringAfter('?').split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
            val server = params["server"]?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
            val token = params["token"]?.takeIf { it.length in 16..128 && it.all { c -> c.isLetterOrDigit() } } ?: return null
            return Link(normalise(server), token)
        }
    }
}
