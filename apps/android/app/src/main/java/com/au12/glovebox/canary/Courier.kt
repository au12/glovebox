package com.au12.glovebox.canary

import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** What the phone is doing with CANary right now, for the screens. */
data class Collecting(
    /** The drive being copied over, how much of it is here and how big it is. */
    val drive: String = "",
    val have: Long = 0,
    val size: Long = 0,
    val bytesPerS: Int = 0,
    /** It is still being recorded: this is what there is of it so far. */
    val recording: Boolean = false,
    /** CANary is still packing drives; there is nothing to copy until it is done with one. */
    val packing: Int = 0,
    val car: String = "",
    val driving: Boolean = false,
    /** Why CANary stays awake, in its words; empty when it is about to sleep. */
    val awake: String = "",
    /** False when someone switched "Upload recorded drives" off on CANary: it keeps them to itself. */
    val shares: Boolean = true,
)

/**
 * Copies everything CANary has for Glovebox to the phone while the two are connected (CANary 0.8 and later):
 * the check-in, the vehicle profile once, and the drives, newest first, in small pieces it can go on from after
 * any drop. A drive that is still being recorded is copied as it grows, so nearly all of it is on the phone by
 * the time the engine stops. It then tells CANary which drives the phone holds and which ones Glovebox has.
 *
 * It never talks to the internet: [Deliverer] takes it from there, whenever there is any.
 *
 * Plain Kotlin, no Android. The same in the iPhone app (`Courier.swift`); change both together.
 */
