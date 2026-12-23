package com.au12.glovebox.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.au12.glovebox.data.Due
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GDue
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.today
import com.au12.glovebox.sync.SyncWorker
import java.time.LocalDate

/** Every car you can see, with what needs attention first: the same garage as on the web. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GarageScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val garage = Garage.get(ctx)
    val raw by garage.flow.collectAsStateWithLifecycle()
    val error by garage.lastError.collectAsStateWithLifecycle()
    val last by garage.lastSync.collectAsStateWithLifecycle()
    val outbox by Outbox.get(ctx).items.collectAsStateWithLifecycle()
    val work by WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("sync-now").collectAsStateWithLifecycle(emptyList())
    val syncing = work.any { it.state == WorkInfo.State.RUNNING }
    val now = rememberNow()
    val day = remember(now) { LocalDate.now() }
    val data = remember(raw, day) { raw.today(day) }
    val attention = remember(data) { data.attention() }
    val all = remember(data) { data.vehicles.flatMap { it.rows } }
    val car = rememberCarNow()
    val here = if (car.here) car.id else 0

    PullToRefreshBox(isRefreshing = syncing, onRefresh = { SyncWorker.now(ctx) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "head") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(Modifier.size(width = 46.dp, height = 33.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Glovebox", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        IconButton(onClick = { nav.push(Screen.Web("/")) }) { Icon(Icons.Outlined.Language, "Open Glovebox on the web") }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Garage", style = MaterialTheme.typography.displayMedium)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val overdue = all.count { it.status == DueStatus.OVERDUE }
                        val urgent = all.count { it.status == DueStatus.URGENT }
                        val soon = all.count { it.status == DueStatus.SOON }
                        val coming = all.count { it.status == DueStatus.INFO }
                        if (overdue > 0) Tally(DueStatus.OVERDUE, "$overdue overdue")
                        if (urgent > 0) Tally(DueStatus.URGENT, "$urgent urgent")
                        if (soon > 0) Tally(DueStatus.SOON, "$soon due soon")
                        if (coming > 0) Tally(DueStatus.INFO, "$coming coming up")
                        if (overdue + urgent + soon + coming == 0 && data.vehicles.isNotEmpty()) Tally(DueStatus.OK, "Nothing needs attention right now")
                        if (data.vehicles.isNotEmpty()) {
                            Text("${data.vehicles.size} ${if (data.vehicles.size == 1) "vehicle" else "vehicles"}", style = MaterialTheme.typography.bodyLarge, color = gb.text2)
                        }
                    }
                }
            }
            if (error != null) item(key = "offline") {
                Notice("Offline copy${if (last > 0) " from ${relativeTime(last, now)}" else ""}. $error", icon = Icons.Outlined.CloudOff)
            }
            if (outbox.isNotEmpty()) item(key = "outbox") {
                val refused = outbox.count { it.error != null }
                Notice(
                    if (refused > 0) "$refused of ${outbox.size} saved ${if (outbox.size == 1) "record" else "records"} couldn't be sent. See Settings."
                    else "${outbox.size} ${if (outbox.size == 1) "record is" else "records are"} saved on the phone and will go to the server when it can be reached.",
                    icon = Icons.Outlined.CloudUpload, tone = if (refused > 0) DueStatus.URGENT else null,
                )
            }
            if (!data.full && data.vehicles.isNotEmpty()) item(key = "old") {
                Notice("This server runs Glovebox ${data.serverVersion.ifBlank { "0.6 or earlier" }}. Update it to 0.7 for photos, every kind of record and the rest of this app.",
                    icon = Icons.Outlined.SystemUpdateAlt, tone = DueStatus.INFO)
            }
            // a car CANary found: add it, or say which one it is (0.14)
            data.newCars.forEach { c -> item(key = "new-${c.id}") { NewCarCard(c, data) { nav.push(Screen.AddCar(c.id)) } } }
            if (attention.isNotEmpty()) item(key = "attention") {
                Reveal(0) {
                    GbCard(Modifier.fillMaxWidth()) {
                        Column {
                            Text("Needs attention", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp))
                            attention.forEachIndexed { i, (v, d) ->
                                if (i > 0) RowLine()
                                Row(Modifier.fillMaxWidth().clickable { nav.push(Screen.Vehicle(v.id)) }.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Dot(d.status, breathe = true)
                                    Spacer(Modifier.width(8.dp))
                                    VehiclePhoto(v.image, Modifier.size(width = 46.dp, height = 34.dp).clip(RoundedCornerShape(7.dp)), maxPx = 256, iconSize = 18.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(d.description, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(v.name, style = MaterialTheme.typography.bodySmall, color = gb.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Text(Due.headline(d, v.unit), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        color = statusColors(d.status).text, textAlign = TextAlign.End)
                                }
                            }
                        }
                    }
                }
            }
            if (data.vehicles.isEmpty()) item(key = "empty") {
                if (syncing) Hint("Loading your garage…", Modifier.padding(top = 24.dp))
                else if (data.canaryByVin && data.account.canEdit) EmptyState("Your garage is empty", "Add your car: its VIN fills in the rest.") {
                    InkButton("Add a car", icon = Icons.Outlined.Add) { nav.push(Screen.AddCar()) }
                } else EmptyState("Your garage is empty", "Add a vehicle in Glovebox on the web, then pull down to refresh.") {
                    QuietButton("Open Glovebox", icon = Icons.Outlined.Language) { nav.push(Screen.Web("/")) }
                }
            }
            itemsIndexed(data.vehicles, key = { _, v -> v.id }) { i, v -> Reveal(i + 1) { VehicleCard(v, here = v.id == here) { nav.push(Screen.Vehicle(v.id)) } } }
            if (data.vehicles.isNotEmpty() && data.canaryByVin && data.account.canEdit) item(key = "add") {
                QuietButton("Add a car", Modifier.fillMaxWidth(), icon = Icons.Outlined.Add) { nav.push(Screen.AddCar()) }
            }
        }
    }
}

@Composable
private fun Tally(status: DueStatus, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(status)
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = gb.text2)
    }
}

@Composable
private fun VehicleCard(v: GVehicle, here: Boolean = false, onClick: () -> Unit) {
    GbCard(Modifier.fillMaxWidth(), onClick = onClick, radius = 22.dp) {
        Column {
            // a car without a photo gets a lower frame, so two of them don't fill the screen with grey
            Box(Modifier.fillMaxWidth().aspectRatio(if (v.image != null) 16f / 9f else 16f / 6.5f)) {
                VehiclePhoto(v.image, Modifier.fillMaxSize())
                PhotoShade(strong = v.image != null)
                flag(v)?.let { (status, text) -> Pill(text, status, Modifier.align(Alignment.TopStart).padding(12.dp), onPhoto = true) }
                if (here) Pill("You're in it", DueStatus.OK, Modifier.align(Alignment.TopEnd).padding(12.dp), onPhoto = true)
                else if (v.canary) Icon(Icons.Outlined.MonitorHeart, "CANary", tint = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color(0xBB0A0E14), CircleShape).padding(horizontal = 9.dp, vertical = 4.dp).size(16.dp))
                if (v.plateText.isNotBlank()) PlateBadge(v.plateText, Modifier.align(Alignment.BottomStart).padding(12.dp))
                if (v.odometer > 0) Odometer(v.odometer, v.unit, Modifier.align(Alignment.BottomEnd).padding(12.dp), OdoSize.SM, onPhoto = true)
            }
            Column(Modifier.padding(16.dp, 13.dp, 16.dp, 15.dp)) {
                if (v.year > 0) Text(v.year.toString(), style = MaterialTheme.typography.labelMedium, color = gb.text3)
                Text(v.title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(11.dp))
                RowLine()
                Spacer(Modifier.height(10.dp))
                val rows = v.rows
                if (rows.isEmpty()) Text("No reminders yet", style = MaterialTheme.typography.bodyMedium, color = gb.text3)
                rows.take(2).forEach { DueLine(it, v) }
                if (rows.size > 2) Text("and ${rows.size - 2} more", style = MaterialTheme.typography.bodySmall, color = gb.text3, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/** What the card's corner says, as on the web: the worst thing first. */
