package com.au12.glovebox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.au12.glovebox.data.GDue
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Urgency
import com.au12.glovebox.sync.SyncWorker
import java.text.NumberFormat

/** Every car you can see, what's due on each first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageScreen(onOpen: (GVehicle) -> Unit) {
    val ctx = LocalContext.current
    val garage = Garage.get(ctx)
    val data by garage.flow.collectAsStateWithLifecycle()
    val error by garage.lastError.collectAsStateWithLifecycle()
    val last by garage.lastSync.collectAsStateWithLifecycle()
    val work by WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("sync-now").collectAsStateWithLifecycle(emptyList())
    val syncing = work.any { it.state == WorkInfo.State.RUNNING }
    val now = rememberNow()

    PullToRefreshBox(isRefreshing = syncing, onRefresh = { SyncWorker.now(ctx) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (error != null) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.CloudOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Hint("Offline copy${if (last > 0) " from ${relativeTime(last, now)}" else ""}. $error")
                    }
                }
            }
            if (data.vehicles.isEmpty()) {
                item { Hint(if (syncing) "Loading your garage…" else "No vehicles yet. Add one in Glovebox on the web, then pull down to refresh.") }
            }
            items(data.vehicles, key = { it.id }) { v -> VehicleCard(v) { onOpen(v) } }
        }
    }
}

@Composable
private fun VehicleCard(v: GVehicle, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(v.name, style = MaterialTheme.typography.titleMedium)
                    val sub = listOfNotNull(v.plate.takeIf { it.isNotBlank() },
                        if (v.odometer > 0) "${NumberFormat.getIntegerInstance().format(v.odometer)} ${unitWord(v)}" else null).joinToString(" · ")
                    if (sub.isNotBlank()) Hint(sub)
                }
                if (v.canary) Icon(Icons.Outlined.MonitorHeart, "CANary", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val next = v.due.take(2)
            if (next.isNotEmpty()) {
                Spacer(Modifier.size(10.dp))
                next.forEach { DueLine(it, v) }
                if (v.due.size > 2) Hint("and ${v.due.size - 2} more")
            }
        }
    }
}

@Composable
fun DueLine(d: GDue, v: GVehicle) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(toneOf(d.urgency))
        Spacer(Modifier.width(10.dp))
        Text(d.description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Text(dueWords(d, v), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun toneOf(u: Urgency): Tone = when (u) {
    Urgency.PastDue, Urgency.VeryUrgent -> Tone.BAD
    Urgency.Urgent -> Tone.BUSY
    Urgency.NotUrgent -> Tone.GOOD
}

fun unitWord(v: GVehicle) = if (v.usesHours) "h" else v.odometerUnit

/** "in 12 days", "3 days ago", "in 850 mi", "past due". */
fun dueWords(d: GDue, v: GVehicle): String {
    val nf = NumberFormat.getIntegerInstance()
    val parts = mutableListOf<String>()
    if (d.dueDate != null) parts += when {
        d.dueDays > 1 -> "in ${d.dueDays} days"
        d.dueDays == 1 -> "tomorrow"
        d.dueDays == 0 -> "today"
        d.dueDays == -1 -> "yesterday"
        else -> "${-d.dueDays} days ago"
    }
    if (d.dueOdometer != null) parts += if (d.dueDistance >= 0) "in ${nf.format(d.dueDistance)} ${unitWord(v)}" else "${nf.format(-d.dueDistance)} ${unitWord(v)} over"
    return parts.joinToString(" or ").ifBlank { if (d.urgency == Urgency.PastDue) "past due" else "" }
}
