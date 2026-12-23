package com.au12.glovebox.api

import com.au12.glovebox.canary.GloveboxServer
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.debug.Trace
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
class GloveboxClient(baseUrl: String, private val token: String) : GloveboxServer {

    constructor(s: SettingsSnapshot) : this(s.baseUrl, s.apiKey)

    /** A refusal from the server: its status, its own words, and the whole answer for anything more it said. */
    class HttpError(val code: Int, msg: String, val body: String = "") : IOException(msg)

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

    /** What a CANary device needs to send this car's drives here (Glovebox 0.7.1+): the car, its unit and, on a server with a login, a new key. */
    fun canarySetup(vehicleId: Int): String = request("POST", "/api/app/canary/setup?vehicleId=$vehicleId", "{}")

    /** The server's side of a car's CANary (Glovebox 0.8+): switched on or not, when it last heard from the device, its key. */
    fun canaryStatus(vehicleId: Int): String = request("GET", "/api/app/canary/status?vehicleId=$vehicleId")

    /** Switches CANary on for the whole server (Glovebox 0.8+; the owner account only). */
    fun canaryEnable(): String = request("POST", "/api/app/canary/enable", "{}")

    /** Which of this account's cars a VIN belongs to (Glovebox 0.8+). */
    fun canaryVehicleFor(vin: String): String = request("GET", "/api/app/canary/vehicle?vin=${enc(vin)}")

    // ───────── VINs, and which car a CANary is in (Glovebox 0.14) ─────────

    /** What a VIN says about a car: year, make, model, fuel, a line of details, and a car in the garage that has it. */
    fun vin(vin: String): JSONObject = JSONObject(request("GET", "/api/app/vin/${enc(vin)}"))

    fun setVin(vehicleId: Int, vin: String): JSONObject = JSONObject(request("PUT", "/api/app/vehicles/$vehicleId/vin", JSONObject().put("vin", vin).toString()))

    /** Adds a vehicle; "newCar" names a car CANary found, whose drives then join it. Returns its number and name. */
    fun addVehicle(car: JSONObject): JSONObject = JSONObject(request("POST", "/api/app/vehicles", car.toString()))

    /** "It's one of my cars": the new car's drives join [vehicleId], which gets the VIN. */
    fun claimCar(newCar: Int, vehicleId: Int): JSONObject = JSONObject(request("POST", "/api/app/canary/cars/$newCar/claim", JSONObject().put("vehicleId", vehicleId).toString()))

    /** "Not my car": what was kept of it goes, and nothing more is kept. */
    fun dismissCar(newCar: Int) { request("POST", "/api/app/canary/cars/$newCar/dismiss", "{}") }

    /** This CANary is in that car, whatever Glovebox thinks. */
    fun canaryPut(device: String, vehicleId: Int): JSONObject = JSONObject(request("POST", "/api/app/canary/devices/${enc(device)}/car", JSONObject().put("vehicleId", vehicleId).toString()))

    /** The name the drives with a phone get in the mileage log. Returns the one that counts now. */
    fun namePhone(phone: String, driver: String): String = JSONObject(request("POST", "/api/app/canary/phones", JSONObject().put("phone", phone).put("driver", driver).toString())).optString("driver")

    /** The record kinds, their fields and the units in use (from Glovebox 0.6). */
    fun meta(): String = request("GET", "/api/app/meta")

    /** A car's records of one kind, newest first. */
    fun records(vehicleId: Int, kind: String): String = request("GET", "/api/app/vehicles/$vehicleId/records/${enc(kind)}")

