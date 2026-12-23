package com.au12.glovebox.canary

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** Where a drive stands on its way from CANary to Glovebox. */
enum class Stage {
    /** Part of it is on the phone (or nothing yet). */
    COLLECTING,
    /** All of it is on the phone, checked, and waits to be delivered. */
    HERE,
    /** Glovebox has it. */
    DELIVERED,
}

/** A drive on its way, as the phone knows it. */
data class Drive(
    val id: String,
    val start: Long = 0,
    val durationS: Long = 0,
    val km: Double = 0.0,
    /** The recording's own size and checksum: what the server checks the packed drive against. */
    val raw: Long = 0,
    val rawCrc: String = "",
    /** "cnz" for a packed drive, empty for one that goes as it was recorded. */
    val enc: String = "",
    /** What travels: its size and checksum. The size grows while the drive is being recorded or packed. */
    val size: Long = 0,
    val crc: String = "",
    val stage: Stage = Stage.COLLECTING,
    /** How much of it is on the phone, and on the server. */
    val have: Long = 0,
    val sent: Long = 0,
    /** Being recorded right now. */
    val recording: Boolean = false,
    /** CANary knows it was delivered, so it can let go of its copy. */
    val told: Boolean = false,
    val collectedAt: Long = 0,
    val deliveredAt: Long = 0,
    val tries: Int = 0,
    val retryAt: Long = 0,
    val error: String = "",
    /** The VIN of the car it was recorded in, empty when that car gave none. Null: a CANary from before 0.10 doesn't say. */
    val vin: String? = null,
    /** Recorded after CANary had been unplugged, in a car that gives no VIN although the one before did. */
    val unsure: Boolean = false,
    /** The car in Glovebox it went to, by its name. */
    val wentTo: String = "",
) {
    /** What the server is told about the car: its VIN, "-" for one that gives none, "?" when nobody can say. Null: nothing. */
    val car: String? get() = when { vin == null -> null; vin.isNotEmpty() -> vin; unsure -> "?"; else -> "-" }
}

/** A CANary this phone collects from. */
data class Carried(
    val device: String,
    val name: String = "",
    val vin: String = "",
    val firmware: String = "",
    /** The car in Glovebox its drives belong to; 0 while that isn't known. */
    val vehicleId: Int = 0,
    val vehicleName: String = "",
    /** The person picked the car. That stands until CANary reads another VIN. */
    val picked: Boolean = false,
    /** CANary was unplugged and hasn't read a VIN since: it may be in another car than [vehicleId]. */
    val unsure: Boolean = false,
    /** A car that isn't in the garage yet: Glovebox's number for it, and what it makes of its VIN ("2016 BMW 435i"). */
    val newCar: Int = 0,
    val newCarName: String = "",
    /** What the server said last about where this CANary is: "vin", "setup", "not_mine", "not_yours"… Empty: it didn't (before 0.14). */
    val how: String = "",
    val seenAt: Long = 0,
    val checkinAt: Long = 0,
    val checkinDelivered: Boolean = false,
    val checkinDeliveredAt: Long = 0,
    /** The vehicle profile CANary uses, whether the phone has a copy and whether the server needs one. */
    val profile: String = "",
    val profileWanted: Boolean = false,
    /** Drives on CANary beyond the ones its last list had room for. */
    val more: Int = 0,
    /** CANary's own uploads are set up for this address and car (so Wi-Fi at home works too). */
    val setUpFor: String = "",
    /** Newest first. */
    val drives: List<Drive> = emptyList(),
    /** Its last starts as the phone met them: which start it was (CANary counts them), and when (ms). */
    val starts: List<Pair<Int, Long>> = emptyList(),
) {
    /**
     * How often CANary has restarted in a row, each time within two minutes of the time before: a device that cannot
     * stay up. A start for every drive is no such row. 0 once the last one is [forgetMs] ago.
     */
    fun restarts(now: Long, forgetMs: Long): Int {
        val last = starts.lastOrNull() ?: return 0
        if (now - last.second > forgetMs) return 0
        var first = last
        for (s in starts.asReversed().drop(1)) {
            val n = first.first - s.first
            if (n <= 0 || first.second - s.second > n * 120_000L) break
            first = s
        }
        return last.first - first.first
    }

    val here: Int get() = drives.count { it.stage == Stage.HERE }
    /** Finished drives that are still only on CANary. */
    val waiting: Int get() = drives.count { it.stage == Stage.COLLECTING && !it.recording } + more
}

