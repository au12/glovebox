package com.au12.glovebox.data

import android.content.Context
import com.au12.glovebox.canary.LinkCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the server's /api/app/sync returns, kept on the phone for offline use. */
data class GarageData(
    val version: String = "",
    val canaryOnServer: Boolean = false,
    /** The server asks for a login, so a CANary device needs an API key to send it anything. */
    val serverAuth: Boolean = false,
    val serverVersion: String = "",
    /** The server's language tag and currency sign, for writing money the way the web pages do. */
    val locale: String = "",
    val currency: String = "",
    val account: GAccount = GAccount(),
    val vehicles: List<GVehicle> = emptyList(),
    /** The server works out which car something from CANary is for by the VIN it read (0.14). */
    val canaryByVin: Boolean = false,
    /** Cars CANary found that aren't in the garage yet: the app offers to add them (0.14). */
    val newCars: List<GNewCar> = emptyList(),
    /** Every CANary this account may manage, with the car it is in and those it was in (0.14). */
    val canaries: List<GCanaryHome> = emptyList(),
    /** Whose the phones are that CANary talks to: a phone's name towards CANary, and its driver's (0.14). */
    val canaryPhones: Map<String, String> = emptyMap(),
    /** The shared list of service names description fields suggest (Settings > Records > Service types; 0.9). */
    val serviceNames: List<String> = emptyList(),
) {
    fun vehicle(id: Int): GVehicle? = vehicles.firstOrNull { it.id == id }

    /** The car with this VIN. */
    fun byVin(vin: String): GVehicle? = if (vin.length != 17) null else vehicles.firstOrNull { it.vin.equals(vin, true) }

    /**
     * Whose odometer the dongle on this phone reads: the car with the VIN its car said, else [mine], the one it belongs
     * to. -1 when that can't be right: the VIN isn't that car's and nobody's here, or ("?") its car says none although
     * the one before did.
     */
    fun carOf(vin: String, mine: Int): Int = when {
        vin == "?" -> -1
        vin.length != 17 -> mine
        else -> byVin(vin)?.id ?: if (vehicle(mine)?.vin?.length == 17) -1 else mine
    }

    /** Where a CANary is, as Glovebox knows it: over Wi-Fi or through another phone it may have heard from it since. */
    fun canary(device: String): GCanaryHome? = if (device.isBlank()) null else canaries.firstOrNull { it.device == device }

    /**
     * The pairing code Glovebox has for a CANary: by its own id once that is known, else by what it calls itself over
     * Bluetooth ("CANary-0a7b", the end of its id). One that Glovebox doesn't know gets none, since another one's code
     * is only a wrong one. A name that says nothing leaves this phone's car's, or the only one there is.
     */
    fun codeFor(device: String, name: String, mine: Int): String? {
        val known = (canaries.map { it.device to it.linkCode } + vehicles.mapNotNull { v -> v.canaryDevice?.takeIf { !it.onPhone }?.let { it.id to it.linkCode } }).filter { it.first.isNotBlank() && it.second != null }.distinctBy { it.first }
        if (device.isNotBlank()) return known.firstOrNull { it.first == device }?.second
        val end = Regex("^CANary-([0-9A-Za-z]{4})$", RegexOption.IGNORE_CASE).find(name.trim())?.groupValues?.get(1)
        if (end != null) return known.filter { it.first.endsWith(end, true) }.map { it.second }.singleOrNull()
        return vehicle(mine)?.canaryDevice?.linkCode ?: known.map { it.second }.singleOrNull()
    }

    /** Whoever has CANary, for a sentence: "Sarah" when Glovebox knows whose phone it is, else "Another phone (iPhone)". */
    fun phoneWithCanary(phone: String): String = canaryPhones[phone]?.ifBlank { null } ?: LinkCodec.shownPhone(phone).let { if (it == "another phone") "Another phone" else "Another phone ($it)" }

    /** A server older than Glovebox 0.7 doesn't say who is signed in; its cars have no figures, photos or history. */
    val full: Boolean get() = account.known

    /** Every car's pressing items in one list, soonest first: the garage's "Needs attention". */
    fun attention(limit: Int = 6): List<Pair<GVehicle, GDue>> =
        vehicles.flatMap { v -> v.rows.filter { it.status != DueStatus.OK }.map { v to it } }
            .sortedWith(compareBy({ it.second.sortKey }, { it.second.description }))
            .take(limit)
}

