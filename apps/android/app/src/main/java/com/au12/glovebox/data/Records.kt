package com.au12.glovebox.data

import android.content.Context
import com.au12.glovebox.api.GloveboxClient
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Locale

/** One field of a record kind, as /api/app/meta describes it. */
data class MetaField(val name: String, val type: String, val required: Boolean, val readOnly: Boolean) {
    /** The choices of a field like "Date|Odometer|Both"; empty for every other type. */
    val options: List<String> get() = if ('|' in type) type.split('|').filter { it.isNotBlank() } else emptyList()
}

/** A field the owner added on the web (Settings > Extra fields). */
data class CustomField(val name: String, val required: Boolean, val type: String)

data class MetaKind(val name: String, val visible: Boolean, val writable: Boolean, val fields: List<MetaField>, val customFields: List<CustomField>) {
    fun field(name: String): MetaField? = fields.firstOrNull { it.name == name }
    val editable: List<MetaField> get() = fields.filter { !it.readOnly }
}

/** What the server offers: its record kinds and their fields. Kept on the phone so adding works offline. */
data class Meta(val kinds: List<MetaKind>, val fuelEconomyUnit: String = "", val fromServer: Boolean = false) {
    fun kind(name: String): MetaKind? = kinds.firstOrNull { it.name == name }

    companion object {
        fun parse(text: String): Meta {
            val root = JSONObject(text)
            val kinds = root.objects("kinds").map { k ->
                MetaKind(
                    name = k.str("name"),
                    visible = k.bool("visible"),
                    writable = k.bool("writable"),
                    fields = k.objects("fields").map { f -> MetaField(f.str("name"), f.str("type"), f.bool("required"), f.bool("readOnly")) }.filter { it.name.isNotBlank() },
                    customFields = k.objects("customFields").map { c -> CustomField(c.str("name"), c.bool("required"), c.str("type")) }.filter { it.name.isNotBlank() },
                )
            }.filter { it.name.isNotBlank() }
            if (kinds.isEmpty()) throw IllegalArgumentException("The server described no record kinds")
            return Meta(kinds, root.obj("units").str("fuelEconomy"), true)
        }

        private fun f(name: String, type: String, required: Boolean = false, readOnly: Boolean = false) = MetaField(name, type, required, readOnly)
        private val common = listOf(f("tags", "tags"), f("extraFields", "extraFields"), f("files", "files"))
        private fun generic(name: String) = MetaKind(name, true, true,
            listOf(f("date", "date", true), f("odometer", "integer", true), f("description", "text", true), f("cost", "number", true), f("notes", "text")) + common, emptyList())

        /** Glovebox 0.7's kinds, for a phone that hasn't fetched the server's own description yet. */
        val BUILT_IN = Meta(listOf(
            generic("service"), generic("repair"), generic("upgrade"),
            MetaKind("fuel", true, true, listOf(f("date", "date", true), f("odometer", "integer", true), f("fuelConsumed", "number", true), f("cost", "number", true),
                f("isFillToFull", "boolean", true), f("missedFuelUp", "boolean", true), f("startingSoc", "integer"), f("endingSoc", "integer"), f("notes", "text"),
                f("fuelEconomy", "number", readOnly = true), f("unitCost", "number", readOnly = true), f("distance", "integer", readOnly = true)) + common, emptyList()),
            MetaKind("odometer", true, true, listOf(f("date", "date", true), f("initialOdometer", "integer"), f("odometer", "integer", true),
                f("distance", "integer", readOnly = true), f("notes", "text")) + common, emptyList()),
            MetaKind("tax", true, true, listOf(f("date", "date", true), f("description", "text", true), f("cost", "number", true), f("notes", "text"),
                f("isRecurring", "boolean", readOnly = true)) + common, emptyList()),
            MetaKind("note", true, true, listOf(f("description", "text", true), f("noteText", "text", true), f("pinned", "boolean")) + common, emptyList()),
            MetaKind("reminder", true, true, listOf(f("description", "text", true), f("metric", "Date|Odometer|Both", true), f("dueDate", "date"), f("dueOdometer", "integer"),
                f("notes", "text"), f("tags", "tags"), f("isRecurring", "boolean", readOnly = true)), emptyList()),
            MetaKind("plan", true, true, listOf(f("description", "text", true), f("type", "ServiceRecord|RepairRecord|UpgradeRecord", true), f("priority", "Critical|Normal|Low", true),
                f("progress", "Backlog|InProgress|Testing|Done", true), f("cost", "number", true), f("notes", "text"), f("extraFields", "extraFields"), f("files", "files")), emptyList()),
            MetaKind("supply", true, true, listOf(f("date", "date", true), f("description", "text", true), f("partNumber", "text"), f("partSupplier", "text"),
                f("partQuantity", "number", true), f("cost", "number", true), f("notes", "text")) + common, emptyList()),
            MetaKind("equipment", true, true, listOf(f("description", "text", true), f("isEquipped", "boolean", true), f("notes", "text")) + common, emptyList()),
            MetaKind("inspection", true, false, listOf(f("date", "date", readOnly = true), f("odometer", "integer", readOnly = true), f("description", "text", readOnly = true),
                f("cost", "number", readOnly = true), f("failed", "boolean", readOnly = true), f("tags", "tags", readOnly = true), f("files", "files", readOnly = true)), emptyList()),
        ))
    }
}