/** What CANary has, as GET /api/outbox says it. */
data class Listed(
    val id: String, val start: Long, val durationS: Long, val km: Double, val raw: Long, val state: String, val enc: String,
    val size: Long, val final: Boolean, val crc: String, val rawCrc: String, val heldBy: String, val heldAt: Long, val uploading: Boolean, val pct: Int,
    /** A phone that is copying it right now. */
    val copyingBy: String = "",
    /** The car it was recorded in, and whether that isn't certain; null from a CANary before 0.10. */
    val vin: String? = null, val unsure: Boolean = false,
)

data class Outbox(
    val device: String, val firmware: String, val time: Long, val rev: Long, val vin: String, val car: String, val driving: Boolean,
    val canSleep: Boolean, val awakeBecause: String, val wifi: Boolean, val profile: String, val debug: Boolean, val share: Boolean, val drives: List<Listed>,
    /** There are more drives than fit the list; they show up as these go. */
    val more: Int = 0,
    /** Unplugged since it last read a VIN: [vin] is empty until it has read this car's. */
    val unsure: Boolean = false,
) {
    companion object {
        private val ID = Regex("^[0-9A-Za-z][0-9A-Za-z-]{5,47}$")

        fun parse(text: String): Outbox? {
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val list = o.optJSONArray("drives") ?: return null
            return Outbox(
                device = o.optString("device"), firmware = o.optString("fw"), time = o.optLong("time"), rev = o.optLong("rev"), vin = o.optString("vin").trim(),
                car = o.optString("car"), driving = o.optBoolean("driving"), canSleep = o.optBoolean("can_sleep"), awakeBecause = o.optString("awake_because"),
                wifi = o.optBoolean("wifi"), profile = o.optString("profile"), debug = o.optBoolean("debug"), share = o.optBoolean("share", true),
                drives = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { ID.matches(it.optString("id")) }.map { d ->
                    Listed(d.optString("id"), d.optLong("start"), d.optLong("duration_s"), d.optDouble("distance_km", 0.0).takeIf { it.isFinite() } ?: 0.0, d.optLong("raw"),
                        d.optString("state"), d.optString("enc"), d.optLong("size"), d.optBoolean("final"), d.optString("crc").lowercase(), d.optString("rawcrc").lowercase(),
                        d.optString("held_by"), d.optLong("held_at"), d.optBoolean("uploading"), d.optInt("pct"), d.optString("copying_by"),
                        if (d.has("vin")) d.optString("vin").trim() else null, d.optBoolean("unsure"))
                },
                more = o.optInt("more"), unsure = o.optBoolean("unsure"),
            )
        }
    }
}

/**
 * The phone's own copy of what it carries from CANary to Glovebox: drives (whole or in part), the last check-in
 * and the vehicle profile, in plain files that survive the app being closed, the phone restarting and a
 * connection dropping in the middle of a piece. Nothing here needs the car or the internet.
 *
 *   <root>/<device>/index.json      what is known about each drive
 *   <root>/<device>/<drive>.part    what has been collected of one so far
 *   <root>/<device>/<drive>.drive   all of it, its checksum right
 *   <root>/<device>/checkin.json    CANary's last check-in, as it said it
 *   <root>/<device>/profile-<hash>  the vehicle profile it uses
 *
 * Plain Kotlin. The same in the iPhone app (`CourierStore.swift`); change both together.
 */
class CourierStore(private val root: File, private val clock: () -> Long = System::currentTimeMillis) {

    companion object {
        private const val KEEP_DELIVERED = 60
        private const val DEVICE = "[0-9A-Za-z][0-9A-Za-z_-]{2,40}"

        internal fun fnv(bytes: ByteArray): String {
            var h = 2166136261L.toInt()
            for (b in bytes) { h = h xor (b.toInt() and 0xFF); h *= 16777619 }
            return "%08x".format(h)
        }
    }

    private val lock = Any()
    private val known = LinkedHashMap<String, Carried>()
    private val _flow = MutableStateFlow<List<Carried>>(emptyList())
    val flow: StateFlow<List<Carried>> = _flow.asStateFlow()

    init {
        root.listFiles { f -> f.isDirectory }?.forEach { d -> load(d)?.let { known[it.device] = it } }
        _flow.value = known.values.toList()
    }

    fun get(device: String): Carried? = synchronized(lock) { known[device] }
    fun all(): List<Carried> = synchronized(lock) { known.values.toList() }

    private fun dir(device: String) = File(root, device)
    private fun part(device: String, id: String) = File(dir(device), "$id.part")
    fun file(device: String, id: String) = File(dir(device), "$id.drive")
    private fun checkinFile(device: String) = File(dir(device), "checkin.json")
    fun profileFile(device: String, hash: String) = File(dir(device), "profile-$hash")

