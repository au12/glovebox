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
    val serverVersion: String = "",
    val vehicles: List<GVehicle> = emptyList(),
) {
    fun vehicle(id: Int): GVehicle? = vehicles.firstOrNull { it.id == id }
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
    /** Safety recalls for the model and year (NHTSA), from Glovebox's last monthly check. */
    val recalls: List<GRecall> = emptyList(),
) {
    val name: String get() = listOf(if (year > 0) year.toString() else "", make, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Vehicle $id" }
    /** Past due, very urgent and urgent reminders: what the garage shows first. */
    val pressing: List<GDue> get() = due.filter { it.urgency != Urgency.NotUrgent }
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
)

data class GFile(val name: String, val url: String) {
    /** Where the downloaded copy lives on the phone. */
    fun cacheName(): String = url.substringAfterLast('/').filter { it.isLetterOrDigit() || it in "._-" }.ifBlank { "file" }
}

data class GRecall(val campaign: String, val component: String, val summary: String, val remedy: String, val date: String, val parkIt: Boolean)

data class GFillUp(val tripId: String, val date: String, val odometer: Int?, val from: Int, val to: Int)

data class GCanaryDevice(val id: String, val name: String, val linkCode: String?, val firmware: String)

data class GNote(val id: Int, val title: String, val text: String, val pinned: Boolean, val files: List<GFile>)

data class GDocument(val kind: String, val recordId: Int, val date: String, val odometer: Int, val description: String, val files: List<GFile>)

object GarageParser {
    fun parse(text: String): GarageData {
        val root = JSONObject(text)
        val server = root.optJSONObject("server") ?: JSONObject()
        val vehicles = root.optJSONArray("vehicles") ?: JSONArray()
        return GarageData(
            version = root.optString("version"),
            canaryOnServer = server.optBoolean("canary"),
            serverVersion = server.optString("glovebox"),
            vehicles = (0 until vehicles.length()).map { vehicle(vehicles.getJSONObject(it)) },
        )
    }

    private fun vehicle(o: JSONObject) = GVehicle(
        id = o.optInt("id"),
        year = o.optInt("year"),
        make = o.optString("make"),
        model = o.optString("model"),
        plate = o.optString("plate"),
        image = o.optString("image").takeIf { it.isNotBlank() && it != "null" },
        odometer = o.optInt("odometer"),
        odometerUnit = o.optString("odometerUnit", "mi"),
        usesHours = o.optBoolean("usesHours"),
        canEdit = o.optBoolean("canEdit"),
        canary = o.optBoolean("canary"),
        canaryDevice = o.optJSONObject("canaryDevice")?.let { d ->
            GCanaryDevice(d.optString("id"), d.optString("name"),
                d.optString("linkCode").takeIf { !d.isNull("linkCode") && it.length == 6 && it.all(Char::isDigit) }, d.optString("firmware"))
        },
        due = list(o.optJSONArray("due")) { d ->
            GDue(
                id = d.optInt("id"),
                description = d.optString("description"),
                urgency = Urgency.of(d.optString("urgency")),
                dueDate = d.optString("dueDate").takeIf { !d.isNull("dueDate") && it.isNotBlank() },
                dueOdometer = if (d.isNull("dueOdometer") || !d.has("dueOdometer")) null else d.optInt("dueOdometer"),
                dueDays = d.optInt("dueDays"),
                dueDistance = d.optInt("dueDistance"),
                notes = d.optString("notes"),
            )
        },
        notes = list(o.optJSONArray("notes")) { n ->
            GNote(n.optInt("id"), n.optString("title"), n.optString("text"), n.optBoolean("pinned"), files(n.optJSONArray("files")))
        },
        documents = list(o.optJSONArray("documents")) { d ->
            GDocument(d.optString("kind"), d.optInt("recordId"), d.optString("date"), d.optInt("odometer"), d.optString("description"), files(d.optJSONArray("files")))
        },
        recalls = list(o.optJSONArray("recalls")) { r ->
            GRecall(r.optString("campaign"), r.optString("component"), r.optString("summary"), r.optString("remedy"), r.optString("date"), r.optBoolean("parkIt"))
        },
        fillUps = list(o.optJSONArray("fillUps")) { f ->
            GFillUp(f.optString("tripId"), f.optString("date"), if (f.isNull("odometer") || !f.has("odometer")) null else f.optInt("odometer"),
                f.optDouble("from").toInt(), f.optDouble("to").toInt())
        },
    )

    private fun files(a: JSONArray?) = list(a) { GFile(it.optString("name"), it.optString("url")) }.filter { it.url.startsWith("/") }

    private fun <T> list(a: JSONArray?, map: (JSONObject) -> T): List<T> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(map) }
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
