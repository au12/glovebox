package com.au12.glovebox.canary

import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** The Glovebox server, as the deliverer sees it. */
interface GloveboxServer {
    /** [status] 0: it couldn't be reached at all. */
    class Answer(val status: Int, val body: String) {
        fun json(): JSONObject = runCatching { JSONObject(body) }.getOrDefault(JSONObject())
    }
    fun send(method: String, path: String, contentType: String? = null, body: ByteArray? = null): Answer
}

/** Why nothing more can be delivered right now. */
enum class Blocked {
    NOTHING,
    /** The phone is offline, or the server can't be reached or is having trouble. Goes on by itself. */
    OFFLINE,
    /** The phone's sign-in no longer works. */
    SIGNED_OUT,
    /** The person can see the car but not change it. */
    NOT_ALLOWED,
    /** CANary is switched off on the server. */
    CANARY_OFF,
    /** It isn't known which car this CANary is in. */
    NO_CAR,
}

data class Delivery(
    val busy: Boolean = false,
    val drive: String = "",
    val sent: Long = 0,
    val size: Long = 0,
    val blocked: Blocked = Blocked.NOTHING,
    /** The server's own words, when it said something. */
    val detail: String = "",
)

/** Something the server said that its person should hear about. */
sealed interface CarNews {
    /** CANary was in [from] and is in [to] now; its drives go there. */
    data class Moved(val device: String, val from: String, val to: String) : CarNews
    /** CANary is in a car that isn't in the garage: Glovebox's number for it, and what it makes of its VIN. */
    data class NewCar(val device: String, val id: Int, val name: String) : CarNews
}

/**
 * Brings what the phone carries to Glovebox: check-ins first, then drives, newest first, each going on from
 * where the server says it stopped. Works with or without the car nearby. A server that can't be reached, or
 * says it is busy, ends the round; whoever runs it tries again later.
 *
 * Which car something belongs to is the server's to say, by the VIN CANary read (0.14): the phone only passes on what
 * it knows, for each drive its own. An older server goes by the car the phone names. A drive that someone else is
 * sending, or that is of a car this account may not add to, waits by itself and never holds up the others.
 *
 * Plain Kotlin, no Android. The same in the iPhone app (`Deliverer.swift`); change both together.
 */