/** Who the phone is signed in as, and what its token may do. */
data class GAccount(
    val known: Boolean = false,
    val name: String = "",
    val permissions: Set<String> = setOf("View", "Edit"),
    /** The record kinds switched on in Settings > Vehicles on the web. Empty on a new server: then the app shows them all. */
    val sections: List<String> = emptyList(),
    val hideCosts: Boolean = false,
    /** Signed in as the owner account: may switch CANary on for the server from the phone. */
    val owner: Boolean = false,
    /** An admin (or the owner): manages people, phones and keys on the web's Admin page. */
    val admin: Boolean = false,
) {
    val canDelete: Boolean get() = "Delete" in permissions
    val canEdit: Boolean get() = "Edit" in permissions
}

data class GVehicle(
    val id: Int,
    val year: Int,
    val make: String,
    val model: String,
    val plate: String,
    val image: String?,
    val odometer: Int,
    val odometerUnit: String,
    val usesHours: Boolean,
    val canEdit: Boolean,
    val canary: Boolean,
    /** The car's CANary device, with its Bluetooth pairing code (only for people who can edit the car). */
    val canaryDevice: GCanaryDevice? = null,
    val due: List<GDue>,
    val notes: List<GNote>,
    val documents: List<GDocument>,
    /** Fill-ups CANary noticed that have no fuel record yet: the app offers to add them. */
    val fillUps: List<GFillUp> = emptyList(),
    /** Service resets CANary saw that have no service record yet: the app offers to add them. */
    val serviceResets: List<GServiceReset> = emptyList(),
    /** Safety recalls for the model and year (NHTSA), from Glovebox's last monthly check. */
    val recalls: List<GRecall> = emptyList(),
    /** What the web card shows on the plate: the licence plate, or the field chosen as the identifier. */
    val identifier: String = "",
    val tags: List<String> = emptyList(),
    val electric: Boolean = false,
    val canDelete: Boolean = false,
    /** The day of the last odometer reading (yyyy-MM-dd). */
    val odometerDate: String? = null,
    /** How far the car goes in a day lately; 0 when there isn't enough history to say. */
    val dailyDistance: Double = 0.0,
    val history: List<GHistory> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
    val stats: GStats = GStats(),
    /** What was logged on this car lately, most recent first: what its description fields suggest first (0.9). */
    val recentDescriptions: List<String> = emptyList(),
    /** Empty when it isn't known (or the server is older than 0.14). */
    val vin: String = "",
) {
    /** What's due as the web overview lists it: a service goal's lines folded into their job's row (Goals.nest). */
    val rows: List<GDue> get() = Goals.nest(due)
    val name: String get() = listOf(if (year > 0) year.toString() else "", make, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Vehicle $id" }
    val title: String get() = listOf(make, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Vehicle $id" }
    val unit: String get() = if (usesHours) "h" else odometerUnit.ifBlank { "mi" }
    val plateText: String get() = identifier.ifBlank { plate }
    /** Past due, very urgent and urgent reminders. */
    val pressing: List<GDue> get() = due.filter { it.urgency != Urgency.NotUrgent }
    fun count(kind: String): Int = counts[kind] ?: 0
    val documentCount: Int get() = documents.sumOf { it.files.size } + notes.sumOf { it.files.size }
}

enum class Urgency { NotUrgent, Urgent, VeryUrgent, PastDue;
    companion object { fun of(s: String) = entries.firstOrNull { it.name.equals(s, true) } ?: NotUrgent }
}

data class GDue(
    val id: Int,
    val description: String,
    val urgency: Urgency,
    val dueDate: String?,
    val dueOdometer: Int?,
    val dueDays: Int,
    val dueDistance: Int,
    val notes: String,
    /** The colour the web page gives it: overdue, urgent, soon, info (inside its heads-up window) or ok. */
    val status: DueStatus = DueStatus.of(urgency),
    /** Roughly how many days until it is due, with distance counted at the car's own pace. */
    val estimatedDays: Int? = null,
    /** How much of its interval is used up (0..1), for reminders that repeat. */
    val progress: Double? = null,
    val headsUpMark: Double? = null,
    val headsUpDistance: Int = 0,
    val headsUpDays: Int = 0,
    val recurring: Boolean = false,
    val muted: Boolean = false,
    val tags: List<String> = emptyList(),
    /** The service goal this reminder belongs to (0.9), as its job (no [goalParentId]) or one of its lines. */
    val goalId: String? = null,
    /** "service" or "inspection". */
    val goalKind: String = "",
    /** For a line: the job's reminder id. */
    val goalParentId: Int? = null,
    /** For a line shown on its own row: the job's name. */
    val goalName: String = "",
    /** For a job, after [Goals.nest]: every line, with whether it is due with the job and folded into its row. */
    val goalLines: List<GoalLine> = emptyList(),
) {
    val isGoalParent: Boolean get() = goalId != null && goalParentId == null
    val isGoalLine: Boolean get() = goalId != null && goalParentId != null
    /** The lines folded into this job's row. */
    val nestedLines: List<GDue> get() = goalLines.filter { it.nested }.map { it.due }
    val hasDate: Boolean get() = dueDate != null
    val hasOdometer: Boolean get() = dueOdometer != null
    /** Lower is sooner: the same order as the web garage. */
    val sortKey: Double get() = status.rank * 1_000_000.0 + (estimatedDays ?: 99_999)
}

/** One line of a service goal, as its job's row and checklist show it. */
data class GoalLine(val due: GDue, val dueWith: Boolean, val nested: Boolean)

data class GFile(val name: String, val url: String, val kind: String = "") {
    /** A web link rather than a file kept on the Glovebox server. */
    val isLink: Boolean get() = url.startsWith("http://") || url.startsWith("https://")
    /** Where the downloaded copy lives on the phone. */
    fun cacheName(): String = DocumentNames.cacheName(url)
    /** image, pdf, video, audio, text, markdown, csv, link or other: what opens it. */
    val type: String get() = if (isLink) "link" else kind.ifBlank { DocumentNames.kindOf(url) }
    /** The name to show and to save it under, always with the file's real ending. */
    val title: String get() = DocumentNames.displayName(name, url)
}

data class GRecall(val campaign: String, val component: String, val summary: String, val remedy: String, val date: String, val parkIt: Boolean)

/** A service reset on the dash that CANary saw (Volkswagen's oil wear counter back to 0) with no service record yet. */
data class GServiceReset(val tripId: String, val date: String, val odometer: Int?, val item: String, val name: String, val description: String)

data class GFillUp(val tripId: String, val date: String, val odometer: Int?, val from: Int, val to: Int,
                   /** the engine computer's count of the fuel used since the fill-up before, in the person's volume unit */
                   val estFuel: Double? = null, val estFuelUnit: String = "")

/** The car's CANary device as Glovebox knows it. [seenAt]: unix seconds of its last check-in (0 from a server before 0.8). */
/** [odometer] is the last reading CANary wrote to the car (the car's unit), at [odometerAt] (unix seconds); 0 for none yet. */
data class GCanaryDevice(
    val id: String, val name: String, val linkCode: String?, val firmware: String, val seenAt: Long = 0, val vin: String = "",
    val odometer: Int = 0, val odometerAt: Long = 0, val recordsOdometer: Boolean = true,
) {
    /** CANary's engine in a phone app, reading the car through an OBD dongle: not a device in the car. */
    val onPhone: Boolean get() = id.startsWith("phone-") || id.startsWith("iphone-")
}

/** A car CANary is in, or was in, that isn't in the garage yet. [near]: a car of yours whose VIN is a character or two off. */
data class GNewCar(
    val id: Int, val vin: String, val name: String, val year: Int, val make: String, val model: String, val fuelType: String, val details: String,
    val device: String, val deviceName: String, val drives: Int, val seenAt: Long, val nearId: Int = 0, val nearName: String = "",
) {
    val title: String get() = name.ifBlank { if (vin.isBlank()) "A car that gives no VIN" else "A car whose maker isn't known" }
}

/** A CANary and the cars it has been in, newest first. */
data class GCanaryHome(
    val device: String, val name: String, val firmware: String, val vehicleId: Int, val newCar: Int, val vin: String, val seenAt: Long, val unsure: Boolean, val stays: List<GStay>,
    /** Its Bluetooth pairing code. */
    val linkCode: String? = null,
)

/** [to] 0: it is there now. [how]: "vin", "person", "setup", "guess", "only", "new"… */
data class GStay(val vehicleId: Int, val car: String, val from: Long, val to: Long, val how: String, val by: String) {
    /** How that was known, for people. */
    val said: String get() = when (how) {
        "vin" -> "by its VIN"
        "person" -> if (by.isBlank()) "put there by hand" else "put there by $by"
        "setup" -> "set up for it"
        "guess" -> "the only car it could be"
        "only" -> "the only car there was"
        "new" -> if (vehicleId > 0) "found there by its VIN" else "not in the garage"
        else -> if (by.isBlank()) "" else "put there by $by"
    }
}

data class GNote(val id: Int, val title: String, val text: String, val pinned: Boolean, val files: List<GFile>, val tags: List<String> = emptyList())

data class GDocument(val kind: String, val recordId: Int, val date: String, val odometer: Int, val description: String, val files: List<GFile>)

/** A line of the car's recent history: a service, repair or upgrade. */
data class GHistory(val kind: String, val id: Int, val date: String, val odometer: Int, val description: String, val cost: Double?, val files: Int)

/** The web overview's "At a glance". */
data class GStats(
    val fuelEconomy: String = "",
    val fuelEconomyUnit: String = "",
    val lastFuelDate: String? = null,
    val openPlans: Int = 0,
    val costThisYear: Double? = null,
    val costTotal: Double? = null,
    val costPerDistance: Double? = null,
)

object GarageParser {
    fun parse(text: String): GarageData {
        val root = JSONObject(text)
        val server = root.obj("server")
        val account = root.optJSONObject("account")
        val vehicles = root.optJSONArray("vehicles") ?: JSONArray()
        return GarageData(
            version = root.str("version"),
            canaryOnServer = server.bool("canary"),
            serverAuth = server.bool("auth"),
            serverVersion = server.str("glovebox"),
            locale = server.str("locale"),
            currency = server.str("currency"),
            account = if (account == null) GAccount() else GAccount(
                known = true,
                name = account.str("name"),
                permissions = account.strings("permissions").toSet(),
                sections = account.strings("sections"),
                hideCosts = account.bool("hideCosts"),
                owner = account.bool("owner"),
                admin = account.bool("admin"),
            ),
            vehicles = (0 until vehicles.length()).mapNotNull { vehicles.optJSONObject(it) }.map(::vehicle).distinctBy { it.id },
            canaryByVin = server.bool("canaryByVin"),
            newCars = root.objects("newCars").map { c ->
                val near = c.obj("near")
                GNewCar(c.int("id"), c.str("vin"), c.str("name"), c.int("year"), c.str("make"), c.str("model"), c.str("fuelType"), c.str("details"), c.str("device"), c.str("deviceName"),
                    c.int("drives").coerceAtLeast(0), c.optLong("seenAt", 0).coerceAtLeast(0), near.int("id"), near.str("name"))
            }.filter { it.id > 0 }.distinctBy { it.id },
            canaries = root.objects("canaries").map { c ->
                GCanaryHome(c.str("device"), c.str("name"), c.str("firmware"), c.int("vehicleId"), c.int("newCar"), c.str("vin"), c.optLong("seenAt", 0).coerceAtLeast(0), c.bool("unsure"),
                    c.objects("stays").map { s -> GStay(s.int("vehicleId"), s.str("car"), s.optLong("from", 0), s.optLong("to", 0), s.str("how"), s.str("by")) },
                    c.str("linkCode").takeIf { it.length == 6 && it.all(Char::isDigit) })
            }.filter { it.device.isNotBlank() }.distinctBy { it.device },
            canaryPhones = root.objects("canaryPhones").associate { it.str("phone") to it.str("driver") }.filterKeys { it.isNotBlank() },
            serviceNames = root.strings("serviceNames").map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.distinctBy { it.lowercase() },
        )
    }

    private fun vehicle(o: JSONObject): GVehicle {
        val stats = o.obj("stats")
        val counts = o.obj("counts")
        return GVehicle(
            id = o.int("id"),
            year = o.int("year"),
            make = o.str("make"),
            model = o.str("model"),
            plate = o.str("plate"),
            vin = o.str("vin"),
            image = o.str("image").takeIf { it.startsWith("/") && !it.startsWith("//") },
            odometer = o.int("odometer").coerceAtLeast(0),
            odometerUnit = o.str("odometerUnit").ifBlank { "mi" },
            usesHours = o.bool("usesHours"),
            canEdit = o.bool("canEdit"),
            canary = o.bool("canary"),
            canaryDevice = o.optJSONObject("canaryDevice")?.let { d ->
                GCanaryDevice(d.str("id"), d.str("name"), d.str("linkCode").takeIf { it.length == 6 && it.all(Char::isDigit) }, d.str("firmware"),
                    d.optLong("seenAt", 0).coerceAtLeast(0), d.str("vin"),
                    d.optInt("odometer", 0).coerceAtLeast(0), d.optLong("odometerAt", 0).coerceAtLeast(0), d.optBoolean("recordsOdometer", true))
            },
            due = o.objects("due").map(::due).distinctBy { it.id },
            notes = o.objects("notes").map { n ->
                GNote(n.int("id"), n.str("title"), n.str("text"), n.bool("pinned"), files(n), n.strings("tags"))
            }.distinctBy { it.id },
            documents = o.objects("documents").map { d ->
                GDocument(d.str("kind"), d.int("recordId"), d.str("date"), d.int("odometer"), d.str("description"), files(d))
            }.filter { it.files.isNotEmpty() }.distinctBy { it.kind to it.recordId },
            recalls = o.objects("recalls").map { r ->
                GRecall(r.str("campaign"), r.str("component"), r.str("summary"), r.str("remedy"), r.str("date"), r.bool("parkIt"))
            }.distinctBy { it.campaign },
            fillUps = o.objects("fillUps").map { f ->
                GFillUp(f.str("tripId"), f.str("date"), f.intOrNull("odometer"), f.int("from"), f.int("to"),
                    f.dblOrNull("estFuel")?.takeIf { it > 0 && it < 1000 }, f.str("estFuelUnit"))
            }.distinctBy { it.tripId },
            serviceResets = o.objects("serviceResets").map { r ->
                GServiceReset(r.str("tripId"), r.str("date"), r.intOrNull("odometer"), r.str("item"), r.str("name"), r.str("description"))
            }.distinctBy { it.tripId + it.item },
            identifier = o.str("identifier"),
            tags = o.strings("tags"),
            electric = o.bool("electric"),
            canDelete = o.bool("canDelete"),
            odometerDate = o.str("odometerDate").takeIf { it.isNotBlank() },
            dailyDistance = o.dbl("dailyDistance").coerceIn(0.0, 100_000.0),
            history = o.objects("history").map { h ->
                GHistory(h.str("kind"), h.int("id"), h.str("date"), h.int("odometer"), h.str("description"), h.dblOrNull("cost"), h.int("files"))
            },
            counts = counts.keys().asSequence().associateWith { counts.int(it).coerceAtLeast(0) },
            recentDescriptions = o.strings("recentDescriptions").map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.distinctBy { it.lowercase() },
            stats = GStats(
                fuelEconomy = stats.str("fuelEconomy"),
                fuelEconomyUnit = stats.str("fuelEconomyUnit"),
                lastFuelDate = stats.str("lastFuelDate").takeIf { it.isNotBlank() },
                openPlans = stats.int("openPlans"),
                costThisYear = stats.dblOrNull("costThisYear"),
                costTotal = stats.dblOrNull("costTotal"),
                costPerDistance = stats.dblOrNull("costPerDistance"),
            ),
        )
    }

    fun due(d: JSONObject): GDue {
        val urgency = Urgency.of(d.str("urgency"))
        return GDue(
            id = d.int("id"),
            description = d.str("description"),
            urgency = urgency,
            dueDate = d.str("dueDate").takeIf { it.isNotBlank() },
            dueOdometer = d.intOrNull("dueOdometer"),
            dueDays = d.int("dueDays"),
            dueDistance = d.int("dueDistance"),
            notes = d.str("notes"),
            status = DueStatus.parse(d.str("status")) ?: DueStatus.of(urgency),
            estimatedDays = d.intOrNull("estimatedDays"),
            progress = d.dblOrNull("progress")?.coerceIn(0.0, 1.0),
            headsUpMark = d.dblOrNull("headsUpMark")?.coerceIn(0.0, 1.0),
            headsUpDistance = d.int("headsUpDistance").coerceAtLeast(0),
            headsUpDays = d.int("headsUpDays").coerceAtLeast(0),
            recurring = d.bool("recurring") || d.bool("isRecurring"),
            muted = d.bool("muted"),
            tags = d.strings("tags"),
            goalId = d.str("goalId").takeIf { it.isNotBlank() },
            goalKind = d.str("goalKind"),
            goalParentId = d.intOrNull("goalParentId")?.takeIf { it > 0 },
        )
    }

    fun files(o: JSONObject): List<GFile> = o.objects("files").map { GFile(it.str("name"), it.str("url"), it.str("kind")) }
        .filter { (it.url.startsWith("/") && !it.url.startsWith("//")) || it.isLink }
        .distinctBy { it.url }
}

/** The garage as last synced, on disk and in memory. */
class Garage private constructor(context: Context) {
    private val file = File(context.filesDir, "garage.json")
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<GarageData> = _flow.asStateFlow()
    val current: GarageData get() = _flow.value

    /** When the last successful sync finished (ms), and why the last one failed, if it did. */
    val lastSync = MutableStateFlow(file.takeIf { it.exists() }?.lastModified() ?: 0L)
    val lastError = MutableStateFlow<String?>(null)

    private fun load(): GarageData = runCatching { GarageParser.parse(file.readText()) }.getOrDefault(GarageData())

    fun store(text: String) {
        val parsed = GarageParser.parse(text)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
        _flow.value = parsed
        lastSync.value = System.currentTimeMillis()
        lastError.value = null
    }

    /** Shows a VIN that was just saved without waiting for the next sync. */
    fun setVin(vehicleId: Int, vin: String) = runCatching {
        val root = JSONObject(file.readText())
        root.objects("vehicles").firstOrNull { it.int("id") == vehicleId }?.put("vin", vin)
        root.put("version", "") // the next sync brings the server's own
        val at = lastSync.value
        store(root.toString())
        lastSync.value = at
    }

    /** The same for the name of whoever drives with a phone. */
    fun setDriver(phone: String, driver: String) = runCatching {
        val root = JSONObject(file.readText())
        root.objects("canaryPhones").firstOrNull { it.str("phone") == phone }?.put("driver", driver)
        root.put("version", "")
        val at = lastSync.value
        store(root.toString())
        lastSync.value = at
    }

    fun touched() {
        file.setLastModified(System.currentTimeMillis())
        lastSync.value = System.currentTimeMillis()
        lastError.value = null
    }

    fun clear() {
        file.delete()
        _flow.value = GarageData()
        lastSync.value = 0
    }

    companion object {
        @Volatile private var instance: Garage? = null
        fun get(context: Context): Garage = instance ?: synchronized(this) {
            instance ?: Garage(context.applicationContext).also { instance = it }
        }
    }
}
