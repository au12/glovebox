package com.au12.glovebox.data

import android.content.Context
import com.au12.glovebox.api.GloveboxClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Records added while the phone was offline, with any photos and files attached to them. Each keeps the date
 * it was entered, and goes to the server the next time a sync runs. Nothing is ever dropped silently: a record
 * the server refuses stays here with the reason, for the person to see and discard.
 */
class Outbox private constructor(context: Context) {
    /** A file waiting to go up with its record: the name to give it and where its copy is on the phone. */
    data class Attachment(val name: String, val path: String)

    /**
     * [body] is the record as /api/app takes it. [reminderId] is a repeating reminder to move on once the
     * record is stored ("Log it"); [alsoDone] are more of them: a service goal's lines that were done with it (0.9).
     */
    data class Item(val id: Long, val kind: String, val vehicleId: Int, val body: JSONObject, val error: String?,
                    val attachments: List<Attachment> = emptyList(), val reminderId: Int = 0, val alsoDone: List<Int> = emptyList()) {
        val summary: String get() = when (kind) {
            "fuel" -> "Fuel at ${body.optLong("odometer")}"
            "odometer" -> "Odometer ${body.optLong("odometer")}"
            else -> body.str("description").ifBlank { kind.replaceFirstChar { it.uppercase() } }
        } + if (attachments.isEmpty()) "" else " (${attachments.size} ${if (attachments.size == 1) "file" else "files"})"
    }

    private val file = File(context.filesDir, "outbox.json")
    private val filesDir = File(context.filesDir, "outbox-files")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private fun load(): List<Item> = runCatching { parse(file.readText()) }.getOrDefault(emptyList())

    @Synchronized
    private fun save(list: List<Item>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(write(list))
        tmp.renameTo(file)
        _items.value = list
    }

    /** Where a picked or photographed file is copied so it survives until its record has gone up. */
    fun newAttachmentFile(name: String): File {
        filesDir.mkdirs()
        return File(filesDir, System.currentTimeMillis().toString() + "-" + DocumentNames.cacheName("/x/$name"))
    }

    fun add(kind: String, vehicleId: Int, body: JSONObject, attachments: List<Attachment> = emptyList(), reminderId: Int = 0, alsoDone: List<Int> = emptyList()) {
        val last = _items.value.maxOfOrNull { it.id } ?: 0L
        save(_items.value + Item(maxOf(System.currentTimeMillis(), last + 1), kind, vehicleId, body, null, attachments, reminderId, alsoDone))
    }

    fun discard(id: Long) {
        _items.value.firstOrNull { it.id == id }?.attachments?.forEach { File(it.path).delete() }
        save(_items.value.filter { it.id != id })
    }

    fun clear() {
        filesDir.deleteRecursively()
        save(emptyList())
    }

    /** Sends what it can. Returns how many went. Stops at the first network failure. */
    fun flush(client: GloveboxClient): Int {
        var sent = 0
        for (item in _items.value.toList()) {
            try {
                // Files first; what the server stored is written down before the record goes, so a retry doesn't send them twice.
                val ready = uploaded(client, item)
                if (ready !== item) save(_items.value.map { if (it.id == item.id) ready else it })
                record(client, ready)
                save(_items.value.filter { it.id != item.id })
                sent++
            } catch (e: GloveboxClient.HttpError) {
                if (e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 408 && e.code != 429) {
                    save(_items.value.map { if (it.id == item.id) it.copy(error = e.message) else it })
                } else throw e
            }
        }
        return sent
    }