class Deliverer(
    private val store: CourierStore,
    private val server: GloveboxServer,
    private val phone: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val progress: (Delivery) -> Unit = {},
    private val news: (CarNews) -> Unit = {},
) {
    companion object {
        /** Under the 1 MB many reverse proxies allow unless told otherwise. */
        private const val CHUNK = 768 * 1024
        private const val SMALLEST_CHUNK = 32 * 1024
        /** One round at a time, whoever starts it: two would send the same drive twice. */
        private val round = Mutex()
        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    }

    private class Stop(val blocked: Blocked, val detail: String) : Exception(detail)
    private var chunk = CHUNK
    /** The server works out the car by itself (0.14); null until it was asked. */
    private var byVin: Boolean? = null

    /** Delivers what there is. Says what got in the way, if anything. */
    suspend fun run(): Delivery {
        round.lock()
        try {
            var last = Delivery()
            for (c in store.all()) {
                if (!hasWork(c)) continue
                last = try {
                    device(c.device)
                    Delivery()
                } catch (e: Stop) {
                    Trace.log("deliver") { "stopped: ${e.blocked} ${e.detail}" }
                    Delivery(blocked = e.blocked, detail = e.detail)
                }
                if (last.blocked == Blocked.OFFLINE || last.blocked == Blocked.SIGNED_OUT) break
            }
            progress(last)
            return last
        } finally {
            round.unlock()
        }
    }

    /** Whether there is anything of this CANary's to deliver now. */
    fun hasWork(c: Carried): Boolean = (c.checkinAt > 0 && !c.checkinDelivered) || (c.profileWanted && store.hasProfile(c.device, c.profile)) ||
        c.drives.any { it.stage == Stage.HERE && it.retryAt <= clock() }

    private suspend fun device(id: String) {
        val c = store.get(id) ?: return
        if (c.vehicleId <= 0 && !findsTheCar()) throw Stop(Blocked.NO_CAR, "")
        if (c.checkinAt > 0 && !c.checkinDelivered) checkin(c)
        store.get(id)?.let { if (it.profileWanted && store.hasProfile(id, it.profile)) profile(it) }
        while (true) {
            // looked up again each time: a newer drive may have come in meanwhile
            val now = store.get(id) ?: break
            val d = now.drives.firstOrNull { it.stage == Stage.HERE && it.retryAt <= clock() } ?: break
            drive(now, d)
        }
    }

    private fun findsTheCar(): Boolean = byVin ?: run {
        val a = server.send("GET", "/api/canary/hello")
        check(a)
        (a.json().optInt("routes_by_vin") > 0).also { byVin = it }
    }

    private fun checkin(c: Carried) {
        val text = store.checkinText(c.device) ?: return
        val a = server.send("POST", "/api/canary/checkin?vehicleId=${c.vehicleId}&via=phone&at=${c.checkinAt}&phone=${enc(phone)}", "application/json", text.toByteArray())
        if (notYours(a)) {
            // it is in someone else's car; the drives it made elsewhere still go where they belong
            store.placed(c.device, 0, a.json().optString("vehicle"), "not_yours")
            store.checkinDelivered(c.device, c.checkinAt, true)
            Trace.log("deliver") { "check-in of ${c.device}: its car isn't this account's to add to" }
            return
        }
        check(a)
        if (a.status != 200) throw Stop(Blocked.OFFLINE, said(a))
        val o = a.json()
        whereItIs(c, o)
        store.checkinDelivered(c.device, c.checkinAt, o.optBoolean("have_profile", true))
        Trace.log("deliver") { "check-in of ${c.device} for car ${o.optInt("vehicle_id", c.vehicleId)} (${o.optString("how").ifEmpty { "as the phone said" }}), ${clock() / 1000 - c.checkinAt} s old: taken" }
    }

    /** The car the server filed the check-in under, and what about that is news. */
    private fun whereItIs(c: Carried, o: JSONObject) {
        val how = o.optString("how").ifEmpty { return }
        val new = o.optJSONObject("new_car")
        when {
            o.optInt("vehicle_id") > 0 -> store.placed(c.device, o.optInt("vehicle_id"), o.optString("vehicle"), how)
            new != null -> store.placed(c.device, 0, "", how, new.optInt("id"), new.optString("name"))
            else -> store.placed(c.device, 0, "", how)
        }
        val left = o.optJSONObject("moved_from")?.optString("vehicle").orEmpty()
        if (new != null && new.optInt("id") != c.newCar) news(CarNews.NewCar(c.device, new.optInt("id"), new.optString("name")))
        else if (left.isNotEmpty() && o.optString("vehicle").isNotEmpty()) news(CarNews.Moved(c.device, left, o.optString("vehicle")))
    }

    private fun profile(c: Carried) {
        val a = server.send("PUT", "/api/canary/profile?hash=${c.profile}", "application/json", store.profileFile(c.device, c.profile).readBytes())
        check(a)
        if (a.status == 200) store.profileDelivered(c.device)
        Trace.log("deliver") { "profile ${c.profile}: ${a.status}" }
    }

    private suspend fun drive(c: Carried, d: Drive) {
        val file = store.file(c.device, d.id)
        val size = file.length()
        if (size <= 0) return store.startOver(c.device, d.id, "its copy on the phone is gone")
        val packed = d.enc.isNotEmpty()
        val base = "/api/canary/trips/${d.id}"
        val car = "vehicleId=${c.vehicleId}&device=${enc(c.device)}${d.car?.let { "&vin=${enc(it)}" }.orEmpty()}&phone=${enc(phone)}"
        val st = server.send("GET", "$base/status?$car${if (packed) "&enc=${d.enc}" else ""}")
        if (setAside(c, d, st)) return
        check(st)
        if (st.status != 200) throw Stop(Blocked.OFFLINE, said(st))
        if (st.json().optBoolean("complete")) return done(c, d, if (st.json().optBoolean("kept", true)) "was there already" else "was of a car that isn't yours and not kept", st.json())
        var at = st.json().optLong("received").coerceIn(0, size)
        progress(Delivery(true, d.id, at, size))
        var stuck = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val body = piece(file, at, minOf(chunk.toLong(), size - at).toInt())
            val crc = CRC32().apply { update(body) }.value
            val a = server.send("POST", "$base/chunk?$car&offset=$at&total=$size&crc=${"%08x".format(crc)}&start=${d.start}" +
                (if (packed) "&enc=${d.enc}&rawsize=${d.raw}&rawcrc=${d.rawCrc}" else ""), "application/octet-stream", body)
            if (a.status == 413 && chunk > SMALLEST_CHUNK) { // something in between takes less at once
                chunk /= 2
                Trace.log("deliver") { "413: pieces of ${chunk / 1024} KB from now on" }
                continue
            }
            if (a.status == 422) {
                // it doesn't unpack to the recording: collect it again, once; after that it waits a day
                Trace.log("deliver") { "${d.id} did not unpack on the server" }
                if (d.tries < 1) store.startOver(c.device, d.id, "it didn't unpack on the server") else store.failed(c.device, d.id, "Glovebox couldn't unpack it", 24 * 3_600_000L)
                return
            }
            if (setAside(c, d, a)) return
            check(a)
            val o = a.json()
            if (a.status == 200 && o.optBoolean("complete")) return done(c, d, if (o.optBoolean("kept", true)) "arrived" else "was of another car and not kept", o)
            if (a.status != 200 && a.status != 400) throw Stop(Blocked.OFFLINE, said(a))
            val now = o.optLong("received", at).coerceIn(0, size)
            if (now <= at && ++stuck >= 4) {
                store.failed(c.device, d.id, said(a), 30 * 60_000L)
                return
            }
            if (now > at) stuck = 0
            at = now
            store.sent(c.device, d.id, at)
            progress(Delivery(true, d.id, at, size))
        }
    }

    /** This one drive has to wait, and the others go on: someone else is sending it, or it is of a car that isn't this account's to add to. */
    private fun setAside(c: Carried, d: Drive, a: GloveboxServer.Answer): Boolean {
        val o = a.json()
        if (a.status == 409 && o.optString("code") == "busy") {
            val by = LinkCodec.shownPhone(o.optString("by"))
            val wait = o.optLong("retry_s", 90).coerceIn(5, 600)
            Trace.log("deliver") { "${d.id} is on its way from ${o.optString("by")}; again in $wait s" }
            store.later(c.device, d.id, "Being sent by $by", wait * 1000)
            return true
        }
        if (notYours(a)) {
            Trace.log("deliver") { "${d.id} is of a car that isn't this account's to add to" }
            store.failed(c.device, d.id, "Made in the ${o.optString("vehicle").ifEmpty { "car of someone else" }}, which isn't shared with you", 24 * 3_600_000L)
            return true
        }
        return false
    }

    private fun notYours(a: GloveboxServer.Answer) = a.status == 403 && a.json().optString("code") == "not_yours"

    private fun done(c: Carried, d: Drive, how: String, answer: JSONObject) {
        store.delivered(c.device, d.id, answer.optString("vehicle").ifEmpty { answer.optJSONObject("new_car")?.optString("name").orEmpty() })
        Trace.log("deliver") { "${d.id} $how${answer.optInt("vehicle_id").takeIf { it > 0 }?.let { " on car $it" }.orEmpty()}" }
        progress(Delivery(true, d.id, d.size, d.size))
    }

    private fun piece(file: File, from: Long, length: Int): ByteArray = RandomAccessFile(file, "r").use { f ->
        f.seek(from)
        ByteArray(length).also { f.readFully(it) }
    }

    private fun said(a: GloveboxServer.Answer): String = if (a.status == 0) a.body else a.json().let { o -> o.optString("error").ifBlank { o.optString("message") } }.ifBlank { "HTTP ${a.status}" }

    /** What stops everything, not just this request. */
    private fun check(a: GloveboxServer.Answer) {
        // Glovebox answers in JSON; anything else came from something in between (a proxy, a firewall, a login page)
        val ours = a.body.trimStart().startsWith("{")
        when {
            a.status == 0 -> throw Stop(Blocked.OFFLINE, a.body)
            a.status == 401 -> throw Stop(Blocked.SIGNED_OUT, "")
            !ours && (a.status in 200..399 || a.status == 403 || a.status == 404) -> throw Stop(Blocked.OFFLINE, "something in front of the server answered in its place, HTTP ${a.status}")
            a.status == 403 -> throw Stop(Blocked.NOT_ALLOWED, said(a))
            a.status == 404 && said(a).contains("no such vehicle") -> throw Stop(Blocked.NO_CAR, "")
            a.status == 404 -> throw Stop(Blocked.CANARY_OFF, said(a))
            a.status == 429 || a.status >= 500 -> throw Stop(Blocked.OFFLINE, said(a))
        }
    }
}