/** One record of any kind, as /api/app sends it. */
class Rec(val kind: String, val json: JSONObject) {
    val id: Int get() = json.int("id")
    fun str(name: String): String = json.str(name)
    fun num(name: String): Double? = json.dblOrNull(name)
    fun int(name: String): Int? = json.intOrNull(name)
    fun bool(name: String): Boolean = json.bool(name)
    val tags: List<String> get() = json.strings("tags")
    val files: List<GFile> get() = GarageParser.files(json)
    /** The owner's own fields that hold something. */
    val extras: List<Pair<String, String>> get() = json.objects("extraFields").map { it.str("name") to it.str("value") }.filter { it.first.isNotBlank() && it.second.isNotBlank() }
    /** The day it belongs to, for kinds that have one. */
    val date: String get() = str("date").ifBlank { str("dueDate") }.ifBlank { str("dateModified") }
    val title: String get() = str("description")

    companion object {
        /** The records out of a list reply ({"records": […]}); anything that isn't a record is left out. */
        fun list(kind: String, text: String): List<Rec> = JSONObject(text).objects("records").filter { it.int("id") > 0 }.map { Rec(kind, it) }.distinctBy { it.id }
    }
}

/** Money the way the web pages write it: the server's own number style and currency sign. */
object Money {
    fun format(value: Double, locale: String, symbol: String, decimals: Int = 2): String {
        if (!value.isFinite()) return ""
        val sign = symbol.takeIf { it.isNotBlank() && it != "¤" }
        val tagged = locale.takeIf { it.isNotBlank() }?.let { runCatching { Locale.forLanguageTag(it) }.getOrNull() }?.takeIf { it.language.isNotBlank() }
        return runCatching {
            if (tagged != null) {
                val nf = NumberFormat.getCurrencyInstance(tagged)
                nf.minimumFractionDigits = decimals
                nf.maximumFractionDigits = decimals
                if (nf is DecimalFormat && sign != null) nf.decimalFormatSymbols = nf.decimalFormatSymbols.apply { currencySymbol = sign }
                nf.format(value)
            } else {
                val nf = NumberFormat.getNumberInstance()
                nf.minimumFractionDigits = decimals
                nf.maximumFractionDigits = decimals
                (sign ?: "") + nf.format(value)
            }
        }.getOrDefault(value.toString())
    }
}

/** Money the way this server writes it; empty when costs are hidden. */
fun GarageData.money(value: Double?, decimals: Int = 2): String =
    if (value == null || account.hideCosts) "" else Money.format(value, locale, currency, decimals)