    companion object {
        /** Uploads the item's files and returns it with them in its "files"; the item itself when it has none. */
        fun uploaded(client: GloveboxClient, item: Item): Item {
            val present = item.attachments.filter { File(it.path).isFile }
            if (present.isEmpty()) return if (item.attachments.isEmpty()) item else item.copy(attachments = emptyList())
            val stored = client.upload(present.map { it.name to File(it.path) })
            val files = item.body.optJSONArray("files") ?: JSONArray()
            stored.forEach { files.put(JSONObject().put("name", it.name).put("url", it.url)) }
            val body = JSONObject(item.body.toString()).put("files", files)
            present.forEach { File(it.path).delete() }
            return item.copy(body = body, attachments = emptyList())
        }

        /** Stores the record, then moves its reminder (and a goal's lines done with it) on. */
        fun record(client: GloveboxClient, item: Item) {
            client.addRecord(item.vehicleId, item.kind, item.body)
            val date = item.body.str("date").takeIf { it.isNotBlank() }
            val odometer = item.body.optLong("odometer").takeIf { it > 0 }
            (listOf(item.reminderId) + item.alsoDone).filter { it > 0 }.distinct().forEach { reminderId ->
                // The record is in; a reminder that was deleted or changed meanwhile is no reason to keep it waiting.
                try {
                    client.reminderDone(item.vehicleId, reminderId, date, odometer)
                } catch (e: GloveboxClient.HttpError) {
                    if (e.code !in 400..499 || e.code == 401 || e.code == 403) EventLog.log("Reminder not moved on: ${e.message}")
                }
            }
        }

        /** Both steps, for sending straight away. */
        fun send(client: GloveboxClient, item: Item) = record(client, uploaded(client, item))

        fun write(list: List<Item>): String {
            val a = JSONArray()
            list.forEach { item ->
                val files = JSONArray()
                item.attachments.forEach { files.put(JSONObject().put("name", it.name).put("path", it.path)) }
                a.put(JSONObject().put("v", 2).put("id", item.id).put("kind", item.kind).put("vehicleId", item.vehicleId).put("body", item.body)
                    .put("error", item.error ?: "").put("attachments", files).put("reminderId", item.reminderId).put("alsoDone", JSONArray(item.alsoDone)))
            }
            return a.toString()
        }

        fun parse(text: String): List<Item> {
            val a = JSONArray(text)
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val kind = o.str("kind")
                val vehicleId = o.int("vehicleId")
                if (kind.isBlank() || vehicleId <= 0) return@mapNotNull null
                val body = if (o.int("v") >= 2) o.obj("body") else upgrade(kind, o.obj("fields"))
                Item(o.optLong("id"), kind, vehicleId, body, o.str("error").ifBlank { null },
                    o.objects("attachments").map { Attachment(it.str("name"), it.str("path")) }.filter { it.path.isNotBlank() }, o.int("reminderId"),
                    o.optJSONArray("alsoDone")?.let { a -> (0 until a.length()).map { a.optInt(it) }.filter { it > 0 } } ?: emptyList())
            }.distinctBy { it.id }
        }

        /** A record written by Glovebox 0.5 or 0.6, which kept its own field names, as /api/app takes it. */
        fun upgrade(kind: String, f: JSONObject): JSONObject {
            val tags = JSONArray(f.str("tags").split(' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct())
            val date = f.str("date").takeIf { Due.parseDate(it) != null } ?: java.time.LocalDate.now().toString()
            return when (kind) {
                "fuel" -> JSONObject().put("date", date).put("odometer", f.optLong("odometer")).put("fuelConsumed", f.dbl("fuel")).put("cost", f.dbl("cost"))
                    .put("isFillToFull", f.optBoolean("full", true)).put("missedFuelUp", f.optBoolean("missed", false)).put("notes", f.str("notes"))
                "service" -> JSONObject().put("date", date).put("odometer", f.optLong("odometer")).put("description", f.str("description")).put("cost", f.dbl("cost")).put("notes", f.str("notes"))
                "note" -> JSONObject().put("description", f.str("description").ifBlank { "Note" }).put("noteText", f.str("text")).put("tags", tags).put("pinned", false)
                else -> JSONObject().put("date", date).put("odometer", f.optLong("odometer")).put("notes", f.str("notes")).put("tags", tags)
            }
        }

        @Volatile private var instance: Outbox? = null
        fun get(context: Context): Outbox = instance ?: synchronized(this) {
            instance ?: Outbox(context.applicationContext).also { instance = it }
        }
    }
}
