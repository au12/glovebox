package com.au12.glovebox.data

import android.content.Context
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
    /** The shared list of service names description fields suggest (Settings > Records > Service types; 0.9). */
    val serviceNames: List<String> = emptyList(),
) {
    fun vehicle(id: Int): GVehicle? = vehicles.firstOrNull { it.id == id }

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