class Courier(
    private val store: CourierStore,
    private val session: LinkSession,
    /** What CANary calls this phone in its lists. */
    private val me: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Room on the phone, so a full one is left alone. */
    private val room: () -> Long = { Long.MAX_VALUE },
    /** Something new is on the phone: there may be something to deliver. */
    private val arrived: () -> Unit = {},
) {
    companion object {
        private const val SMALLEST = 2 * 1024
        private const val LARGEST = 32 * 1024
        /** What a piece should take: short enough that whoever is looking at CANary's pages hardly notices. */
        private const val PIECE_MS = 900
        private const val CHECKIN_EVERY = 10 * 60_000L
        /** Another phone said it holds a drive: it has this long to deliver it before this one collects it too. */
        private const val OTHERS_HAVE_S = 24 * 3600L
        private const val ROOM_WANTED = 200L * 1024 * 1024
    }

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _state = MutableStateFlow(Collecting())
    val state: StateFlow<Collecting> = _state.asStateFlow()
    private var piece = 8 * 1024
    private var checkedInAt = 0L
    private var checkedInRev = -1L
    private var wasDriving = false
    @Volatile private var closed = false

    /** The device said something changed, a drive was delivered, or the person asked. */
    fun poke() { wake.trySend(Unit) }

    /** Copies until the connection ends. */
    suspend fun run() {
        var silent = 0
        while (!closed) {
            val r = session.api("GET", "/api/outbox")
            val box = if (r.status == 200) Outbox.parse(String(r.body, Charsets.UTF_8)) else null
            if (box == null) {
                if (r.status == 503 || ++silent > 5) return
                delay(1500)
                continue
            }
            silent = 0
            val c = store.listed(box)
            setClock(box)
            tell(box)
            checkIn(box)
            profile(box)
            val next = next(box, store.get(c.device) ?: c)
            _state.value = Collecting(packing = box.drives.count { it.state == "packing" }, car = box.car, driving = box.driving,
                awake = if (box.canSleep) "" else box.awakeBecause, shares = box.share)
            if (next == null) {
                // the device speaks up when something changes; the wait is for the case it can't
                withTimeoutOrNull(if (box.driving || box.drives.any { it.state == "packing" }) 15_000 else 30_000) { wake.receive() }
                continue
            }
            if (!copy(box, next)) return
        }
    }

    fun close() { closed = true; poke() }

    /** The drive to copy next: whole ones first, newest first; then what there is of the ones still growing. */
    private fun next(box: Outbox, c: Carried): Listed? {
        if (room() < ROOM_WANTED) {
            Trace.log("courier") { "the phone is nearly full: nothing is collected" }
            return null
        }
        val mine = c.drives.associateBy { it.id }
        val open = box.drives.filter { l ->
            mine[l.id]?.stage == Stage.COLLECTING && !l.uploading && (l.heldBy.isBlank() || l.heldBy == me || box.time - l.heldAt > OTHERS_HAVE_S) &&
                (l.copyingBy.isBlank() || l.copyingBy == me) // another phone in the car is at it: take a different one
        }
        return open.firstOrNull { it.final } ?: open.firstOrNull { it.size - store.have(box.device, it.id) >= 4096 }
    }

    /** Copies what there is of a drive. False when the connection is gone. */
    private suspend fun copy(box: Outbox, l: Listed): Boolean {
        var have = store.have(box.device, l.id)
        if (have > l.size) { // packed again and shorter for now: what is here is still right, more will come
            if (l.final) store.startOver(box.device, l.id, "it changed on CANary") else return true
            have = 0
        }
        val began = clock()
        val from0 = have
        var stuck = 0
        while (have < l.size && !closed) {
            val t0 = clock()
            val r = session.api("GET", "/api/outbox/file", "id=${l.id}&from=$have&max=$piece&by=${java.net.URLEncoder.encode(me, "UTF-8")}")
            if (r.status == 503) return false
            if (r.status != 200 || r.body.isEmpty()) {
                Trace.log("courier") { "${l.id} at $have: ${r.status}" }
                if (r.status == 404 || r.status == 410 || ++stuck > 3) return true // look at the list again
                piece = (piece / 2).coerceAtLeast(SMALLEST)
                delay(400)
                continue
            }
            stuck = 0
            val now = store.append(box.device, l.id, have, r.body)
            if (now == have) return true
            have = now
            val took = (clock() - t0).coerceAtLeast(1)
            val speed = (r.body.size * 1000L / took).toInt()
            // aim for pieces of about a second, changing a little at a time
            piece = (speed.toLong() * PIECE_MS / 1000).coerceIn(piece / 2L, piece * 2L).coerceIn(SMALLEST.toLong(), LARGEST.toLong()).toInt()
            _state.value = _state.value.copy(drive = l.id, have = have, size = l.size, bytesPerS = ((have - from0) * 1000 / (clock() - began).coerceAtLeast(1)).toInt(),
                recording = l.state == "recording")
            // a drive that just became ready goes before the rest of an old one
            if (!l.final && wake.tryReceive().isSuccess) { poke(); return true }
        }
        if (l.final && have == l.size) {
            val right = store.finish(box.device, l.id)
            Trace.log("courier") { "${l.id} ${if (right) "is here" else "came over damaged; again from the start"}: ${l.size} B, ${clock() - began} ms for ${have - from0} B" }
            if (right) {
                tellHeld(l.id)
                arrived()
            }
        }
        return true
    }

    // ───────── the rest of what is said ─────────

    /** CANary's clock comes from the phone when it is off: drives are dated by it. */
    private suspend fun setClock(box: Outbox) {
        val now = clock()
        if (kotlin.math.abs(box.time - now / 1000) <= 5) return
        val offset = java.util.TimeZone.getDefault().getOffset(now) / 60_000
        val r = session.api("POST", "/api/time", null, JSONObject().put("unix", clock() / 1000).put("tz_offset_min", offset).toString())
        Trace.log("courier") { "CANary's clock was ${box.time - now / 1000} s off; set (${r.status})" }
    }

    /** Which of its drives are on the phone, and which ones Glovebox has. */
    private suspend fun tell(box: Outbox) {
        val c = store.get(box.device) ?: return
        val mine = c.drives.associateBy { it.id }
        val say = JSONArray()
        val delivered = mutableSetOf<String>()
        for (l in box.drives) {
            val d = mine[l.id] ?: continue
            if (d.stage == Stage.DELIVERED) { say.put(JSONObject().put("id", l.id).put("state", "delivered")); delivered += l.id }
            else if (d.stage == Stage.HERE && l.heldBy != me) say.put(JSONObject().put("id", l.id).put("state", "held"))
        }
        if (say.length() == 0) return
        val r = session.api("POST", "/api/outbox/ack", null, JSONObject().put("by", me).put("drives", say).toString())
        Trace.log("courier") { "told CANary about ${say.length()} drives (${delivered.size} delivered): ${r.status}" }
        if (r.status == 200) store.told(box.device, delivered)
    }

    private suspend fun tellHeld(id: String) {
        session.api("POST", "/api/outbox/ack", null, JSONObject().put("by", me).put("drives", JSONArray().put(JSONObject().put("id", id).put("state", "held"))).toString())
    }

    /** The check-in: at the start, when a drive ends, when something changed, and now and then. */
    private suspend fun checkIn(box: Outbox) {
        val now = clock()
        val ended = wasDriving && !box.driving
        wasDriving = box.driving
        val changed = box.rev != checkedInRev && now - checkedInAt > 60_000 && !box.driving
        if (checkedInAt != 0L && !ended && !changed && now - checkedInAt < CHECKIN_EVERY) return
        val r = session.api("GET", "/api/checkin")
        if (r.status != 200) return
        store.checkin(box.device, String(r.body, Charsets.UTF_8), now / 1000)
        checkedInAt = now
        checkedInRev = box.rev
        arrived()
    }

    /** The vehicle profile, once: Glovebox needs it to make sense of the drives. */
    private suspend fun profile(box: Outbox) {
        if (box.profile.isBlank() || store.hasProfile(box.device, box.profile)) return
        val whole = java.io.ByteArrayOutputStream()
        while (true) {
            val r = session.api("GET", "/api/profile", "offset=${whole.size()}&length=$LARGEST")
            if (r.status != 200) return
            whole.write(r.body)
            val total = Regex("total=(\\d+)").find(r.contentType)?.groupValues?.get(1)?.toLongOrNull() ?: whole.size().toLong()
            if (r.body.isEmpty() || whole.size() >= total) break
        }
        val right = store.profile(box.device, box.profile, whole.toByteArray())
        Trace.log("courier") { "profile ${box.profile}: ${whole.size()} B ${if (right) "kept" else "does not match its hash"}" }
        if (right) arrived()
    }
}
