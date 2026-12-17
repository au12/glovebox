package com.au12.glovebox.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.LocalGasStation
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.GFile
import com.au12.glovebox.data.GNote
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class VTab(val label: String) { DUE("Due"), NOTES("Notes"), DOCS("Documents"), CANARY("CANary") }

@Composable
fun VehicleScreen(vehicleId: Int) {
    val ctx = LocalContext.current
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val v = data.vehicle(vehicleId) ?: run { Hint("This vehicle is no longer in your garage.", Modifier.padding(16.dp)); return }
    var tab by rememberSaveable(vehicleId) { mutableStateOf(VTab.DUE) }
    var adding by remember { mutableStateOf<AddKind?>(null) }
    var fillUp by remember { mutableStateOf<com.au12.glovebox.data.GFillUp?>(null) }
    var menu by remember { mutableStateOf(false) }
    val tabs = VTab.entries.filter { it != VTab.CANARY || v.canary }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabs.forEach { t -> FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text(t.label) }) }
            }
            when (tab) {
                VTab.DUE -> DueList(v) { f -> fillUp = f; adding = AddKind.FUEL }
                VTab.NOTES -> NotesList(v.notes)
                VTab.DOCS -> DocumentsList(v)
                VTab.CANARY -> CanaryPanel(v)
            }
        }
        if (v.canEdit && tab != VTab.CANARY) {
            Column(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AnimatedVisibility(menu) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SmallAction(Icons.Outlined.LocalGasStation, "Fuel") { menu = false; adding = AddKind.FUEL }
                        SmallAction(Icons.Outlined.Speed, "Odometer") { menu = false; adding = AddKind.ODOMETER }
                        SmallAction(Icons.Outlined.Build, "Service") { menu = false; adding = AddKind.SERVICE }
                    }
                }
                ExtendedFloatingActionButton(onClick = { menu = !menu }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("Add") })
            }
        }
    }
    adding?.let { kind -> QuickAddDialog(v, kind, if (kind == AddKind.FUEL) fillUp else null) { adding = null; fillUp = null } }
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    ExtendedFloatingActionButton(onClick = onClick, icon = { Icon(icon, null) }, text = { Text(label) },
        containerColor = MaterialTheme.colorScheme.secondaryContainer)
}

@Composable
private fun DueList(v: GVehicle, onFillUp: (com.au12.glovebox.data.GFillUp) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (v.canEdit) items(v.fillUps, key = { "fill-" + it.tripId }) { f ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Filled up on ${f.date}?", style = MaterialTheme.typography.titleSmall)
                        Hint("CANary saw the tank go from ${f.from} % to ${f.to} %${f.odometer?.let { " at $it ${unitWord(v)}" } ?: ""}. No fuel record yet.")
                    }
                    androidx.compose.material3.TextButton(onClick = { onFillUp(f) }) { Text("Add") }
                }
            }
        }
        if (v.due.isEmpty()) item { Hint("Nothing due. Reminders you add in Glovebox show up here.") }
        items(v.recalls, key = { "recall-" + it.campaign }) { r ->
            var open by remember { mutableStateOf(false) }
            Card(Modifier.clickable { open = !open }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Recall: ${r.component}", style = MaterialTheme.typography.titleSmall)
                    Hint("${r.date} · ${r.campaign}${if (r.parkIt) " · park it until repaired" else ""}")
                    if (open) {
                        Text(r.summary, style = MaterialTheme.typography.bodySmall)
                        if (r.remedy.isNotBlank()) Text("Remedy: ${r.remedy}", style = MaterialTheme.typography.bodySmall)
                        Hint("For this model and year; a dealer can tell from the VIN whether it was already done on this car.")
                    }
                }
            }
        }
        items(v.due, key = { it.id }) { d ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    DueLine(d, v)
                    if (d.notes.isNotBlank()) Hint(d.notes.take(240), Modifier.padding(start = 18.dp, top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun NotesList(notes: List<GNote>) {
    var open by remember { mutableStateOf<Int?>(null) }
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (notes.isEmpty()) item { Hint("No notes for this vehicle.") }
        items(notes, key = { it.id }) { n ->
            Card(Modifier.clickable { open = if (open == n.id) null else n.id },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (n.pinned) { Icon(Icons.Outlined.PushPin, "Pinned", Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
                        Text(n.title.ifBlank { "Note" }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    }
                    Text(n.text, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (open == n.id) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                    n.files.forEach { f -> FileRow(f) { openDocument(ctx, f) } }
                }
            }
        }
    }
}

@Composable
private fun DocumentsList(v: GVehicle) {
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (v.documents.isEmpty()) item { Hint("No documents attached to this vehicle's records.") }
        items(v.documents, key = { "${it.kind}-${it.recordId}" }) { d ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(d.description.ifBlank { d.kind.replaceFirstChar { it.uppercase() } }, style = MaterialTheme.typography.titleSmall)
                    Hint(listOf(d.kind.replaceFirstChar { it.uppercase() }, d.date).joinToString(" · "))
                    d.files.forEach { f -> FileRow(f) { openDocument(ctx, f) } }
                }
            }
        }
    }
}

@Composable
private fun FileRow(f: GFile, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val local = File(SyncWorker.documentsDir(ctx), f.cacheName()).exists()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (f.name.endsWith(".pdf", true)) Icons.Outlined.Description else Icons.Outlined.AttachFile, null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(f.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (local) Hint("on phone")
    }
}

/** Opens a document from the phone's copy, downloading it first if needed. */
fun openDocument(ctx: Context, f: GFile) {
    val target = File(SyncWorker.documentsDir(ctx), f.cacheName())
    val scope = kotlinx.coroutines.MainScope()
    scope.launch {
        if (!target.exists()) {
            val ok = withContext(Dispatchers.IO) {
                runCatching { GloveboxClient(Settings.get(ctx).current).download(f.url, target) }.isSuccess
            }
            if (!ok) {
                Toast.makeText(ctx, "Couldn't download ${f.name}. Is the phone online?", Toast.LENGTH_LONG).show()
                return@launch
            }
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
        val ext = f.name.substringAfterLast('.', "").lowercase()
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, "No app on this phone opens .$ext files", Toast.LENGTH_LONG).show()
        }
    }
}
