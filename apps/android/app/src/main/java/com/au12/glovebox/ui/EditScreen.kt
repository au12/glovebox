package com.au12.glovebox.ui

import com.au12.glovebox.data.money

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.Due
import com.au12.glovebox.data.GDue
import com.au12.glovebox.data.GFile
import com.au12.glovebox.data.Goals
import com.au12.glovebox.data.today
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.MetaField
import com.au12.glovebox.data.MetaKind
import com.au12.glovebox.data.Numbers
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.RecordStore
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.str
import com.au12.glovebox.data.strings
import com.au12.glovebox.data.objects
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** What a field is called on this form, for each kind. */
private fun label(kind: String, field: String, v: GVehicle, fuel: String): String = when (field) {
    "date" -> "Date"
    "odometer" -> if (kind == "odometer") "Odometer reading" else "Odometer"
    "description" -> when (kind) { "note" -> "Title"; "reminder" -> "What is due"; else -> "Description" }
    "cost" -> "Cost"
    "notes" -> "Notes"
    "noteText" -> "Note"
    "fuelConsumed" -> "Fuel ($fuel)"
    "isFillToFull" -> "Filled to full"
    "missedFuelUp" -> "Missed logging the fill-up before this one"
    "startingSoc" -> "Charge before (%)"
    "endingSoc" -> "Charge after (%)"
    "pinned" -> "Pin to the top"
    "metric" -> "Due by"
    "dueDate" -> "Due on"
    "dueOdometer" -> "Due at (${v.unit})"
    "type" -> "Kind of work"
    "priority" -> "Priority"
    "progress" -> "Progress"
    "partNumber" -> "Part number"
    "partSupplier" -> "Supplier"
    "partQuantity" -> "Quantity"
    "isEquipped" -> "On the car now"
    "tags" -> "Tags"
    else -> field.replaceFirstChar { it.uppercase() }
}

private fun optionLabel(field: String, option: String): String = when (field to option) {
    "metric" to "Date" -> "Date"
    "metric" to "Odometer" -> "Distance"
    "metric" to "Both" -> "Whichever first"
    "type" to "ServiceRecord" -> "Service"
    "type" to "RepairRecord" -> "Repair"
    "type" to "UpgradeRecord" -> "Upgrade"
    "progress" to "Backlog" -> "Planned"
    "progress" to "InProgress" -> "Doing"
    else -> option
}

/** Fields the form never shows: worked out by the server, set elsewhere, or handled on their own. */
private val HIDDEN = setOf("initialOdometer", "files", "extraFields", "tags")

private fun shown(kind: MetaKind, v: GVehicle, values: Map<String, String>): List<MetaField> = kind.editable.filter { f ->
    f.name !in HIDDEN &&
        !((f.name == "startingSoc" || f.name == "endingSoc") && !v.electric) &&
        !(kind.name == "reminder" && f.name == "dueDate" && values["metric"] == "Odometer") &&
        !(kind.name == "reminder" && f.name == "dueOdometer" && values["metric"] == "Date")
}

private fun isLong(f: MetaField) = f.name == "notes" || f.name == "noteText"

/** A record's values as the form holds them: text for every field. */
private fun valuesOf(json: JSONObject, kind: MetaKind): MutableMap<String, String> {
    val m = HashMap<String, String>()
    for (f in kind.fields) {
        if (json.isNull(f.name) || !json.has(f.name)) continue
        m[f.name] = when (f.type) {
            "boolean" -> json.optBoolean(f.name).toString()
            "number" -> Numbers.plain(json.optDouble(f.name).takeIf { it.isFinite() })
            "integer" -> json.optLong(f.name).toString()
            "tags" -> json.strings(f.name).joinToString(" ")
            else -> json.str(f.name)
        }
    }
    return m
}

private fun defaults(kind: String, v: GVehicle): MutableMap<String, String> {
    val today = LocalDate.now().toString()
    val m = HashMap<String, String>()
    when (kind) {
        "fuel" -> { m["date"] = today; m["isFillToFull"] = "true"; m["missedFuelUp"] = "false"; if (v.odometer > 0) m["odometer"] = v.odometer.toString() }
        "odometer" -> { m["date"] = today; if (v.odometer > 0) m["odometer"] = v.odometer.toString() }
        "service", "repair", "upgrade", "inspection" -> { m["date"] = today; if (v.odometer > 0) m["odometer"] = v.odometer.toString() }
        "tax", "supply" -> { m["date"] = today; if (kind == "supply") m["partQuantity"] = "1" }
        "note" -> m["pinned"] = "false"
        "reminder" -> { m["metric"] = "Date"; m["dueDate"] = LocalDate.now().plusMonths(6).toString() }
        "plan" -> { m["type"] = "ServiceRecord"; m["priority"] = "Normal"; m["progress"] = "Backlog" }
        "equipment" -> m["isEquipped"] = "true"
    }
    return m
}