    /** Changes what is known about a device and keeps it. Returns the new state. */
    private fun change(device: String, block: (Carried) -> Carried): Carried = synchronized(lock) {
        require(Regex(DEVICE).matches(device)) { "not a CANary id" }
        val before = known[device] ?: Carried(device)
        val after = block(before)
        if (after != before || known[device] == null) {
            known[device] = after
            save(after)
            _flow.value = known.values.toList()
        }
        after
    }

    private fun drive(device: String, id: String, block: (Drive) -> Drive) = change(device) { c ->
        c.copy(drives = c.drives.map { if (it.id == id) block(it) else it })
    }

    // ───────── what CANary says ─────────

    /** Takes in the device's list: new drives, sizes that grew, drives it no longer has. */
    fun listed(box: Outbox): Carried = change(box.device) { c ->
        val now = clock()
        val list = box.drives.associateBy { it.id }
        val kept = c.drives.mapNotNull { d ->
            val l = list[d.id]
            when {
                l != null -> d.withList(l)
                box.more > 0 -> d
                d.stage != Stage.COLLECTING -> d.copy(recording = false, told = d.told || d.stage == Stage.DELIVERED)
                else -> { part(c.device, d.id).delete(); null } // it went another way (Wi-Fi, another phone): nothing to collect
            }
        }
        val new = box.drives.filter { l -> c.drives.none { it.id == l.id } }.map { Drive(it.id).withList(it) }
        // newest first, by CANary's own order for what it has; delivered ones it no longer lists follow by date
        val order = box.drives.withIndex().associate { it.value.id to it.index }
        val drives = (kept + new).sortedWith(compareBy<Drive> { order[it.id] ?: Int.MAX_VALUE }.thenByDescending { it.start })
        val delivered = drives.filter { it.stage == Stage.DELIVERED }.drop(KEEP_DELIVERED).filter { it.id !in list }.map { it.id }.toSet()
        // another VIN than before: whatever was known or picked about the car is about the last one
        val moved = box.vin.length == 17 && c.vin.length == 17 && !box.vin.equals(c.vin, true)
        (if (moved) c.copy(vehicleId = 0, vehicleName = "", picked = false, newCar = 0, newCarName = "", how = "") else c).copy(
            vin = box.vin.ifBlank { c.vin }, unsure = box.unsure, firmware = box.firmware, seenAt = now, profile = box.profile.ifBlank { c.profile },
            more = box.more,
            drives = drives.filter { it.id !in delivered },
        )
    }

    private fun Drive.withList(l: Listed): Drive =
        if (stage != Stage.COLLECTING) copy(recording = false, vin = l.vin ?: vin, unsure = l.unsure)
        else copy(start = l.start, durationS = l.durationS, km = l.km, raw = l.raw, rawCrc = l.rawCrc, enc = l.enc, size = l.size, crc = l.crc, recording = l.state == "recording",
            vin = l.vin ?: vin, unsure = l.unsure)

    fun named(device: String, name: String) = change(device) { it.copy(name = name.ifBlank { it.name }) }

    /** CANary said which start this is and how long it has been up. */
    fun started(device: String, boot: Int, uptimeS: Long) = change(device) { c ->
        if (boot <= 0 || c.starts.lastOrNull()?.first == boot) c
        // a lower number: another device's count, or it was reset
        else c.copy(starts = (c.starts.filter { it.first < boot } + (boot to clock() - uptimeS * 1000)).takeLast(8))
    }

    /** Which car in Glovebox this CANary's drives belong to. */
    fun belongsTo(device: String, vehicleId: Int, name: String, picked: Boolean) = change(device) {
        if (it.vehicleId == vehicleId) it.copy(vehicleName = name.ifBlank { it.vehicleName }, picked = it.picked || picked)
        else it.copy(vehicleId = vehicleId, vehicleName = name, picked = picked, checkinDelivered = false, newCar = 0, newCarName = "")
    }

    /** What the server made of the last check-in: the car CANary is in, or one that isn't in the garage yet. */
    fun placed(device: String, vehicleId: Int, name: String, how: String, newCar: Int = 0, newCarName: String = "") = change(device) {
        it.copy(vehicleId = vehicleId, vehicleName = name, how = how, newCar = newCar, newCarName = newCarName, picked = it.picked && it.vehicleId == vehicleId)
    }

    fun setUp(device: String, target: String) = change(device) { it.copy(setUpFor = target) }

    // ───────── collecting ─────────

    /** How much of a drive is on the phone. */
    fun have(device: String, id: String): Long = synchronized(lock) { part(device, id).length() }

