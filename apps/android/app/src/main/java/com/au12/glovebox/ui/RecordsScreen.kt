package com.au12.glovebox.ui

import com.au12.glovebox.data.money

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.Due
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GFile
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.GarageParser
import com.au12.glovebox.data.Meta
import com.au12.glovebox.data.Numbers
import com.au12.glovebox.data.Rec
import com.au12.glovebox.data.RecordStore
import com.au12.glovebox.data.Settings
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.text.NumberFormat
import java.time.LocalDate

/** A car's records of one kind as last fetched, refreshed from the server while the screen is open. */
class RecordsState(val records: List<Rec>?, val loading: Boolean, val error: String?, val fetchedAt: Long, val reload: () -> Unit)

@Composable
fun rememberRecords(vehicleId: Int, kind: String): RecordsState {
    val ctx = LocalContext.current
    val store = remember { RecordStore.get(ctx) }
    val changes by store.changes.collectAsStateWithLifecycle()
    var records by remember(vehicleId, kind) { mutableStateOf(store.cached(vehicleId, kind)) }
    var error by remember(vehicleId, kind) { mutableStateOf<String?>(null) }
    var loading by remember(vehicleId, kind) { mutableStateOf(true) }
    var fetchedAt by remember(vehicleId, kind) { mutableLongStateOf(store.cachedAt(vehicleId, kind)) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(vehicleId, kind, changes, again) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { store.refresh(GloveboxClient(Settings.get(ctx).current), vehicleId, kind) } }
        result.onSuccess { records = it; error = null; fetchedAt = System.currentTimeMillis() }
            .onFailure { error = if (it is GloveboxClient.HttpError && it.code == 404) "This needs Glovebox 0.6 or later on the server." else it.message ?: "The server couldn't be reached." }
        loading = false
    }
    return RecordsState(records, loading, error, fetchedAt) { again++ }
}