/** A file picked or photographed for this record, kept in the outbox's folder until it has gone up. */
private data class Picked(val name: String, val path: String)

/**
 * Adding or changing a record of any kind. The fields come from the server's own description of the kind
 * (/api/app/meta), so the form matches the web's. A new record is saved straight away when the server can be
 * reached and kept in the outbox when it can't; changing one needs the server.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditScreen(screen: Screen.Edit, nav: Navigator) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val v = data.vehicle(screen.vehicleId) ?: run { EmptyState("This vehicle is no longer in your garage", ""); return }
    val store = remember { RecordStore.get(ctx) }
    val meta = remember { store.meta() }
    val kind = meta.kind(screen.kind) ?: run { EmptyState("This server doesn't take ${screen.kind} records from the app", ""); return }
    val info = Kinds.of(screen.kind)
    val editing = screen.id > 0
    val existing = remember(screen) { if (editing) store.cached(screen.vehicleId, screen.kind)?.firstOrNull { it.id == screen.id } else null }
    if (editing && existing == null) { EmptyState("This record isn't on the phone", "Open it from its list first."); return }
    val fuel = fuelUnit(v, meta)
    // Logging a service goal's job (0.9): its lines, ticked when they're due with it, move on with it.
    val job: GDue? = remember(data, screen) { if (!editing && screen.reminderId > 0) v.today().rows.firstOrNull { it.id == screen.reminderId && it.isGoalParent } else null }
    var ticked: List<Int> by rememberSaveable(screen) { mutableStateOf(job?.goalLines?.filter { it.dueWith }?.map { it.due.id } ?: emptyList<Int>()) }

    // ---- the form's state, kept across rotation
    val values = rememberSaveable(screen, saver = mapSaver()) {
        mutableStateMapOf<String, String>().apply {
            putAll(if (existing != null) valuesOf(existing.json, kind) else defaults(screen.kind, v))
            if (screen.prefill.isNotBlank()) runCatching { valuesOf(JSONObject(screen.prefill), kind) }.getOrNull()?.let { putAll(it) }
        }
    }
    var tags by rememberSaveable(screen) { mutableStateOf(existing?.tags?.joinToString(" ") ?: runCatching { JSONObject(screen.prefill).strings("tags").joinToString(" ") }.getOrDefault("")) }
    val extras = rememberSaveable(screen, saver = mapSaver()) {
        mutableStateMapOf<String, String>().apply { existing?.json?.objects("extraFields")?.forEach { put(it.str("name"), it.str("value")) } }
    }
    var kept by remember(screen) { mutableStateOf(existing?.files ?: emptyList()) }
    // picked files as "name\u0000path", so they survive rotation and the camera app
    var pickedRaw by rememberSaveable(screen) { mutableStateOf(listOf<String>()) }
    val picked: List<Picked> = pickedRaw.mapNotNull { e -> e.split('\u0000').takeIf { it.size == 2 }?.let { Picked(it[0], it[1]) } }
    fun setPicked(value: List<Picked>) { pickedRaw = value.map { it.name + "\u0000" + it.path } }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tried by remember { mutableStateOf(false) }
    var datePicking by remember { mutableStateOf<String?>(null) }
    var photoFile by rememberSaveable { mutableStateOf<String?>(null) }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            val added = withContext(Dispatchers.IO) { uris.mapNotNull { copyIn(ctx, it) } }
            setPicked(picked + added)
            if (added.size < uris.size) Toast.makeText(ctx, "Some files couldn't be read", Toast.LENGTH_LONG).show()
        }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val path = photoFile
        photoFile = null
        if (path != null) {
            val f = File(path)
            if (ok && f.length() > 0) setPicked(picked + Picked("Photo ${LocalDate.now()}.jpg", path)) else f.delete()
        }
    }

    val fields = shown(kind, v, values)
    fun missing(f: MetaField): Boolean = f.required && (values[f.name].isNullOrBlank()) && f.type != "boolean"
    fun bad(f: MetaField): String? {
        val text = values[f.name].orEmpty()
        if (text.isBlank()) return if (missing(f)) "Needed" else null
        return when (f.type) {
            "integer" -> if (Numbers.whole(text) == null) "A whole number" else null
            "number" -> if (Numbers.parse(text) == null) "A number, like 41.07" else null
            "date" -> if (Due.parseDate(text) == null) "Pick a date" else null
            else -> null
        }
    }
    val reminderNeeds = screen.kind == "reminder" && when (values["metric"]) {
        "Odometer" -> values["dueOdometer"].isNullOrBlank()
        "Both" -> values["dueOdometer"].isNullOrBlank() || values["dueDate"].isNullOrBlank()
        else -> values["dueDate"].isNullOrBlank()
    }
    val customMissing = kind.customFields.any { it.required && extras[it.name].isNullOrBlank() }
    val valid = fields.none { bad(it) != null } && !reminderNeeds && !customMissing
    val lower = values["odometer"]?.let { Numbers.whole(it) }?.let { it in 1 until v.odometer } == true && !editing && screen.kind in setOf("fuel", "odometer")

    fun body(): JSONObject {
        val b = JSONObject()
        for (f in fields) {
            val text = values[f.name].orEmpty().trim()
            if (text.isEmpty()) { if (editing && !f.required) b.put(f.name, if (f.type == "text") "" else JSONObject.NULL); continue }
            when (f.type) {
                "integer" -> b.put(f.name, Numbers.whole(text))
                "number" -> b.put(f.name, Numbers.parse(text))
                "boolean" -> b.put(f.name, text == "true")
                else -> b.put(f.name, text)
            }
        }
        if (kind.field("tags")?.readOnly == false) b.put("tags", JSONArray(tags.split(' ', ',').map { it.trim().trim('#') }.filter { it.isNotEmpty() }.distinct()))
        if (kind.field("extraFields")?.readOnly == false && kind.customFields.isNotEmpty()) {
            b.put("extraFields", JSONArray().also { a ->
                kind.customFields.forEach { c -> a.put(JSONObject().put("name", c.name).put("value", extras[c.name].orEmpty()).put("required", c.required).put("type", c.type)) }
            })
        }
        if (editing && kind.field("files")?.readOnly == false) b.put("files", JSONArray().also { a -> kept.forEach { a.put(JSONObject().put("name", it.name).put("url", it.url)) } })
        return b
    }

    fun save() {
        tried = true
        if (!valid || busy) return
        busy = true
        problem = null
        val record = body()
        val attachments = picked.map { Outbox.Attachment(it.name, it.path) }
        val alsoDone = job?.goalLines?.filter { it.due.id in ticked && it.due.recurring }?.map { it.due.id } ?: emptyList()
        if (job != null && job.goalLines.isNotEmpty() && kind.field("notes")?.readOnly == false) {
            val note = Goals.note(job.goalKind, job.goalLines.filter { it.due.id in ticked }.map { it.due.description },
                job.goalLines.filter { it.dueWith && it.due.id !in ticked }.map { it.due.description })
            record.put("notes", Goals.withNote(record.optString("notes"), note))
        }
        scope.launch {
            val client = GloveboxClient(Settings.get(ctx).current)
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    if (editing) {
                        val up = if (attachments.isEmpty()) emptyList() else client.upload(attachments.map { it.name to File(it.path) })
                        if (up.isNotEmpty()) {
                            val files = record.optJSONArray("files") ?: JSONArray()
                            up.forEach { files.put(JSONObject().put("name", it.name).put("url", it.url)) }
                            record.put("files", files)
                        }
                        client.updateRecord(screen.vehicleId, screen.kind, screen.id, record)
                        attachments.forEach { File(it.path).delete() }
                        "Saved"
                    } else {
                        val item = Outbox.Item(0, screen.kind, screen.vehicleId, record, null, attachments, screen.reminderId, alsoDone)
                        try {
                            Outbox.send(client, item)
                            "Saved"
                        } catch (e: GloveboxClient.HttpError) {
                            // the server said no: the person can fix it here, so nothing is queued
                            if (e.code in 400..499 && e.code != 408 && e.code != 429) throw e
                            Outbox.get(ctx).add(screen.kind, screen.vehicleId, record, attachments, screen.reminderId, alsoDone)
                            "Saved on the phone. It goes to the server when it can be reached."
                        } catch (e: IOException) {
                            Outbox.get(ctx).add(screen.kind, screen.vehicleId, record, attachments, screen.reminderId, alsoDone)
                            "Saved on the phone. It goes to the server when it can be reached."
                        }
                    }
                }
            }
            busy = false
            outcome.onSuccess { msg ->
                store.changed()
                SyncWorker.now(ctx)
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                nav.pop()
            }.onFailure { e ->
                problem = when {
                    e is GloveboxClient.HttpError && (e.code == 401 || e.code == 403) -> "This phone isn't allowed to change this vehicle. ${e.message}"
                    e is GloveboxClient.HttpError -> e.message
                    editing -> "The server couldn't be reached. Changes need a connection; try again when you're online."
                    else -> e.message ?: "It couldn't be saved."
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        GbTopBar(if (editing) "Edit ${info.one.lowercase()}" else info.add, v.name, onBack = { nav.pop() }) {
            TextButton(onClick = ::save, enabled = !busy) { Text(if (busy) "Saving…" else "Save", style = MaterialTheme.typography.labelLarge) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp, 4.dp, 16.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (problem != null) Notice(problem!!, icon = Icons.Outlined.ErrorOutline, tone = com.au12.glovebox.data.DueStatus.OVERDUE)
            if (job != null && job.goalLines.isNotEmpty()) {
                GoalChecklist(job, v, ticked) { id, on -> ticked = if (on) (ticked + id).distinct() else ticked - id }
            } else if (screen.reminderId > 0 && !editing) {
                Notice("Saving this also moves the reminder on to its next interval.", icon = Icons.Outlined.Autorenew, tone = com.au12.glovebox.data.DueStatus.INFO)
            }
            for (f in fields) {
                val error = if (tried) bad(f) else null
                val name = label(screen.kind, f.name, v, fuel) + if (f.required && f.type != "boolean") "" else if (f.type == "boolean") "" else " (optional)"
                when {
                    f.type == "boolean" -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label(screen.kind, f.name, v, fuel), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(values[f.name] == "true", { values[f.name] = it.toString() })
                    }
                    f.options.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(name, style = MaterialTheme.typography.labelLarge, color = gb.text2)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            f.options.forEachIndexed { i, o ->
                                SegmentedButton(values[f.name] == o, { values[f.name] = o }, SegmentedButtonDefaults.itemShape(i, f.options.size)) {
                                    Text(optionLabel(f.name, o), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    f.type == "date" -> OutlinedTextField(
                        Due.shortDate(values[f.name]), {}, readOnly = true, label = { Text(name) }, isError = error != null,
                        supportingText = error?.let { { Text(it) } },
                        trailingIcon = { IconButton(onClick = { datePicking = f.name }) { Icon(Icons.Outlined.CalendarMonth, "Pick a date") } },
                        modifier = Modifier.fillMaxWidth(),
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }.also { src ->
                            LaunchedEffect(src) { src.interactions.collect { if (it is androidx.compose.foundation.interaction.PressInteraction.Release) datePicking = f.name } }
                        },
                    )
                    isLong(f) -> MarkdownEditor(values[f.name].orEmpty(), { values[f.name] = it }, name, error, tall = f.name == "noteText")
                    else -> {
                        val numeric = f.type == "integer" || f.type == "number"
                        OutlinedTextField(
                            values[f.name].orEmpty(), { values[f.name] = it }, label = { Text(name) }, singleLine = true, isError = error != null,
                            supportingText = (error ?: if (f.name == "odometer" && lower) "Lower than the car's last reading, ${Due.distance(v.odometer, v.unit)}" else null)?.let { { Text(it) } },
                            prefix = if (f.name == "cost" && data.currency.isNotBlank()) ({ Text(data.currency) }) else null,
                            suffix = when (f.name) { "odometer", "dueOdometer" -> ({ Text(v.unit) }); "fuelConsumed" -> ({ Text(fuel) }); else -> null },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (f.type == "integer") KeyboardType.Number else if (numeric) KeyboardType.Decimal else KeyboardType.Text,
                                capitalization = if (numeric) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (f.name == "description" && !editing && screen.kind in SUGGESTING) {
                            // What this car had done lately, then the shared list of service names (0.9). Free text still works.
                            val hints = remember(values[f.name], data, v) { Goals.suggestions(v.recentDescriptions, data.serviceNames, values[f.name].orEmpty()) }
                            if (hints.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    hints.forEach { h -> SuggestionChip(onClick = { values[f.name] = h }, label = { Text(h, maxLines = 1, overflow = TextOverflow.Ellipsis) }) }
                                }
                            }
                        }
                        if (f.name == "cost" && screen.kind == "fuel") {
                            val total = Numbers.parse(values["cost"].orEmpty())
                            val amount = Numbers.parse(values["fuelConsumed"].orEmpty())
                            if (total != null && amount != null && amount > 0) Hint("${data.money(total / amount, 3)} per $fuel")
                        }
                    }
                }
            }
            if (reminderNeeds && tried) Text("Fill in when it is due.", color = gb.redText, style = MaterialTheme.typography.bodySmall)
            kind.customFields.forEach { c ->
                OutlinedTextField(extras[c.name].orEmpty(), { extras[c.name] = it }, label = { Text(c.name + if (c.required) "" else " (optional)") }, singleLine = true,
                    isError = tried && c.required && extras[c.name].isNullOrBlank(), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = when (c.type.lowercase()) { "number", "decimal" -> KeyboardType.Decimal; "integer" -> KeyboardType.Number; else -> KeyboardType.Text }))
            }
            if (kind.field("tags")?.readOnly == false) {
                OutlinedTextField(tags, { tags = it }, label = { Text("Tags (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("Separated by spaces") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None))
            }
            if (kind.field("files")?.readOnly == false) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Documents", style = MaterialTheme.typography.titleMedium)
                    if (kept.isNotEmpty() || picked.isNotEmpty()) {
                        CardList(kept.map { it to false } + picked.map { GFile(it.name, "/new/${it.path.substringAfterLast('/')}") to true }) { (f, new) ->
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconChip(fileIcon(f.type))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                    Text(if (new) "Goes up when you save" else if (f.isLink) "Web link" else "On the server", style = MaterialTheme.typography.bodySmall, color = gb.text3)
                                }
                                IconButton(onClick = {
                                    if (new) { picked.firstOrNull { "/new/${it.path.substringAfterLast('/')}" == f.url }?.let { p -> File(p.path).delete(); setPicked(picked - p) } }
                                    else kept = kept - f
                                }) { Icon(Icons.Outlined.Close, "Remove ${f.title}") }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuietButton("Take photo", Modifier.weight(1f), Icons.Outlined.PhotoCamera) {
                            val file = Outbox.get(ctx).newAttachmentFile("photo.jpg")
                            file.parentFile?.mkdirs()
                            photoFile = file.path
                            runCatching { takePhoto.launch(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)) }
                                .onFailure { photoFile = null; Toast.makeText(ctx, "No camera app on this phone", Toast.LENGTH_LONG).show() }
                        }
                        QuietButton("Add file", Modifier.weight(1f), Icons.Outlined.AttachFile) { runCatching { pickFiles.launch(arrayOf("*/*")) } }
                    }
                    if (editing && kept.size < (existing?.files?.size ?: 0)) Hint("Removed documents are taken off this record when you save.")
                }
            }
            InkButton(if (editing) "Save changes" else "Save", Modifier.fillMaxWidth(), Icons.Outlined.Check, busy = busy, onClick = ::save)
            if (tried && !valid) Text("Some fields need a look.", color = gb.redText, style = MaterialTheme.typography.bodySmall)
        }
    }

    datePicking?.let { field ->
        val start = Due.parseDate(values[field]) ?: LocalDate.now()
        val state = rememberDatePickerState(initialSelectedDateMillis = start.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { datePicking = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { values[field] = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    datePicking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { datePicking = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

private fun mapSaver() = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateMap<String, String>, String>(
    save = { m -> JSONObject(m.toMap()).toString() },
    restore = { s -> mutableStateMapOf<String, String>().apply { runCatching { JSONObject(s) }.getOrNull()?.let { o -> o.keys().forEach { put(it, o.optString(it)) } } } },
)

/** Copies a picked file into the outbox's folder under its own name. Null when it can't be read. */
private fun copyIn(context: Context, uri: Uri): Picked? = runCatching {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }?.takeIf { it.isNotBlank() } ?: "Document"
    val target = Outbox.get(context).newAttachmentFile(name)
    target.parentFile?.mkdirs()
    (resolver.openInputStream(uri) ?: return null).use { input -> target.outputStream().use { input.copyTo(it) } }
    if (target.length() == 0L) { target.delete(); return null }
    Picked(name, target.path)
}.getOrNull()

/**
 * Notes are written in markdown and always read as rich text. The editor has a Write / Preview switch and a
 * row of buttons that put the markdown in for you (bold, a list, a checkbox and so on).
 */
@Composable
fun MarkdownEditor(text: String, onChange: (String) -> Unit, label: String, error: String?, tall: Boolean) {
    var preview by rememberSaveable { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = field.copy(text = text, selection = TextRange(text.length.coerceAtMost(field.selection.end)))
    fun set(v: TextFieldValue) { field = v; onChange(v.text) }

    /** Wraps the selection in [mark], or puts the pair in with the cursor between. */
    fun wrap(mark: String) {
        val s = field.selection
        val t = field.text
        val a = s.min.coerceIn(0, t.length); val b = s.max.coerceIn(0, t.length)
        val out = t.substring(0, a) + mark + t.substring(a, b) + mark + t.substring(b)
        set(TextFieldValue(out, if (a == b) TextRange(a + mark.length) else TextRange(a + mark.length, b + mark.length)))
    }
    /** Starts the line the cursor is on with [prefix]. */
    fun line(prefix: String) {
        val t = field.text
        val at = field.selection.min.coerceIn(0, t.length)
        val start = t.lastIndexOf('\n', (at - 1).coerceAtLeast(0)).let { if (at == 0 || it < 0) 0 else it + 1 }
        set(TextFieldValue(t.substring(0, start) + prefix + t.substring(start), TextRange(at + prefix.length)))
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = gb.text2, modifier = Modifier.weight(1f))
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(!preview, { preview = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Write") }
                SegmentedButton(preview, { preview = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Preview") }
            }
        }
        if (preview) {
            GbCard(Modifier.fillMaxWidth().heightIn(min = if (tall) 220.dp else 96.dp)) {
                if (text.isBlank()) Text("Nothing written yet.", color = gb.text3, modifier = Modifier.padding(16.dp))
                else MarkdownText(text, Modifier.padding(16.dp))
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                ToolButton(Icons.Outlined.FormatBold, "Bold") { wrap("**") }
                ToolButton(Icons.Outlined.FormatItalic, "Italic") { wrap("*") }
                ToolButton(Icons.Outlined.Title, "Heading") { line("## ") }
                ToolButton(Icons.AutoMirrored.Outlined.FormatListBulleted, "List") { line("- ") }
                ToolButton(Icons.Outlined.CheckBox, "Checkbox") { line("- [ ] ") }
                ToolButton(Icons.Outlined.FormatQuote, "Quote") { line("> ") }
                ToolButton(Icons.Outlined.Code, "Code") { wrap("`") }
                ToolButton(Icons.Outlined.Link, "Link") {
                    val s = field.selection; val t = field.text
                    val a = s.min.coerceIn(0, t.length); val b = s.max.coerceIn(0, t.length)
                    val words = t.substring(a, b).ifEmpty { "link" }
                    val out = t.substring(0, a) + "[$words](https://)" + t.substring(b)
                    val cursor = a + words.length + 3 + 8
                    set(TextFieldValue(out, TextRange(cursor)))
                }
            }
            OutlinedTextField(
                field, ::set, isError = error != null, supportingText = error?.let { { Text(it) } } ?: { Text("Markdown works: **bold**, - lists, - [ ] checkboxes") },
                modifier = Modifier.fillMaxWidth().heightIn(min = if (tall) 220.dp else 110.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        }
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) { Icon(icon, label, tint = gb.text2, modifier = Modifier.size(20.dp)) }
}


/** The kinds whose description is the name of a job: the fields that suggest names. */
private val SUGGESTING = setOf("service", "repair", "upgrade", "reminder", "plan")

/**
 * The lines of a service goal being logged: ticked ones move on with the job; the record's notes say which were
 * done and which weren't. The web's checklist (glovebox.js gbGoalChecklist), the same words.
 */
@Composable
private fun GoalChecklist(job: GDue, v: GVehicle, ticked: List<Int>, onTick: (Int, Boolean) -> Unit) {
    val inspection = job.goalKind == "inspection"
    GbCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, null, tint = gb.text2, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (inspection) "Inspection points" else "Done with it", style = MaterialTheme.typography.titleSmall)
            }
            job.goalLines.forEach { line ->
                val on = line.due.id in ticked
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, { onTick(line.due.id, it) })
                    Column(Modifier.weight(1f)) {
                        Text(line.due.description, style = MaterialTheme.typography.bodyLarge)
                        Text(if (line.due.recurring) Due.short(line.due, v.unit) else "doesn't repeat", style = MaterialTheme.typography.bodySmall, color = gb.text3)
                    }
                }
            }
            Text(if (inspection) "Tick the points that passed. A point left unticked is noted as failed and stays due until it's fixed."
                 else "Ticked lines move on to their next interval with the job. Lines left unticked stay due.",
                style = MaterialTheme.typography.bodySmall, color = gb.text2)
        }
    }
}
