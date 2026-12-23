package com.au12.glovebox.ui

import com.au12.glovebox.data.money

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.data.Due
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GDue
import com.au12.glovebox.data.GFillUp
import com.au12.glovebox.data.GHistory
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.RecordStore
import com.au12.glovebox.data.today
import com.au12.glovebox.sync.SyncWorker
import org.json.JSONObject
import java.text.NumberFormat
import java.time.LocalDate

/** The kinds this car's page offers: the sections switched on on the web, and any kind that already has records. */
fun visibleKinds(data: GarageData, v: GVehicle): List<KindInfo> {
    val on = data.account.sections
    return Kinds.all.filter { on.isEmpty() || it.name in on || v.count(it.name) > 0 }
}

/**
 * A car at a glance, laid out like the web's overview: its photo and odometer, what to add, what's coming
 * up, recent history, the figures, and a way into every kind of record.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun VehicleScreen(vehicleId: Int, nav: Navigator, onConnect: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val raw by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val now = rememberNow()
    val day = remember(now) { LocalDate.now() }
    val data = remember(raw, day) { raw.today(day) }
    val v = data.vehicle(vehicleId)
    if (v == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            EmptyState("This vehicle is no longer in your garage", "It may have been sold or removed on the web.")
        }
        return
    }
    val meta = remember { RecordStore.get(ctx).meta() }
    val kinds = remember(data, v) { visibleKinds(data, v) }
    val canAdd = v.canEdit && data.account.canEdit
    fun writable(kind: String) = canAdd && (meta.kind(kind)?.writable ?: false)
    val paired = com.au12.glovebox.data.Settings.get(ctx).flow.collectAsStateWithLifecycle().value.canaries
    var menu by remember { mutableStateOf(false) }
    var addSheet by rememberSaveable { mutableStateOf(false) }
    val nf = remember { NumberFormat.getIntegerInstance() }

    fun add(kind: String, prefill: JSONObject? = null, reminderId: Int = 0) = nav.push(Screen.Edit(v.id, kind, 0, prefill?.toString().orEmpty(), reminderId))
    fun log(d: GDue) = add("service", JSONObject().put("description", d.description), if (d.recurring) d.id else 0)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 36.dp)) {
        // ------------------------------------------------------------ photo
        item(key = "photo") {
            Box(Modifier.fillMaxWidth().then(if (v.image != null) Modifier.aspectRatio(16f / 10f) else Modifier.height(168.dp))) {
                VehiclePhoto(v.image, Modifier.fillMaxSize(), maxPx = 1600, iconSize = 64.dp)
                PhotoShade(strong = v.image != null)
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    GlassButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back") { nav.pop() }
                    Spacer(Modifier.weight(1f))
                    Box {
                        GlassButton(Icons.Outlined.MoreHoriz, "More") { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Sync now") }, { menu = false; SyncWorker.now(ctx) }, leadingIcon = { Icon(Icons.Outlined.Sync, null) })
                            DropdownMenuItem({ Text("Open the full page") }, { menu = false; nav.push(Screen.Web("/Vehicle/Index?vehicleId=${v.id}")) },
                                leadingIcon = { Icon(Icons.Outlined.Language, null) })
                            if (v.canary) {
                                DropdownMenuItem({ Text("For the mechanic") }, { menu = false; nav.push(Screen.Web("/Canary/Handoff?vehicleId=${v.id}")) },
                                    leadingIcon = { Icon(Icons.Outlined.Handyman, null) })
                                DropdownMenuItem({ Text("Mileage log") }, { menu = false; nav.push(Screen.Web("/Canary/MileageLog?vehicleId=${v.id}")) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.MenuBook, null) })
                            }
                        }
                    }
                }
                if (v.plateText.isNotBlank()) PlateBadge(v.plateText, Modifier.align(Alignment.BottomStart).padding(14.dp))
            }
        }
        // ------------------------------------------------------------ who it is and how far it has gone
        item(key = "ident") {
            Column(Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (v.year > 0) Text(v.year.toString(), style = MaterialTheme.typography.titleMedium, color = gb.text2, modifier = Modifier.align(Alignment.CenterVertically))
                    v.tags.take(6).forEach { Pill(it, lamp = false) }
                }
                Text(v.title, style = MaterialTheme.typography.displaySmall)
                // the label from the door frame, under the name as on the web (0.14)
                if (v.vin.isNotEmpty() || data.canaryByVin) VinSection(v, canAdd)
                Spacer(Modifier.height(if (v.vin.isNotEmpty() || data.canaryByVin) 4.dp else 12.dp))
                if (v.odometer > 0) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Odometer(v.odometer, v.unit, size = OdoSize.LG, roll = true)
                        Column(Modifier.align(Alignment.CenterVertically)) {
                            v.odometerDate?.let { Meta("Last reading", Due.shortDate(it)) }
                            val monthly = Math.round(v.dailyDistance * 30.4375).toInt()
                            if (monthly >= 1) Meta("About", "${nf.format(monthly)} ${v.unit}", "a month")
                        }
                    }
                } else {
                    Text("No odometer readings yet.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                }
            }
        }
        // ------------------------------------------------------------ what to add
        if (canAdd) item(key = "actions") {
            Column(Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val fuel = kinds.any { it.name == "fuel" } && writable("fuel")
                val odo = writable("odometer")
                val service = kinds.any { it.name == "service" } && writable("service")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (fuel) InkButton("Log fuel-up", Modifier.weight(1f), Icons.Outlined.LocalGasStation) { add("fuel") }
                    if (odo) {
                        if (fuel) QuietButton("Update odometer", Modifier.weight(1f), Icons.Outlined.Speed) { add("odometer") }
                        else InkButton("Update odometer", Modifier.weight(1f), Icons.Outlined.Speed) { add("odometer") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (service) QuietButton("Add service", Modifier.weight(1f), Icons.Outlined.Build) { add("service") }
                    QuietButton(if (service) "" else "Add something", if (service) Modifier.width(64.dp) else Modifier.weight(1f), Icons.Outlined.Add) { addSheet = true }
                }
            }
        }
        // ------------------------------------------------------------ its CANary, when this phone doesn't know it yet
        val unknown = v.canaryDevice?.takeIf { d -> !d.onPhone && d.id.isNotBlank() && paired.none { it.device == d.id } }
        if (canAdd && unknown != null) item(key = "connect") {
            Column(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp)) { ConnectCard(v) { onConnect(unknown.id) } }
        }
        // ------------------------------------------------------------ what CANary noticed
        if (canAdd && v.fillUps.isNotEmpty()) item(key = "fillups") {
            Column(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                v.fillUps.forEach { f -> FillUpCard(f, v) { add("fuel", fillUpPrefill(f, v)) } }
            }
        }
        if (canAdd && v.serviceResets.isNotEmpty()) item(key = "serviceresets") {
            Column(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                v.serviceResets.forEach { r -> ServiceResetCard(r, v) { add("service", serviceResetPrefill(r, v)) } }
            }
        }
        if (v.recalls.isNotEmpty()) item(key = "recalls") {
            Column(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { v.recalls.forEach { RecallCard(it) } }
        }
        // ------------------------------------------------------------ coming up
        item(key = "due") {
            Column(Modifier.padding(16.dp, 14.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val rows = v.rows
                BlockHead("Coming up", if (v.due.isEmpty()) null else if (v.due.size > 6) "All ${v.due.size} reminders" else "All reminders") { nav.push(Screen.Records(v.id, "reminder")) }
                if (v.due.isEmpty()) {
                    GbCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.EventAvailable, null, tint = gb.green, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("No reminders yet", style = MaterialTheme.typography.titleSmall)
                                Text("Track oil changes, inspections and renewals so nothing sneaks up on you.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
                                if (writable("reminder")) {
                                    Spacer(Modifier.height(10.dp))
                                    QuietButton("Add reminder", icon = Icons.Outlined.Add) { add("reminder") }
                                }
                            }
                        }
                    }
                } else {
                    CardList(rows.take(6)) { d ->
                        DueItemRow(d, v, canLog = canAdd, onOpen = { nav.push(Screen.Record(v.id, "reminder", d.id)) }, onLog = { log(d) },
                            onEditGoal = if (canAdd) ({ nav.push(Screen.Web("/Vehicle/Index?vehicleId=${v.id}&goal=${d.goalId}")) }) else null)
                    }
                }
                // Service goals (0.9) are set up on the web page, opened here; logging one is native (EditScreen's checklist).
                if (canAdd && writable("reminder")) {
                    QuietButton("Add a goal", icon = Icons.Outlined.Checklist) { nav.push(Screen.Web("/Vehicle/Index?vehicleId=${v.id}&goal=new")) }
                }
            }
        }
        // ------------------------------------------------------------ recent history
        if (data.full) item(key = "history") {
            Column(Modifier.padding(16.dp, 16.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BlockHead("Recent history", if (v.history.isEmpty()) null else "All service records") { nav.push(Screen.Records(v.id, "service")) }
                if (v.history.isEmpty()) {
                    GbCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.PostAdd, null, tint = gb.text3, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("No service history yet", style = MaterialTheme.typography.titleSmall)
                                Text("Log your first service, repair or upgrade to build the vehicle's history.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
                            }
                        }
                    }
                } else {
                    CardList(v.history) { h -> HistoryRow(h, v, data) { nav.push(Screen.Record(v.id, h.kind, h.id)) } }
                }
            }
        }
        // ------------------------------------------------------------ at a glance
        if (data.full) item(key = "glance") {
            GbCard(Modifier.fillMaxWidth().padding(16.dp, 18.dp, 16.dp, 0.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    Text("At a glance", style = MaterialTheme.typography.titleMedium)
                    if (v.odometer > 0) Stat("Odometer", "${nf.format(v.odometer)} ${v.unit}")
                    val monthly = Math.round(v.dailyDistance * 30.4375).toInt()
                    if (monthly >= 1) Stat("Driven per month", "${nf.format(monthly)} ${v.unit}")
                    if (v.stats.fuelEconomy.isNotBlank()) Stat("Fuel economy", "${v.stats.fuelEconomy} ${v.stats.fuelEconomyUnit}")
                    Stat("Maintenance records", nf.format(v.count("service") + v.count("repair") + v.count("upgrade")))
                    if (v.stats.openPlans > 0) Stat("Open plans", v.stats.openPlans.toString())
                    if (!data.account.hideCosts) {
                        v.stats.costThisYear?.let { Stat("Spent this year", data.money(it, 0)) }
                        v.stats.costTotal?.let { Stat("Spent in total", data.money(it, 0)) }
                        v.stats.costPerDistance?.takeIf { it > 0 }?.let { Stat("Cost per ${v.unit}", data.money(it, 2)) }
                    }
                }
            }
        }
        // ------------------------------------------------------------ pinned notes
        val pinned = v.notes.filter { it.pinned }.take(4)
        if (pinned.isNotEmpty()) item(key = "pinned") {
            Column(Modifier.padding(16.dp, 18.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BlockHead("Pinned notes", "All notes") { nav.push(Screen.Records(v.id, "note")) }
                pinned.forEach { n ->
                    GbCard(Modifier.fillMaxWidth(), onClick = { nav.push(Screen.Record(v.id, "note", n.id)) }) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.PushPin, "Pinned", tint = gb.amber, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(n.title.ifBlank { "Note" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            NotePreview(n.text, maxHeight = 84.dp)
                        }
                    }
                }
            }
        }
        // ------------------------------------------------------------ every kind of record
        item(key = "sections") {
            Column(Modifier.padding(16.dp, 18.dp, 16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BlockHead("Records")
                val tiles = buildList {
                    kinds.forEach { k -> add(Tile(k.many, k.icon, if (data.full) v.count(k.name) else null) { nav.push(Screen.Records(v.id, k.name)) }) }
                    add(Tile("Documents", Icons.Outlined.FolderOpen, v.documentCount) { nav.push(Screen.Documents(v.id)) })
                    if (v.canary) add(Tile("CANary", Icons.Outlined.MonitorHeart, null) { nav.push(Screen.Canary(v.id)) })
                }
                tiles.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { t -> SectionTile(t, Modifier.weight(1f)) }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        item(key = "web") {
            Column(Modifier.padding(16.dp, 18.dp, 16.dp, 0.dp)) {
                Hint("Charts, reports, the vehicle's own settings and anything not here yet are on the full page.")
                Spacer(Modifier.height(8.dp))
                QuietButton("Open the full page", icon = Icons.Outlined.Language) { nav.push(Screen.Web("/Vehicle/Index?vehicleId=${v.id}")) }
            }
        }
    }

    if (addSheet) {
        ModalBottomSheet(onDismissRequest = { addSheet = false }, containerColor = gb.surface) {
            Column(Modifier.padding(16.dp, 0.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add to ${v.title}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 6.dp))
                val addable = Kinds.all.filter { k -> writable(k.name) && (kinds.any { it.name == k.name } || k.name == "odometer") }
                addable.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { k -> SectionTile(Tile(k.one, k.icon, null) { addSheet = false; add(k.name) }, Modifier.weight(1f)) }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

private fun serviceResetPrefill(r: com.au12.glovebox.data.GServiceReset, v: GVehicle): JSONObject = JSONObject().apply {
    if (Due.parseDate(r.date) != null) put("date", r.date)
    put("odometer", r.odometer ?: v.odometer)
    put("description", r.description)
    put("notes", "${r.name} reset on the dash, noticed by CANary")
}

private fun fillUpPrefill(f: GFillUp, v: GVehicle): JSONObject = JSONObject().apply {
    if (Due.parseDate(f.date) != null) put("date", f.date)
    put("odometer", f.odometer ?: v.odometer)
    f.estFuel?.let { put("fuelConsumed", it) }
    put("notes", "Fill-up noticed by CANary (${f.from} % to ${f.to} %)" +
        (f.estFuel?.let { "; about $it ${f.estFuelUnit} by the engine's count since the last fill-up" } ?: ""))
}

@Composable
private fun Meta(label: String, value: String, after: String = "") {
    Row {
        Text("$label ", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
        if (after.isNotEmpty()) Text(" $after", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = gb.text2, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End)
    }
}

private class Tile(val label: String, val icon: ImageVector, val count: Int?, val open: () -> Unit)

@Composable
private fun SectionTile(tile: Tile, modifier: Modifier = Modifier) {
    GbCard(modifier.heightIn(min = 86.dp), onClick = tile.open, radius = 14.dp) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(tile.icon, null, tint = gb.text2, modifier = Modifier.size(24.dp))
            Text(tile.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tile.count != null) Text(tile.count.toString(), style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = gb.text3)
        }
    }
}

/**
 * A reminder the way the web's overview shows it: its telltale, when it is due in words, the target it is due
 * at, how far through its interval it is, and a button that logs the work and moves it on.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DueItemRow(d: GDue, v: GVehicle, canLog: Boolean, onOpen: () -> Unit, onLog: () -> Unit, onEditGoal: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(16.dp, 14.dp, 16.dp, 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(d.status.label, d.status)
            if (d.recurring) { Spacer(Modifier.width(8.dp)); Icon(Icons.Outlined.Autorenew, "Repeats", tint = gb.text3, modifier = Modifier.size(17.dp)) }
            if (d.muted) { Spacer(Modifier.width(6.dp)); Icon(Icons.Outlined.NotificationsOff, "Notifications muted", tint = gb.text3, modifier = Modifier.size(17.dp)) }
            if (d.isGoalLine && d.goalName.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(d.goalName, style = MaterialTheme.typography.labelSmall, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).clip(RoundedCornerShape(50)).background(gb.sunken).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Spacer(Modifier.weight(1f))
            if (canLog) {
                Row(Modifier.clip(RoundedCornerShape(9.dp)).background(gb.sunken).clickable(onClick = onLog).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Check, null, tint = gb.text, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Log it", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Row(verticalAlignment = Alignment.Top) {
            Text(d.description, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(Due.headline(d, v.unit), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.End)
                Due.pace(d)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.text3, textAlign = TextAlign.End) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            d.dueOdometer?.let { MetaBit(Icons.Outlined.Speed, "at ${Due.distance(it, v.unit)}") }
            Due.parseDate(d.dueDate)?.let { MetaBit(Icons.Outlined.Event, Due.shortDate(it)) }
            Due.headsUp(d, v.unit)?.let { MetaBit(Icons.Outlined.NotificationsNone, it, blue = true) }
        }
        if (d.isGoalParent) GoalLines(d, v, onEditGoal)
        d.progress?.let { Gauge(it.toFloat(), d.status, d.headsUpMark?.toFloat()) }
    }
}

/** A service goal's lines inside its job's row (0.9): those due with it plainly, later ones with when. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GoalLines(d: GDue, v: GVehicle, onEdit: (() -> Unit)?) {
    val nested = d.goalLines.filter { it.nested }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(Icons.Outlined.Checklist, null, tint = gb.text3, modifier = Modifier.size(16.dp))
        Text(if (nested.isEmpty()) "Goal" else if (d.goalKind == "inspection") "Points" else "With it", style = MaterialTheme.typography.labelMedium, color = gb.text2)
        nested.forEach { line ->
            val text = if (line.dueWith) line.due.description else "${line.due.description} · ${Due.short(line.due, v.unit)}"
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (line.dueWith) gb.text else gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(if (line.dueWith) gb.sunken else androidx.compose.ui.graphics.Color.Transparent)
                    .then(if (line.dueWith) Modifier else Modifier.border(1.dp, gb.line, RoundedCornerShape(7.dp))).padding(horizontal = 7.dp, vertical = 2.dp))
        }
        if (nested.isEmpty()) Text(if (d.goalLines.isEmpty()) "No lines yet" else "Its lines are due sooner and shown on their own", style = MaterialTheme.typography.bodySmall, color = gb.text3)
        if (onEdit != null) Text("Edit", style = MaterialTheme.typography.labelMedium, color = gb.text2,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onEdit).padding(horizontal = 4.dp, vertical = 2.dp))
    }
}

@Composable
private fun MetaBit(icon: ImageVector, text: String, blue: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (blue) gb.blueText else gb.text3, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = if (blue) gb.blueText else gb.text2)
    }
}

@Composable
fun HistoryRow(h: GHistory, v: GVehicle, data: GarageData, onClick: () -> Unit) {
    val kind = Kinds.of(h.kind)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        val (day, year) = Due.monthDay(h.date)
        Column(Modifier.width(54.dp)) {
            Text(day, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), maxLines = 1)
            Text(year, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = gb.text2)
        }
        IconChip(kind.icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(h.description.ifBlank { kind.one }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kind.one + if (h.odometer > 0) ", ${Due.distance(h.odometer, v.unit)}" else "", style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = gb.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (h.files > 0) { Spacer(Modifier.width(8.dp)); Icon(Icons.Outlined.AttachFile, "${h.files} attached", tint = gb.text3, modifier = Modifier.size(16.dp)) }
        val cost = data.money(h.cost?.takeIf { it != 0.0 })
        if (cost.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Text(cost, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")) }
    }
}

@Composable
private fun FillUpCard(f: GFillUp, v: GVehicle, onAdd: () -> Unit) {
    GbCard(Modifier.fillMaxWidth(), color = gb.blueSoft) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.LocalGasStation, null, tint = gb.blueText, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Filled up on ${Due.shortDate(f.date)}?", style = MaterialTheme.typography.titleSmall)
                Text("CANary saw the tank go from ${f.from} % to ${f.to} %${f.odometer?.let { " at ${Due.distance(it, v.unit)}" } ?: ""}" +
                    (f.estFuel?.let { ", about $it ${f.estFuelUnit}" } ?: "") + ". No fuel record yet.",
                    style = MaterialTheme.typography.bodySmall, color = gb.text2)
            }
            TextButton(onClick = onAdd) { Text("Add") }
        }
    }
}

@Composable
private fun ServiceResetCard(r: com.au12.glovebox.data.GServiceReset, v: GVehicle, onAdd: () -> Unit) {
    GbCard(Modifier.fillMaxWidth(), color = gb.blueSoft) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Build, null, tint = gb.blueText, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${r.description} on ${Due.shortDate(r.date)}?", style = MaterialTheme.typography.titleSmall)
                Text("The ${r.name.lowercase()} was reset on the dash${r.odometer?.let { " at ${Due.distance(it, v.unit)}" } ?: ""}. No service record yet.",
                    style = MaterialTheme.typography.bodySmall, color = gb.text2)
            }
            TextButton(onClick = onAdd) { Text("Add") }
        }
    }
}

@Composable
private fun RecallCard(r: com.au12.glovebox.data.GRecall) {
    var open by remember { mutableStateOf(false) }
    GbCard(Modifier.fillMaxWidth(), onClick = { open = !open }, color = gb.amberSoft) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ReportProblem, null, tint = gb.amberText, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Recall: ${r.component}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Less" else "More", tint = gb.text2)
            }
            Text("${r.date} · ${r.campaign}${if (r.parkIt) " · park it until repaired" else ""}", style = MaterialTheme.typography.bodySmall, color = gb.text2)
            androidx.compose.animation.AnimatedVisibility(open) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(r.summary, style = MaterialTheme.typography.bodyMedium)
                    if (r.remedy.isNotBlank()) Text("Remedy: ${r.remedy}", style = MaterialTheme.typography.bodyMedium)
                    Hint("For this model and year; a dealer can tell from the VIN whether it was already done on this car.")
                }
            }
        }
    }
}

/** A note's rich text, cut off softly after a few lines for lists and cards. */
@Composable
fun NotePreview(text: String, maxHeight: androidx.compose.ui.unit.Dp) {
    if (text.isBlank()) return
    val shown = remember(text) { if (text.length > 1500) text.substring(0, 1500) else text }
    Box(Modifier.heightIn(max = maxHeight).clip(RoundedCornerShape(0.dp))) {
        MarkdownText(shown, style = MaterialTheme.typography.bodyMedium.copy(color = gb.text2))
    }
}
