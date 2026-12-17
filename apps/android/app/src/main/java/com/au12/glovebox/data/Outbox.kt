package com.au12.glovebox.data

import android.content.Context
import com.au12.glovebox.api.GloveboxClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Records added while the phone was offline. Each keeps the date it was entered, and goes to the
 * server the next time a sync runs. Nothing is ever dropped silently: a record the server refuses
 * stays here with the reason, for the person to see and discard.
 */
class Outbox private constructor(context: Context) {
    data class Item(val id: Long, val kind: String, val vehicleId: Int, val fields: JSONObject, val error: String?) {
        val summary: String get() = when (kind) {
            "fuel" -> "Fuel at ${fields.optLong("odometer")}"
            "service" -> fields.optString("description").ifBlank { "Service" }
            "note" -> fields.optString("description").ifBlank { "Note" }
            else -> "Odometer ${fields.optLong("odometer")}"
        }
    }

    private val file = File(context.filesDir, "outbox.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private fun load(): List<Item> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Item(it.getLong("id"), it.getString("kind"), it.getInt("vehicleId"), it.getJSONObject("fields"), it.optString("error").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(list: List<Item>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("kind", it.kind).put("vehicleId", it.vehicleId).put("fields", it.fields).put("error", it.error ?: "")) }
        file.writeText(a.toString())
        _items.value = list
    }

    fun add(kind: String, vehicleId: Int, fields: JSONObject) {
        save(_items.value + Item(System.currentTimeMillis(), kind, vehicleId, fields, null))
    }

    fun discard(id: Long) = save(_items.value.filter { it.id != id })

    /** Sends what it can. Returns how many went. Stops at the first network failure. */
    fun flush(client: GloveboxClient): Int {
        var sent = 0
        for (item in _items.value.toList()) {
            try {
                send(client, item)
                save(_items.value.filter { it.id != item.id })
                sent++
            } catch (e: GloveboxClient.HttpError) {
                if (e.code in 400..499 && e.code != 401 && e.code != 403) {
                    save(_items.value.map { if (it.id == item.id) it.copy(error = e.message) else it })
                } else throw e
            }
        }
        return sent
    }

    companion object {
        fun send(client: GloveboxClient, item: Item) {
            val f = item.fields
            val date = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(f.optString("date")) }.getOrNull() ?: java.util.Date()
            when (item.kind) {
                "fuel" -> client.addFuel(item.vehicleId, f.optLong("odometer"), f.optDouble("fuel"), f.optDouble("cost", 0.0),
                    f.optBoolean("full", true), f.optBoolean("missed", false), f.optString("notes"), date)
                "service" -> client.addService(item.vehicleId, f.optLong("odometer"), f.optString("description"), f.optDouble("cost", 0.0), f.optString("notes"), date)
                "note" -> client.addNote(item.vehicleId, f.optString("description"), f.optString("text"), f.optString("tags"))
                else -> client.addOdometer(item.vehicleId, f.optLong("odometer"), f.optString("notes"), f.optString("tags"), date)
            }
        }

        @Volatile private var instance: Outbox? = null
        fun get(context: Context): Outbox = instance ?: synchronized(this) {
            instance ?: Outbox(context.applicationContext).also { instance = it }
        }
    }
}