    /**
     * Downloads a file the server keeps (a /documents/… or /images/… address) to [target]. The file gets its
     * name only once all of it has arrived and it isn't a web page sent in its place, so there is never
     * half a document, or a sign-in page, sitting on the phone under a document's name.
     */
    fun download(path: String, target: File) {
        require(path.startsWith("/") && !path.startsWith("//")) { "Not a file on the Glovebox server" }
        val conn = open("GET", path, auth = true)
        conn.setRequestProperty("Accept", "*/*")
        val tmp = File(target.path + ".part")
        try {
            val code = conn.responseCode
            if (code in 300..399 || code == 401 || code == 403) throw HttpError(401, "Signed out on the server. Sign in again.")
            if (code == 404) throw HttpError(404, "The server no longer has this file.")
            if (code !in 200..299) throw HttpError(code, "The server answered $code for this file.")
            target.parentFile?.mkdirs()
            val expected = conn.contentLengthLong
            var total = 0L
            conn.inputStream.use { input -> tmp.outputStream().use { out -> total = input.copyTo(out) } }
            if (expected >= 0 && total != expected) throw IOException("The download stopped early. Try again.")
            val head = tmp.inputStream().use { s -> ByteArray(1024).let { b -> val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
            if (!com.au12.glovebox.data.DocumentNames.plausible(head, total, path)) {
                throw if (total == 0L) IOException("The server sent an empty file.") else HttpError(401, "The server sent a web page instead of the file. Sign in again.")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw IOException("Could not save ${target.name}")
        } finally {
            tmp.delete()
            conn.disconnect()
        }
    }

    /**
     * Stores files on the server (photos of receipts, PDFs) and returns what to put in a record's "files".
     * Each pair is the name to give the file and the file itself.
     */
    fun upload(files: List<Pair<String, File>>): List<com.au12.glovebox.data.GFile> {
        if (files.isEmpty()) return emptyList()
        val boundary = "glovebox" + java.util.UUID.randomUUID().toString().replace("-", "")
        val parts = files.map { (name, file) ->
            val safe = name.map { if (it == '"' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").ifBlank { file.name }
            val header = "--$boundary\r\nContent-Disposition: form-data; name=\"documents\"; filename=\"$safe\"\r\n" +
                "Content-Type: ${com.au12.glovebox.data.DocumentNames.mime(safe)}\r\n\r\n"
            header.toByteArray(Charsets.UTF_8) to file
        }
        val closing = "--$boundary--\r\n".toByteArray()
        val length = parts.sumOf { it.first.size + it.second.length() + 2 } + closing.size
        val conn = open("POST", "/api/app/files", auth = true)
        try {
            conn.doOutput = true
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(length)
            conn.outputStream.use { out ->
                for ((header, file) in parts) {
                    out.write(header)
                    file.inputStream().use { it.copyTo(out) }
                    out.write("\r\n".toByteArray())
                }
                out.write(closing)
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 300..399) throw HttpError(401, "Signed out on the server. Sign in again.")
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299) throw HttpError(code, json?.optString("error").orEmpty().ifBlank {
                when (code) { 401, 403 -> "This phone isn't allowed to add files."; 404 -> "This server can't take files from the app. Is it Glovebox 0.6 or later?"; 413 -> "The file is too big for the server."; else -> "HTTP $code" }
            })
            val stored = com.au12.glovebox.data.GarageParser.files(json ?: JSONObject())
            if (stored.size != files.size) throw IOException("The server kept ${stored.size} of ${files.size} files.")
            return stored
        } finally {
            conn.disconnect()
        }
    }

    /** The address that opens a web page inside the app, signed in (needs the token header, see [webHeaders]). */
    fun webUrl(page: String): String = "$base/api/app/web?to=${enc(page)}"
    fun webHeaders(): Map<String, String> = mapOf("x-api-key" to token)

    /**
     * Adds a record of any kind through /api/app, where a number is a number: upstream's API reads "41.07"
     * with the server's language, and a server set to German or French stored it as 4107. Returns the stored
     * record when the server sends it. A server older than Glovebox 0.6 doesn't have /api/app's records
     * (404); it gets upstream's API for the four kinds the app could add then.
     */
    fun addRecord(vehicleId: Int, kind: String, body: JSONObject): JSONObject? {
        try {
            val reply = request("POST", "/api/app/vehicles/$vehicleId/records/${enc(kind)}", body.toString())
            return runCatching { JSONObject(reply).optJSONObject("record") }.getOrNull()
        } catch (e: HttpError) {
            if (e.code != 404 && e.code != 405) throw e
            val legacy = legacy(kind, body) ?: throw HttpError(e.code, "This server is too old for that. Update Glovebox to 0.6 or later.")
            post("${legacy.first}?vehicleId=$vehicleId", legacy.second)
            return null
        }
    }

    /** Changes a record: only the fields in [body] change. */
    fun updateRecord(vehicleId: Int, kind: String, id: Int, body: JSONObject): JSONObject? {
        val reply = request("PUT", "/api/app/vehicles/$vehicleId/records/${enc(kind)}/$id", body.toString())
        return runCatching { JSONObject(reply).optJSONObject("record") }.getOrNull()
    }

    fun deleteRecord(vehicleId: Int, kind: String, id: Int) {
        request("DELETE", "/api/app/vehicles/$vehicleId/records/${enc(kind)}/$id")
    }

    /** Moves a repeating reminder on to its next interval, counted from the work that was just logged. */
    fun reminderDone(vehicleId: Int, id: Int, date: String?, odometer: Long?) {
        val body = JSONObject()
        if (!date.isNullOrBlank()) body.put("date", date)
        if (odometer != null && odometer > 0) body.put("odometer", odometer)
        request("POST", "/api/app/vehicles/$vehicleId/reminders/$id/done", body.toString())
    }

    /** The same record for upstream's API, which reads every value as text. Null for kinds it can't add. */
    private fun legacy(kind: String, b: JSONObject): Pair<String, JSONObject>? {
        fun n(key: String) = num(b.optDouble(key, 0.0).takeIf { it.isFinite() } ?: 0.0)
        fun tags() = (b.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()).joinToString(" ")
        return when (kind) {
            "odometer" -> "/api/vehicle/odometerrecords/add" to JSONObject().put("date", b.optString("date")).put("odometer", b.optLong("odometer").toString())
                .put("notes", b.optString("notes")).put("tags", tags())
            "fuel" -> "/api/vehicle/gasrecords/add" to JSONObject().put("date", b.optString("date")).put("odometer", b.optLong("odometer").toString())
                .put("fuelConsumed", n("fuelConsumed")).put("cost", n("cost")).put("isFillToFull", b.optBoolean("isFillToFull", true).toString())
                .put("missedFuelUp", b.optBoolean("missedFuelUp", false).toString()).put("notes", b.optString("notes"))
            "service" -> "/api/vehicle/servicerecords/add" to JSONObject().put("date", b.optString("date")).put("odometer", b.optLong("odometer").toString())
                .put("description", b.optString("description")).put("cost", n("cost")).put("notes", b.optString("notes"))
            "note" -> "/api/vehicle/notes/add" to JSONObject().put("description", b.optString("description")).put("noteText", b.optString("noteText"))
                .put("tags", tags()).put("pinned", b.optBoolean("pinned", false).toString())
            else -> null
        }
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
        if (auth && token.isNotBlank()) conn.setRequestProperty("x-api-key", token.trim())
        return conn
    }

    /** With debug mode on, each request gets a number the server's own record shows too. */
    private fun number(conn: HttpURLConnection): String? = if (!Trace.on) null else "a-%06x".format(java.util.concurrent.ThreadLocalRandom.current().nextInt(1 shl 24))
        .also { conn.setRequestProperty("X-Request-Id", it) }

    private fun shown(path: String) = path.substringBefore("?") + path.substringAfter("?", "").let { if (it.isEmpty()) "" else "?$it" }

    /**
     * One request, whatever comes of it: the answer's status and text, or 0 and why when the server couldn't be
     * reached. Being sent to the sign-in page means this phone's sign-in no longer works (401). Any other web page or
     * redirect is somebody else's: a hotel's Wi-Fi, a proxy.
     */
    override fun send(method: String, path: String, contentType: String?, body: ByteArray?): GloveboxServer.Answer {
        val started = System.currentTimeMillis()
        var id: String? = null
        val answer = try {
            val conn = open(method, path, auth = true)
            id = number(conn)
            try {
                conn.readTimeout = 90_000 // the last piece of a drive is answered once the server has unpacked and analysed it
                if (body != null && method != "GET") { // Java would quietly make a GET with a body a POST
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code in 300..399 && conn.getHeaderField("Location").orEmpty().contains("/login", ignoreCase = true)) GloveboxServer.Answer(401, "")
                else GloveboxServer.Answer(code, text)
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            GloveboxServer.Answer(0, e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            GloveboxServer.Answer(0, e.message ?: "The server's address isn't right")
        }
        Trace.log("http") { "id=$id $method ${shown(path)} out=${body?.size ?: 0} -> ${answer.status} in ${System.currentTimeMillis() - started} ms ${answer.body.take(300)}" }
        return answer
    }

    private fun request(method: String, path: String, jsonBody: String? = null, auth: Boolean = true): String {
        val started = System.currentTimeMillis()
        val conn = open(method, path, auth)
        val id = number(conn)
        return try {
            requested(conn, jsonBody).also { Trace.log("http") { "id=$id $method ${shown(path)} -> ok, ${it.length} characters in ${System.currentTimeMillis() - started} ms" } }
        } catch (e: IOException) {
            Trace.log("http") { "id=$id $method ${shown(path)} -> ${(e as? HttpError)?.code ?: e.javaClass.simpleName} ${e.message} in ${System.currentTimeMillis() - started} ms" }
            throw e
        }
    }

    private fun requested(conn: HttpURLConnection, jsonBody: String?): String {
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
                throw HttpError(code, body = text.take(4000), msg = message.ifBlank {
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
