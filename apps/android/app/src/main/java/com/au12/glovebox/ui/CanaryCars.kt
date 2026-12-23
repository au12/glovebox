package com.au12.glovebox.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.canary.Carried
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.data.GCanaryHome
import com.au12.glovebox.data.GStay
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A device in one of the cars, as the list names it: by its car. */
data class CarDevice(
    /** Its Bluetooth address; the list's own key for the dongle; empty for a CANary this phone isn't connected to yet. */
    val key: String,
    /** CANary's own id, for one to connect to. */
    val device: String,
    val car: String,
    val what: String,
    val tone: Tone,
)

/** What a CANary's link says in the list. */
private fun linkWords(l: LinkState?, data: GarageData): Pair<String, Tone> = when (l) {
    is LinkState.Ready -> "connected" to Tone.GOOD
    is LinkState.Elsewhere -> "${data.phoneWithCanary(l.by)} has it for this drive" to Tone.GOOD
    is LinkState.Refused -> "needs its code" to Tone.BAD
    LinkState.Pairing -> "signing in" to Tone.BUSY
    is LinkState.Failed -> if (l.stuck) "needs a look" to Tone.BAD else "connects by itself in the car" to Tone.IDLE
    else -> "connects by itself in the car" to Tone.IDLE
}

/** A line that goes on after a name: small to begin with, unless it begins with a name itself. */
fun goingOn(line: String): String = if (listOf("Bluetooth", "CANary", "Glovebox", "Android").any { line.startsWith(it) }) line else line.replaceFirstChar { it.lowercase() }

/** The CANarys of the garage's cars: those this phone is connected to, then those it isn't yet. */
fun carDevices(s: SettingsSnapshot, data: GarageData, carried: List<Carried>, states: Map<String, LinkState>): List<CarDevice> =
    s.canaries.map { p ->
        val c = carried.firstOrNull { it.device == p.device }
        val (what, tone) = linkWords(states[p.mac], data)
        CarDevice(p.mac, p.device, c?.let { x -> x.vehicleName.takeIf { x.vehicleId > 0 }?.ifBlank { null } ?: x.newCarName.ifBlank { null } } ?: p.name, "CANary · $what", tone)
    } + data.vehicles.filter { v -> v.canEdit && v.canaryDevice?.let { d -> !d.onPhone && d.id.isNotBlank() && s.canaries.none { it.device == d.id } } == true }
        .map { v -> CarDevice("", v.canaryDevice!!.id, v.name, "CANary · this phone isn't connected to it yet", Tone.IDLE) }

@Composable
fun CarDeviceListRow(d: CarDevice, on: Boolean, onPick: () -> Unit, onConnect: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { if (d.key.isEmpty()) onConnect() else onPick() }.heightIn(min = 60.dp).padding(start = 16.dp, end = if (d.key.isEmpty()) 6.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(d.car, style = MaterialTheme.typography.bodyLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(d.tone, 7)
                Spacer(Modifier.width(6.dp))
                Text(d.what, style = MaterialTheme.typography.bodySmall, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (d.key.isEmpty()) TextButton(onClick = onConnect) { Text("Connect") }
        else if (on) Icon(Icons.Outlined.Check, "Shown", tint = gb.green)
    }
}

private val DAY = DateTimeFormatter.ofPattern("MMM d, yyyy")
private val DAY_THIS_YEAR = DateTimeFormatter.ofPattern("MMM d")

/** "since Dec 12", "Sep 3 to Dec 12": when a CANary was in a car. */
fun stayDates(s: GStay, today: LocalDate = LocalDate.now()): String {
    fun day(at: Long) = Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault()).toLocalDate().let { d -> (if (d.year == today.year) DAY_THIS_YEAR else DAY).format(d) }
    return if (s.to <= 0) "since ${day(s.from)}" else day(s.from).let { a -> day(s.to).let { b -> if (a == b) a else "$a to $b" } }
}

/** The row "Where it has been", and what it opens: every car a CANary was in, the newest first. */
@Composable
fun StaysRow(home: GCanaryHome) {
    var open by remember { mutableStateOf(false) }
    val now = home.stays.firstOrNull { it.to <= 0 }
    NavRow(Icons.Outlined.History, "Where it has been", if (home.stays.size == 1 && now != null) "Here ${stayDates(now)}" else "${home.stays.map { it.vehicleId }.distinct().size} cars", chevron = false) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Where it has been") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) { StaysList(home) }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
    )
}

@Composable
fun StaysList(home: GCanaryHome) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    home.stays.forEach { s ->
        Row {
            StatusDot(if (s.to <= 0) Tone.GOOD else Tone.IDLE, 9, Modifier.padding(top = 6.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(s.car.ifBlank { "A car that isn't in the garage" }, style = MaterialTheme.typography.titleSmall)
                Text(listOf(stayDates(s), s.said).filter { it.isNotBlank() }.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = gb.text2)
            }
        }
    }
    Text("Each drive is in Glovebox under the car it was made in, wherever CANary is now.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
}

/** Whose drives those with this phone are: the name in the mileage log. */
@Composable
fun DriverRow(data: GarageData) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val phone = remember { Settings.get(ctx).phoneName }
    val name = data.canaryPhones[phone] ?: return // not before a drive has come with this phone
    var open by remember { mutableStateOf(false) }
    NavRow(Icons.Outlined.PersonOutline, "Driver with this phone", name.ifBlank { "Not named yet" }, chevron = false) { open = true }
    if (open) {
        var text by remember { mutableStateOf(name) }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) open = false },
            title = { Text("Who drives with this phone?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("The mileage log puts this name on every drive that had this phone along. One drive can still be changed in the log.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                    OutlinedTextField(text, { text = it.take(60) }, label = { Text("Name") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && text.trim() != name, onClick = {
                    scope.launch {
                        busy = true
                        val r = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).namePhone(phone, text.trim()) } }
                        busy = false
                        r.onSuccess { Garage.get(ctx).setDriver(phone, it); SyncWorker.now(ctx); open = false }
                            .onFailure { Toast.makeText(ctx, (it as? GloveboxClient.HttpError)?.message ?: "The server couldn't be reached. Try again when you're online.", Toast.LENGTH_LONG).show() }
                    }
                }) { Text(if (busy) "Saving…" else "Save") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("Cancel") } },
        )
    }
}

/** Says where a CANary is, and what the server made of it. */
fun chooseCar(ctx: android.content.Context, device: String, vehicleId: Int, name: String) =
    Carrier.choose(ctx, device, vehicleId, name) { why -> if (why != null) Toast.makeText(ctx, why, Toast.LENGTH_LONG).show() }