/** Numbers people type, with a comma or a point for the decimals. */
object Numbers {
    /**
     * "41.07" is 41.07 everywhere. With both signs the last one is the decimal ("1,234.5", "1.234,5").
     * A lone comma is the decimal on a phone that writes decimals with a comma; on one that doesn't,
     * "1,250" is twelve hundred and fifty and "41,07" is still 41.07. Null for anything that isn't a number.
     */
    fun parse(text: String, decimalComma: Boolean = java.text.DecimalFormatSymbols.getInstance().decimalSeparator == ','): Double? {
        var t = text.trim().replace(" ", "").replace("\u00A0", "").replace("\u202F", "").replace("'", "")
        if (t.isEmpty() || t.length > 24) return null
        val comma = t.lastIndexOf(',')
        val dot = t.lastIndexOf('.')
        t = when {
            comma >= 0 && dot >= 0 -> if (comma > dot) t.replace(".", "").replace(',', '.') else t.replace(",", "")
            comma >= 0 -> {
                val single = t.indexOf(',') == comma
                val thousands = !decimalComma && single && comma in 1..3 && t.length - comma - 1 == 3 && !t.startsWith("0") && !t.startsWith("-0")
                if (!single || thousands) t.replace(",", "") else t.replace(',', '.')
            }
            else -> t
        }
        if (t.isEmpty() || !t.all { it.isDigit() || it == '.' || it == '-' } || t.count { it == '.' } > 1 || t.lastIndexOf('-') > 0) return null
        return t.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1e12 }
    }

    /** A whole number out of "61,207", "61 207" or "61207". */
    fun whole(text: String): Long? {
        val digits = text.filter { it.isDigit() }
        if (digits.isEmpty() || digits.length > 12) return null
        if (text.any { !(it.isDigit() || it in " ,.'\u00A0") }) return null
        return digits.toLongOrNull()
    }

    /** 12.5 → "12.5", 12.0 → "12": what goes back into a text box. */
    fun plain(v: Double?): String {
        if (v == null || !v.isFinite()) return ""
        return if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
    }
}

/** A car's records as last fetched, on disk for offline reading, and the server's description of its kinds. */
class RecordStore private constructor(context: Context) {
    private val dir = File(context.filesDir, "records")
    private val metaFile = File(context.filesDir, "meta.json")

    /** Goes up after anything is added, changed or deleted, so open lists reload. */
    val changes = MutableStateFlow(0)

    @Volatile private var meta: Meta? = null

    fun meta(): Meta = meta ?: (runCatching { Meta.parse(metaFile.readText()) }.getOrNull() ?: Meta.BUILT_IN).also { meta = it }

    fun refreshMeta(client: GloveboxClient) {
        val text = client.meta()
        val parsed = Meta.parse(text)
        if (!metaFile.exists() || metaFile.readText() != text) metaFile.writeText(text)
        meta = parsed
    }

    private fun file(vehicleId: Int, kind: String) = File(dir, "$vehicleId-${kind.filter { it.isLetter() }}.json")

    fun cached(vehicleId: Int, kind: String): List<Rec>? = runCatching { Rec.list(kind, file(vehicleId, kind).readText()) }.getOrNull()

    fun cachedAt(vehicleId: Int, kind: String): Long = file(vehicleId, kind).takeIf { it.exists() }?.lastModified() ?: 0L

    fun refresh(client: GloveboxClient, vehicleId: Int, kind: String): List<Rec> {
        val text = client.records(vehicleId, kind)
        val list = Rec.list(kind, text)
        dir.mkdirs()
        val target = file(vehicleId, kind)
        val tmp = File(target.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(target)
        return list
    }

    fun changed() { changes.value++ }

    fun clear() {
        dir.deleteRecursively()
        metaFile.delete()
        meta = null
        changes.value++
    }

    companion object {
        @Volatile private var instance: RecordStore? = null
        fun get(context: Context): RecordStore = instance ?: synchronized(this) {
            instance ?: RecordStore(context.applicationContext).also { instance = it }
        }
    }
}

internal fun JSONArray.objectsList(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