    /**
     * Adds what came for a drive at [from]; returns how much there is now. A piece that doesn't fit at the end
     * (the answer to a request made before a drop) changes nothing.
     */
    fun append(device: String, id: String, from: Long, bytes: ByteArray): Long = synchronized(lock) {
        val f = part(device, id)
        val have = f.length()
        if (from == have && bytes.isNotEmpty()) {
            f.parentFile?.mkdirs()
            RandomAccessFile(f, "rw").use { it.seek(from); it.write(bytes) }
        }
        val now = f.length()
        // kept in memory only: the file's length is the truth, and writing the list for every piece would be a lot of writing
        known[device]?.let { c ->
            known[device] = c.copy(drives = c.drives.map { if (it.id == id) it.copy(have = now) else it })
            _flow.value = known.values.toList()
        }
        now
    }

    /** All of a drive has come: true when its checksum is right. Otherwise what came is thrown away and it starts over. */
    fun finish(device: String, id: String): Boolean = synchronized(lock) {
        val d = known[device]?.drives?.firstOrNull { it.id == id } ?: return false
        val f = part(device, id)
        val right = f.length() == d.size && checksum(f) == d.crc.ifBlank { null }
        // a drive that goes as it was recorded has no checksum of its own: its size is all there is to go by
        if (right || (d.enc.isEmpty() && d.crc.isBlank() && f.length() == d.size)) {
            file(device, id).delete()
            if (!f.renameTo(file(device, id))) return false
            drive(device, id) { it.copy(stage = Stage.HERE, have = it.size, collectedAt = clock(), recording = false, tries = 0, retryAt = 0, error = "") }
            true
        } else {
            f.delete()
            drive(device, id) { it.copy(have = 0, tries = it.tries + 1) }
            false
        }
    }

    /** Throws away what there is of a drive, to collect it again. */
    fun startOver(device: String, id: String, why: String) {
        synchronized(lock) { part(device, id).delete(); file(device, id).delete() }
        drive(device, id) { it.copy(stage = Stage.COLLECTING, have = 0, sent = 0, tries = it.tries + 1, error = why) }
    }

    fun checkin(device: String, json: String, at: Long) {
        synchronized(lock) { write(checkinFile(device), json.toByteArray()) }
        change(device) { it.copy(checkinAt = at, checkinDelivered = false) }
    }

    fun checkinText(device: String): String? = synchronized(lock) { checkinFile(device).takeIf { it.exists() }?.readText() }

    fun hasProfile(device: String, hash: String) = hash.isNotBlank() && profileFile(device, hash).exists()

    /** Keeps the vehicle profile if it is the one its [hash] says (FNV-1a over the text, as CANary makes it). */
    fun profile(device: String, hash: String, bytes: ByteArray): Boolean {
        if (fnv(bytes) != hash) return false
        synchronized(lock) {
            dir(device).listFiles { f -> f.name.startsWith("profile-") }?.forEach { it.delete() }
            write(profileFile(device, hash), bytes)
        }
        return true
    }

    // ───────── delivering ─────────

    fun checkinDelivered(device: String, at: Long, haveProfile: Boolean) = change(device) {
        // a newer check-in may have come in while this one was on its way
        it.copy(checkinDelivered = it.checkinAt == at, checkinDeliveredAt = clock(), profileWanted = !haveProfile)
    }

    fun profileDelivered(device: String) = change(device) { it.copy(profileWanted = false) }

    fun sent(device: String, id: String, bytes: Long) = drive(device, id) { it.copy(sent = bytes) }

    fun delivered(device: String, id: String, wentTo: String = "") {
        drive(device, id) { it.copy(stage = Stage.DELIVERED, deliveredAt = clock(), recording = false, error = "", retryAt = 0, wentTo = wentTo) }
        synchronized(lock) { file(device, id).delete(); part(device, id).delete() }
    }

    fun failed(device: String, id: String, why: String, retryInMs: Long) = drive(device, id) { it.copy(tries = it.tries + 1, error = why, retryAt = clock() + retryInMs) }

    /** Not now: someone else is sending it. Nothing is wrong with it, so it isn't a failed try. */
    fun later(device: String, id: String, why: String, inMs: Long) = drive(device, id) { it.copy(error = why, retryAt = clock() + inMs) }

    /** Try everything again now: the person asked, or whatever was in the way is gone. */
    fun retryNow() = all().forEach { c -> change(c.device) { it.copy(drives = it.drives.map { d -> d.copy(retryAt = 0) }) } }

    /** Drives the server already has (they came over Wi-Fi, or through another phone): no need to collect them. */
    fun serverHas(device: String, ids: Set<String>) {
        val c = get(device) ?: return
        c.drives.filter { it.id in ids && it.stage != Stage.DELIVERED }.forEach { delivered(device, it.id) }
    }