/** Every record of one kind for a car: service, fuel, notes, reminders and the rest, newest first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordsScreen(vehicleId: Int, kind: String, nav: Navigator) {
    val ctx = LocalContext.current
    val raw by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val v = raw.vehicle(vehicleId) ?: run { EmptyState("This vehicle is no longer in your garage", ""); return }
    val info = Kinds.of(kind)
    val meta = remember { RecordStore.get(ctx).meta() }
    val state = rememberRecords(vehicleId, kind)
    val now = rememberNow()
    var tag by rememberSaveable(vehicleId, kind) { mutableStateOf<String?>(null) }
    var pulled by remember { mutableStateOf(false) }
    if (!state.loading) pulled = false
    val all = state.records.orEmpty()
    val tags = remember(all) { all.flatMap { it.tags }.distinct().sorted() }
    if (tag != null && tag !in tags) tag = null
    val shown = remember(all, tag) { if (tag == null) all else all.filter { tag in it.tags } }
    val canAdd = v.canEdit && raw.account.canEdit && (meta.kind(kind)?.writable ?: false)

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = pulled && state.loading, onRefresh = { pulled = true; state.reload() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 104.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "summary") { Summary(kind, shown, v, raw) }
                if (state.error != null) item(key = "error") {
                    Notice(if (state.records == null) state.error else "Offline copy${if (state.fetchedAt > 0) " from ${relativeTime(state.fetchedAt, now)}" else ""}. ${state.error}",
                        icon = Icons.Outlined.CloudOff)
                }
                if (tags.isNotEmpty()) item(key = "tags") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tags.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t) }) }
                    }
                }
                when {
                    state.records == null && state.loading -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
                    shown.isEmpty() && state.records != null -> item(key = "empty") {
                        EmptyState(if (tag != null) "Nothing tagged $tag" else "No ${info.many.lowercase()} yet", emptyHint(kind), icon = info.icon)
                    }
                    kind == "reminder" -> {
                        val day = LocalDate.now()
                        val due = shown.map { Due.live(GarageParser.due(it.json), v.odometer, day) }.sortedWith(compareBy({ it.sortKey }, { it.description }))
                        item(key = "reminders") {
                            CardList(due) { d ->
                                DueItemRow(d, v, canLog = v.canEdit && raw.account.canEdit, onOpen = { nav.push(Screen.Record(vehicleId, kind, d.id)) },
                                    onLog = { nav.push(Screen.Edit(vehicleId, "service", 0, JSONObject().put("description", d.description).toString(), if (d.recurring) d.id else 0)) })
                            }
                        }
                    }
                    kind == "plan" -> {
                        val groups = listOf("Backlog" to "Planned", "InProgress" to "Doing", "Testing" to "Testing", "Done" to "Done")
                        groups.forEach { (key, title) ->
                            val rows = shown.filter { it.str("progress") == key }
                            if (rows.isNotEmpty()) {
                                item(key = "plan-$key") {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("$title · ${rows.size}", style = MaterialTheme.typography.titleSmall, color = gb.text2, modifier = Modifier.padding(top = 6.dp))
                                        CardList(rows) { r -> RecordRow(r, v, raw) { nav.push(Screen.Record(vehicleId, kind, r.id)) } }
                                    }
                                }
                            }
                        }
                        val other = shown.filter { r -> groups.none { it.first == r.str("progress") } }
                        if (other.isNotEmpty()) item(key = "plan-other") { CardList(other) { r -> RecordRow(r, v, raw) { nav.push(Screen.Record(vehicleId, kind, r.id)) } } }
                    }
                    kind == "note" -> items(shown.sortedByDescending { it.bool("pinned") }, key = { it.id }) { r ->
                        GbCard(Modifier.fillMaxWidth(), onClick = { nav.push(Screen.Record(vehicleId, kind, r.id)) }) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (r.bool("pinned")) { Icon(Icons.Outlined.PushPin, "Pinned", tint = gb.amber, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
                                    Text(r.title.ifBlank { "Note" }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (r.files.isNotEmpty()) Icon(Icons.Outlined.AttachFile, "${r.files.size} attached", tint = gb.text3, modifier = Modifier.size(16.dp))
                                }
                                NotePreview(r.str("noteText"), maxHeight = 120.dp)
                                TagRow(r.tags)
                            }
                        }
                    }
                    else -> item(key = "rows") { CardList(shown) { r -> RecordRow(r, v, raw) { nav.push(Screen.Record(vehicleId, kind, r.id)) } } }
                }
            }
        }
        if (canAdd) {
            ExtendedFloatingActionButton(
                onClick = { nav.push(Screen.Edit(vehicleId, kind)) }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(info.add) },
                containerColor = gb.ink, contentColor = gb.onInk, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }
}

private fun emptyHint(kind: String): String = when (kind) {
    "reminder" -> "Track oil changes, inspections and renewals so nothing sneaks up on you."
    "service", "repair", "upgrade" -> "Log the work done on this vehicle to build its history."
    "fuel" -> "Log a fill-up to start tracking fuel economy and cost."
    "odometer" -> "Readings added here, or sent from the car, show up in this list."
    "note" -> "Tire sizes, paint codes, the things you look up twice a year."
    "plan" -> "Work you mean to do, from an idea to done."
    "supply" -> "Parts and fluids you keep for this vehicle."
    "equipment" -> "Things that go on and off the vehicle, like winter wheels."
    "inspection" -> "Inspections are filled in on the web for now."
    else -> ""
}

/** "12 records · $1,234.50", or the fuel economy for fill-ups. */
@Composable
private fun Summary(kind: String, shown: List<Rec>, v: GVehicle, data: GarageData) {
    val parts = ArrayList<String>(3)
    if (shown.isNotEmpty()) parts += "${shown.size} ${if (shown.size == 1) "record" else "records"}"
    val total = shown.sumOf { it.num("cost") ?: 0.0 }
    if (total > 0 && kind != "plan") data.money(total).takeIf { it.isNotEmpty() }?.let { parts += it }
    if (kind == "fuel" && v.stats.fuelEconomy.isNotBlank()) parts += "average ${v.stats.fuelEconomy} ${v.stats.fuelEconomyUnit}"
    Text(listOf(v.name).plus(parts).joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = gb.text2)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagRow(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { tags.take(12).forEach { Pill(it, lamp = false) } }
}

/** One record in a list: its day, what it is, and the figure that matters for its kind. */
@Composable
fun RecordRow(r: Rec, v: GVehicle, data: GarageData, onClick: () -> Unit) {
    val nf = remember { NumberFormat.getIntegerInstance() }
    val kind = Kinds.of(r.kind)
    val ctx = LocalContext.current
    val odometer = r.int("odometer")?.takeIf { it > 0 }?.let { "${nf.format(it)} ${v.unit}" }
    val cost = data.money(r.num("cost")?.takeIf { it != 0.0 })
    val title: String
    val detail: String
    var figure = cost
    var pill: Pair<String, DueStatus?>? = null
    when (r.kind) {
        "fuel" -> {
            val amount = r.num("fuelConsumed")?.let { "${Numbers.plain(it)} ${fuelUnit(v, RecordStore.get(ctx).meta())}" }.orEmpty()
            title = listOf(amount, cost).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Fuel" }
            detail = listOfNotNull(odometer, r.num("distance")?.takeIf { it > 0 }?.let { "+${nf.format(it)} ${v.unit}" },
                if (!r.bool("isFillToFull")) "partial fill" else null).joinToString(" · ")
            figure = r.num("fuelEconomy")?.takeIf { it > 0 }?.let { "${Numbers.plain(Math.round(it * 10) / 10.0)} ${v.stats.fuelEconomyUnit}" }.orEmpty()
        }
        "odometer" -> {
            title = odometer ?: "Odometer"
            detail = listOfNotNull(r.num("distance")?.takeIf { it > 0 }?.let { "+${nf.format(it)} ${v.unit}" }, r.str("notes").takeIf { it.isNotBlank() }?.let { com.au12.glovebox.data.Markdown.plain(it, 60) }).joinToString(" · ")
            figure = ""
        }
        "plan" -> {
            title = r.title.ifBlank { "Plan" }
            detail = listOfNotNull(when (r.str("type")) { "RepairRecord" -> "Repair"; "UpgradeRecord" -> "Upgrade"; else -> "Service" }).joinToString(" · ")
            pill = when (r.str("priority")) { "Critical" -> "Critical" to DueStatus.OVERDUE; "Low" -> "Low" to null; else -> null }
        }
        "supply" -> {
            title = r.title.ifBlank { "Supply" }
            detail = listOfNotNull(r.num("partQuantity")?.let { "× ${Numbers.plain(it)}" }, r.str("partNumber").takeIf { it.isNotBlank() }, r.str("partSupplier").takeIf { it.isNotBlank() }).joinToString(" · ")
        }
        "equipment" -> {
            title = r.title.ifBlank { "Equipment" }
            detail = com.au12.glovebox.data.Markdown.plain(r.str("notes"), 60)
            pill = if (r.bool("isEquipped")) "On the car" to DueStatus.OK else "Stored" to null
            figure = ""
        }
        "inspection" -> {
            title = r.title.ifBlank { "Inspection" }
            detail = odometer.orEmpty()
            pill = if (r.bool("failed")) "Failed" to DueStatus.OVERDUE else "Passed" to DueStatus.OK
        }
        else -> {
            title = r.title.ifBlank { kind.one }
            detail = listOfNotNull(odometer, r.tags.takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" }).joinToString(" · ")
        }
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        if (r.date.isNotBlank()) {
            val (day, year) = Due.monthDay(r.date)
            Column(Modifier.width(54.dp)) {
                Text(day, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), maxLines = 1)
                Text(year, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = gb.text2)
            }
        } else {
            IconChip(kind.icon)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = gb.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (r.files.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Icon(Icons.Outlined.AttachFile, "${r.files.size} attached", tint = gb.text3, modifier = Modifier.size(16.dp)) }
        pill?.let { (text, status) -> Spacer(Modifier.width(8.dp)); Pill(text, status, lamp = status != null) }
        if (figure.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Text(figure, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End) }
    }
}

/** What fuel is counted in on this server: gallons where economy is in mpg, litres otherwise, kWh for an electric car. */
fun fuelUnit(v: GVehicle, meta: Meta): String = when {
    v.electric -> "kWh"
    (v.stats.fuelEconomyUnit.ifBlank { meta.fuelEconomyUnit }).contains("mpg", ignoreCase = true) -> "gal"
    v.stats.fuelEconomyUnit.isBlank() && meta.fuelEconomyUnit.isBlank() -> if (v.odometerUnit == "km") "L" else "gal"
    else -> "L"
}

// ------------------------------------------------------------------- one record

/** A record in full: its figures, its notes as rich text, its documents, and Edit and Delete where the phone may. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordScreen(vehicleId: Int, kind: String, id: Int, nav: Navigator) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val raw by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val v = raw.vehicle(vehicleId) ?: run { EmptyState("This vehicle is no longer in your garage", ""); return }
    val meta = remember { RecordStore.get(ctx).meta() }
    val state = rememberRecords(vehicleId, kind)
    val r = state.records?.firstOrNull { it.id == id }
    val info = Kinds.of(kind)
    val nf = remember { NumberFormat.getIntegerInstance() }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    if (r == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else EmptyState(if (state.error != null) "Couldn't load this ${info.one.lowercase()}" else "This ${info.one.lowercase()} is gone", state.error ?: "It may have been deleted on the web.", icon = info.icon)
        }
        return
    }
    val writable = v.canEdit && raw.account.canEdit && (meta.kind(kind)?.writable ?: false)
    val deletable = writable && v.canDelete && raw.account.canDelete
    fun open(f: GFile) = openFile(ctx, nav, f)
    fun link(url: String) = openLink(ctx, nav, url)

    fun change(body: JSONObject, done: String) {
        busy = true
        problem = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).updateRecord(vehicleId, kind, id, body) } }
            busy = false
            result.onSuccess { RecordStore.get(ctx).changed(); SyncWorker.now(ctx); Toast.makeText(ctx, done, Toast.LENGTH_SHORT).show() }
                .onFailure { problem = if (it is GloveboxClient.HttpError) it.message else "The server couldn't be reached. Try again when you're online." }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 36.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(info.one, lamp = false)
                    if (kind == "reminder") {
                        val d = Due.live(GarageParser.due(r.json), v.odometer)
                        Pill(d.status.label, d.status)
                    }
                    if (r.bool("pinned")) Pill("Pinned", DueStatus.SOON)
                    if (r.date.isNotBlank() && kind != "reminder") Text(Due.shortDate(r.date), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = gb.text2)
                }
                Text(r.title.ifBlank { if (kind == "fuel") "Fill-up" else info.one }, style = MaterialTheme.typography.headlineMedium)
                Text(v.name, style = MaterialTheme.typography.bodyMedium, color = gb.text3)
            }
        }
        if (problem != null) item(key = "problem") { Notice(problem!!, icon = Icons.Outlined.ErrorOutline, tone = DueStatus.OVERDUE) }
        if (kind == "reminder") item(key = "due") {
            val d = Due.live(GarageParser.due(r.json), v.odometer)
            GbCard(Modifier.fillMaxWidth()) {
                DueItemRow(d, v, canLog = writable, onOpen = {},
                    onLog = { nav.push(Screen.Edit(vehicleId, "service", 0, JSONObject().put("description", d.description).toString(), if (d.recurring) d.id else 0)) })
            }
        }
        // the figures: what a glance at the record should tell you
        val figures = buildList {
            r.int("odometer")?.takeIf { it > 0 }?.let { add("Odometer" to "${nf.format(it)} ${v.unit}") }
            raw.money(r.num("cost")).takeIf { it.isNotEmpty() && (r.num("cost") ?: 0.0) != 0.0 }?.let { add("Cost" to it) }
            when (kind) {
                "fuel" -> {
                    r.num("fuelConsumed")?.let { add("Fuel" to "${Numbers.plain(it)} ${fuelUnit(v, meta)}") }
                    r.num("fuelEconomy")?.takeIf { it > 0 }?.let { add("Economy" to "${Numbers.plain(Math.round(it * 10) / 10.0)} ${v.stats.fuelEconomyUnit}") }
                    raw.money(r.num("unitCost"), 3).takeIf { it.isNotEmpty() && (r.num("unitCost") ?: 0.0) > 0 }?.let { add("Per ${fuelUnit(v, meta)}" to it) }
                    r.num("distance")?.takeIf { it > 0 }?.let { add("Since last" to "${nf.format(it)} ${v.unit}") }
                }
                "odometer" -> r.num("distance")?.takeIf { it > 0 }?.let { add("Travelled" to "${nf.format(it)} ${v.unit}") }
                "supply" -> r.num("partQuantity")?.let { add("Quantity" to Numbers.plain(it)) }
            }
        }
        if (figures.isNotEmpty()) item(key = "figures") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                figures.forEach { (label, value) ->
                    GbCard(radius = 14.dp) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = gb.text3)
                            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                        }
                    }
                }
            }
        }
        val facts = buildList {
            when (kind) {
                "fuel" -> {
                    add("Filled to full" to if (r.bool("isFillToFull")) "Yes" else "No")
                    if (r.bool("missedFuelUp")) add("Missed a fill-up before" to "Yes")
                    if (v.electric) { r.int("startingSoc")?.let { add("Charge before" to "$it %") }; r.int("endingSoc")?.let { add("Charge after" to "$it %") } }
                }
                "plan" -> {
                    add("Kind of work" to when (r.str("type")) { "RepairRecord" -> "Repair"; "UpgradeRecord" -> "Upgrade"; else -> "Service" })
                    add("Priority" to r.str("priority"))
                    add("Progress" to when (r.str("progress")) { "Backlog" -> "Planned"; "InProgress" -> "Doing"; else -> r.str("progress") })
                    r.str("dateCreated").takeIf { it.isNotBlank() }?.let { add("Created" to Due.shortDate(it)) }
                }
                "supply" -> {
                    r.str("partNumber").takeIf { it.isNotBlank() }?.let { add("Part number" to it) }
                    r.str("partSupplier").takeIf { it.isNotBlank() }?.let { add("Supplier" to it) }
                }
                "equipment" -> add("On the car now" to if (r.bool("isEquipped")) "Yes" else "No")
                "inspection" -> add("Result" to if (r.bool("failed")) "Failed" else "Passed")
                "tax" -> if (r.bool("isRecurring")) add("Repeats" to "Yes")
                "odometer" -> r.int("initialOdometer")?.takeIf { it > 0 }?.let { add("Reading before" to "${nf.format(it)} ${v.unit}") }
            }
            r.extras.forEach { add(it) }
        }.filter { it.second.isNotBlank() }
        if (facts.isNotEmpty()) item(key = "facts") {
            GbCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    facts.forEach { (label, value) ->
                        Row {
                            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = gb.text2, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(12.dp))
                            Text(value, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }
        val body = if (kind == "note") r.str("noteText") else r.str("notes")
        if (body.isNotBlank()) item(key = "notes") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind != "note") Text("Notes", style = MaterialTheme.typography.titleMedium)
                GbCard(Modifier.fillMaxWidth()) { MarkdownText(body, Modifier.padding(16.dp), onLink = ::link) }
            }
        }
        if (r.tags.isNotEmpty()) item(key = "tags") { TagRow(r.tags) }
        if (r.files.isNotEmpty()) item(key = "files") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Documents (${r.files.size})", style = MaterialTheme.typography.titleMedium)
                CardList(r.files) { f -> FileRow(f) { open(f) } }
            }
        }
        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (writable) InkButton("Edit", Modifier.weight(1f), Icons.Outlined.Edit, busy = busy) { nav.push(Screen.Edit(vehicleId, kind, id)) }
                    if (writable && kind == "note") {
                        val pinned = r.bool("pinned")
                        QuietButton(if (pinned) "Unpin" else "Pin", Modifier.weight(1f), Icons.Outlined.PushPin, enabled = !busy) {
                            change(JSONObject().put("pinned", !pinned), if (pinned) "Unpinned" else "Pinned")
                        }
                    }
                    if (deletable) QuietButton("Delete", Modifier.weight(1f), Icons.Outlined.DeleteOutline, enabled = !busy) { confirmDelete = true }
                }
                if (kind == "reminder") Hint("How often it repeats, its urgency thresholds and its notifications are set on the web.")
                if (kind == "reminder" || kind == "inspection" || (writable && !deletable)) {
                    QuietButton(if (writable && !deletable && kind != "reminder" && kind != "inspection") "Delete or do more on the web" else "Open on the web", icon = Icons.Outlined.Language) {
                        nav.push(Screen.Web("/Vehicle/Index?vehicleId=$vehicleId&tab=${webTab(kind)}"))
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this ${info.one.lowercase()}?") },
            text = { Text("It is removed from Glovebox for everyone, with its documents. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).deleteRecord(vehicleId, kind, id) } }
                        busy = false
                        result.onSuccess { RecordStore.get(ctx).changed(); SyncWorker.now(ctx); Toast.makeText(ctx, "Deleted", Toast.LENGTH_SHORT).show(); nav.pop() }
                            .onFailure {
                                problem = when {
                                    it is GloveboxClient.HttpError && it.code == 403 -> "This phone's sign-in may not delete. Delete it on the web."
                                    it is IOException && it !is GloveboxClient.HttpError -> "The server couldn't be reached. Try again when you're online."
                                    else -> it.message
                                }
                            }
                    }
                }) { Text("Delete", color = gb.redText) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** The web page's name for a kind's tab (GloveboxFormat.TabId). */
fun webTab(kind: String): String = when (kind) {
    "service" -> "servicerecord"; "repair" -> "accident"; "upgrade" -> "upgrade"; "fuel" -> "gas"; "tax" -> "tax"; "note" -> "notes"
    "odometer" -> "odometer"; "reminder" -> "reminder"; "plan" -> "plan"; "supply" -> "supply"; "inspection" -> "inspection"; "equipment" -> "equipment"
    else -> "report"
}