private fun flag(v: GVehicle): Pair<DueStatus, String>? {
    val rows = v.rows
    val overdue = rows.count { it.status == DueStatus.OVERDUE }
    return when {
        overdue > 0 -> DueStatus.OVERDUE to "$overdue overdue"
        rows.any { it.status == DueStatus.URGENT } -> DueStatus.URGENT to "Urgent"
        rows.any { it.status == DueStatus.SOON } -> DueStatus.SOON to "Due soon"
        rows.any { it.status == DueStatus.INFO } -> DueStatus.INFO to "Coming up"
        rows.isNotEmpty() -> DueStatus.OK to "All good"
        else -> null
    }
}

/** ● Registration ............ overdue by 16 days */
@Composable
fun DueLine(d: GDue, v: GVehicle) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(d.status)
        Spacer(Modifier.width(7.dp))
        Text(d.description, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
        // a service goal's job: how many lines ride along (0.9)
        if (d.nestedLines.isNotEmpty()) {
            Spacer(Modifier.width(5.dp))
            Text("+${d.nestedLines.size}", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = gb.text2,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(gb.sunken).padding(horizontal = 6.dp, vertical = 1.dp))
        }
        Spacer(Modifier.weight(1f).widthIn(min = 8.dp))
        Text(Due.short(d, v.unit), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = gb.text2, maxLines = 1)
    }
}