    /** CANary was told about these. */
    fun told(device: String, ids: Set<String>) = change(device) { c ->
        c.copy(drives = c.drives.map { if (it.id in ids && it.stage == Stage.DELIVERED) it.copy(told = true) else it })
    }

    fun forget(device: String) {
        synchronized(lock) {
            known.remove(device)
            dir(device).deleteRecursively()
            _flow.value = known.values.toList()
        }
    }

    /** Bytes of drives on the phone. */
    fun bytes(): Long = synchronized(lock) { root.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    // ───────── files ─────────

    private fun write(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun save(c: Carried) {
        val drives = JSONArray()
        c.drives.forEach { d ->
            drives.put(JSONObject().put("id", d.id).put("start", d.start).put("durationS", d.durationS).put("km", d.km).put("raw", d.raw).put("rawCrc", d.rawCrc)
                .put("enc", d.enc).put("size", d.size).put("crc", d.crc).put("stage", d.stage.name).put("sent", d.sent).put("told", d.told)
                .put("collectedAt", d.collectedAt).put("deliveredAt", d.deliveredAt).put("tries", d.tries).put("retryAt", d.retryAt).put("error", d.error)
                .apply { if (d.vin != null) put("vin", d.vin); if (d.unsure) put("unsure", true); if (d.wentTo.isNotEmpty()) put("wentTo", d.wentTo) })
        }
        val o = JSONObject().put("device", c.device).put("name", c.name).put("vin", c.vin).put("firmware", c.firmware).put("vehicleId", c.vehicleId).put("vehicleName", c.vehicleName)
            .put("picked", c.picked).put("seenAt", c.seenAt).put("checkinAt", c.checkinAt).put("checkinDelivered", c.checkinDelivered).put("checkinDeliveredAt", c.checkinDeliveredAt)
            .put("profile", c.profile).put("profileWanted", c.profileWanted).put("more", c.more).put("setUpFor", c.setUpFor).put("drives", drives)
            .put("starts", JSONArray(c.starts.map { (boot, at) -> JSONArray(listOf(boot, at)) }))
            .put("unsure", c.unsure).put("newCar", c.newCar).put("newCarName", c.newCarName).put("how", c.how)
        runCatching { write(File(dir(c.device), "index.json"), o.toString().toByteArray()) }
    }

    private fun load(d: File): Carried? {
        if (!Regex(DEVICE).matches(d.name)) return null
        val o = runCatching { JSONObject(File(d, "index.json").readText()) }.getOrNull() ?: return Carried(d.name)
        val list = o.optJSONArray("drives") ?: JSONArray()
        val drives = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { j ->
            val id = j.optString("id")
            var stage = runCatching { Stage.valueOf(j.optString("stage")) }.getOrDefault(Stage.COLLECTING)
            if (stage == Stage.HERE && !file(d.name, id).exists()) stage = Stage.COLLECTING // cleared by the system, or a restore
            Drive(id, j.optLong("start"), j.optLong("durationS"), j.optDouble("km", 0.0), j.optLong("raw"), j.optString("rawCrc"), j.optString("enc"), j.optLong("size"), j.optString("crc"),
                stage, if (stage == Stage.COLLECTING) part(d.name, id).length() else j.optLong("size"), j.optLong("sent"), false, j.optBoolean("told"),
                j.optLong("collectedAt"), j.optLong("deliveredAt"), j.optInt("tries"), j.optLong("retryAt"), j.optString("error"),
                if (j.has("vin")) j.optString("vin") else null, j.optBoolean("unsure"), j.optString("wentTo"))
        }
        val starts = o.optJSONArray("starts") ?: JSONArray()
        return Carried(d.name, o.optString("name"), o.optString("vin"), o.optString("firmware"), o.optInt("vehicleId"), o.optString("vehicleName"), o.optBoolean("picked"),
            unsure = o.optBoolean("unsure"), newCar = o.optInt("newCar"), newCarName = o.optString("newCarName"), how = o.optString("how"), o.optLong("seenAt"), o.optLong("checkinAt"), o.optBoolean("checkinDelivered"), o.optLong("checkinDeliveredAt"), o.optString("profile"), o.optBoolean("profileWanted"), o.optInt("more"), o.optString("setUpFor"), drives,
            (0 until starts.length()).mapNotNull { starts.optJSONArray(it) }.map { it.optInt(0) to it.optLong(1) })
    }

    private fun checksum(f: File): String {
        val crc = CRC32()
        f.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; crc.update(b, 0, n) } }
        return "%08x".format(crc.value)
    }
}
