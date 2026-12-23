package com.au12.glovebox.ui

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.canary.Blocked
import com.au12.glovebox.canary.CanarySetup
import com.au12.glovebox.canary.Carried
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Checkup
import com.au12.glovebox.canary.Drive
import com.au12.glovebox.canary.Facts
import com.au12.glovebox.canary.Fix
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.canary.Stage
import com.au12.glovebox.canary.Verdict
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GCanaryDevice
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.debug.FactsNow
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.service.TripService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How things stand with the CANary the screens show, kept current: its link, what is moving, and what the server says. */
@Composable
fun rememberFacts(): Facts {
    val ctx = LocalContext.current
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val collecting by CanaryLinkService.collecting.collectAsStateWithLifecycle()
    val delivery by Carrier.delivery.collectAsStateWithLifecycle()
    val carried by Carrier.store(ctx).flow.collectAsStateWithLifecycle()
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val live by LiveStatus.flow.collectAsStateWithLifecycle()
    val trip by TripStore.get(ctx).flow.collectAsStateWithLifecycle()
    val now = rememberNow()
    var asked by remember(s.canaryMac, s.baseUrl) { mutableStateOf(FactsNow.Asked()) }
    LaunchedEffect(s.canaryMac, s.signedIn, link is LinkState.Ready, delivery.busy) {
        while (true) { asked = FactsNow.ask(ctx); delay(15_000) }
    }
    return remember(link, collecting, delivery, carried, s, live, trip, now, asked) { FactsNow.now(ctx, asked) }
}

/** What a CANary's row says in one line, wherever it is listed. */
fun canaryLine(f: Facts): Pair<String, Tone> {
    val c = f.copying
    Checkup.problem(f)?.takeIf { it.verdict == Verdict.BAD }?.let { return it.text.removeSuffix(".") to Tone.BAD }
    return when {
        c != null && c.drive.isNotEmpty() && c.have < c.size && !c.recording -> "Copying a drive, ${100 * c.have / c.size.coerceAtLeast(1)}%" to Tone.BUSY
        f.link is LinkState.Elsewhere -> "${f.elsewhere} has it for this drive" to Tone.GOOD
        f.onPhone > 0 -> "${f.onPhone} ${if (f.onPhone == 1) "drive" else "drives"} on this phone, " + (if (f.online) "on the way to Glovebox" else "waiting for internet") to Tone.BUSY
        f.link is LinkState.Ready && c?.driving == true -> "Connected, recording this drive" to Tone.GOOD
        f.link is LinkState.Ready && f.onCanary > 0 -> "Connected, ${f.onCanary} ${if (f.onCanary == 1) "drive" else "drives"} to go" to Tone.BUSY
        f.link is LinkState.Ready -> "Connected, every drive is in Glovebox" to Tone.GOOD
        f.link == LinkState.Pairing -> "Signing in" to Tone.BUSY
        f.seenAgoS == null -> "Connects in the car" to Tone.IDLE
        else -> "Connects by itself in the car" to Tone.GOOD
    }
}

/** Android's question whether Bluetooth may go on; without the permission to ask it, Android's page for it. */
@android.annotation.SuppressLint("MissingPermission")
private fun switchBluetoothOn(ctx: android.content.Context) {
    runCatching { ctx.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        .onFailure { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } }
}

/** Does what a check's button says. */
@Composable
fun rememberFixer(activity: MainActivity?, onPair: () -> Unit, onOpenCanary: () -> Unit, onAccount: () -> Unit, onChooseCar: () -> Unit, onAddCar: () -> Unit): (Fix) -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    return { fix ->
        when (fix) {
            Fix.PERMISSION -> activity?.requestPermissions()
            Fix.BLUETOOTH -> switchBluetoothOn(ctx)
            Fix.PAIR, Fix.CODE, Fix.SET_UP -> onPair()
            Fix.CONNECT -> if (Settings.get(ctx).current.canaries.isEmpty()) TripService.start(ctx, "manual connect") else CanaryPairing.retry(ctx, null)
            Fix.ENABLE -> scope.launch { CanarySetup.enableOnServer(ctx); Carrier.retry(ctx) }
            Fix.SIGN_IN -> onAccount()
            Fix.CHOOSE_CAR -> onChooseCar()
            Fix.ADD_CAR -> onAddCar()
            Fix.TAKE -> CanaryLinkService.take(ctx)
            Fix.BATTERY -> runCatching {
                @android.annotation.SuppressLint("BatteryLife")
                val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${ctx.packageName}"))
                ctx.startActivity(i)
            }
            Fix.UPDATE -> onOpenCanary()
            Fix.RETRY -> { Carrier.retry(ctx); CanaryLinkService.poke(); com.au12.glovebox.upload.UploadWorker.enqueue(ctx, "check"); PhoneCanary.start(ctx) }
            Fix.AUTOMATE -> Unit // iPhone only
            Fix.NONE -> Unit
        }
    }
}

fun fixLabel(fix: Fix): String? = when (fix) {
    Fix.PERMISSION -> "Allow"
    Fix.BLUETOOTH -> "Switch it on"
    Fix.PAIR -> "Add it"
    Fix.CODE -> "Enter its code"
    Fix.CONNECT -> "Look for it now"
    Fix.SET_UP -> "Set it up again"
    Fix.ENABLE -> "Switch CANary on"
    Fix.SIGN_IN -> "Sign in"
    Fix.CHOOSE_CAR -> "Choose the car"
    Fix.ADD_CAR -> "Add the car"
    Fix.TAKE -> "Use this phone instead"
    Fix.BATTERY -> "Allow"
    Fix.UPDATE -> "Open CANary"
    Fix.RETRY -> "Try now"
    Fix.AUTOMATE, Fix.NONE -> null
}

// ------------------------------------------------------------------- the CANary page

/** The CANary page, once one is paired: where the drives are, what is in the way if anything, and the car it is in. */
@Composable
fun CanaryPage(activity: MainActivity?, onOpenCanary: () -> Unit, onSetUp: () -> Unit, onForgotten: () -> Unit, onCheck: () -> Unit, onAccount: () -> Unit, onAddCar: (Int) -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    if (s.canaryMac == null) {
        SetupCard(Icons.Outlined.MonitorHeart, "No CANary on this phone", "Set one up in a few steps, in the car.") {
            InkButton("Set up CANary", Modifier.fillMaxWidth(), onClick = onSetUp)
        }
        return
    }
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val carried by Carrier.store(ctx).flow.collectAsStateWithLifecycle()
    val facts = rememberFacts()
    var choosing by remember { mutableStateOf(false) }
    val device = s.canaries.firstOrNull { it.mac == s.canaryMac }?.device.orEmpty()
    val fixer = rememberFixer(activity, onPair = onSetUp, onOpenCanary = onOpenCanary, onAccount = onAccount, onChooseCar = { choosing = true },
        onAddCar = { onAddCar(carried.firstOrNull { it.device == device }?.newCar ?: 0) })

    CanaryBody(facts, s.canaryName ?: "CANary", carried.firstOrNull { it.device == device }, data, onOpenCanary, onConnect = { CanaryPairing.retry(ctx, null) }, onCheck, fixer, onChooseCar = { choosing = true })

    if (facts.link is LinkState.Refused) CodeCard(s.canaryName)
    WifiGroup(facts, carried.firstOrNull { it.device == device }?.vehicleId ?: s.vehicleId)

    var confirmForget by remember { mutableStateOf(false) }
    TextButton(onClick = { confirmForget = true }) { Text("Forget this CANary", color = gb.redText) }
    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false },
        title = { Text("Forget this CANary?") },
        text = { Text("The phone stops connecting to it. CANary goes on recording; set it up again any time. Drives already on the phone still go to Glovebox.") },
        confirmButton = { TextButton(onClick = { confirmForget = false; CanaryPairing.forget(ctx); if (Settings.get(ctx).current.canaryMac == null) onForgotten() }) { Text("Forget") } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Keep") } },
    )
    if (choosing) CarDialog(data, onDismiss = { choosing = false }) { id, name ->
        choosing = false
        if (device.isNotBlank()) chooseCar(ctx, device, id, name)
        if (s.vehicleId <= 0) data.vehicle(id)?.let { chooseVehicle(ctx, it.id, it.name, it.odometerUnit) }
    }
}

/** The page's own content, from what is known: drawn the same for real and in the screenshots. */
@Composable
fun CanaryBody(f: Facts, name: String, c: Carried?, data: GarageData, onOpenCanary: () -> Unit, onConnect: () -> Unit, onCheck: () -> Unit, onFix: (Fix) -> Unit, onChooseCar: () -> Unit) {
    val now = rememberNow()
    val canary = Checkup.run(f).first { it.title == "CANary" }
    val problem = Checkup.problem(f)?.takeIf { it.fix != Fix.CODE }
    val home = c?.device?.let { data.canary(it) }
    val car = c?.vehicleId?.takeIf { it > 0 }?.let { data.vehicle(it) }

    problem?.let { p ->
        SetupCard(Icons.Outlined.ReportProblem, p.title, p.text) {
            fixLabel(p.fix)?.let { InkButton(it, Modifier.fillMaxWidth()) { onFix(p.fix) } }
        }
    }

    if (f.link is LinkState.Elsewhere) ElsewhereCard(f.elsewhere) { onFix(Fix.TAKE) }

    GbCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.MonitorHeart, size = 40.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text((f.link as? LinkState.Ready)?.name?.ifBlank { null } ?: name, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.Top) {
                        StatusDot(when (canary.verdict) { Verdict.GOOD -> Tone.GOOD; Verdict.BAD -> Tone.BAD; Verdict.UNKNOWN -> Tone.IDLE; else -> Tone.BUSY }, 8, Modifier.padding(top = 5.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (f.link is LinkState.Elsewhere) "With another phone for this drive" else canary.text, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                    }
                }
            }
            RouteStrip(f)
            // its pages are the phone's that has it
            if (f.link !is LinkState.Elsewhere) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkButton("Open CANary", Modifier.weight(1f), icon = Icons.Outlined.MonitorHeart, onClick = onOpenCanary)
                if (f.link !is LinkState.Ready) QuietButton("Connect now", Modifier.weight(1f), icon = Icons.Outlined.Refresh, onClick = onConnect)
            }
        }
    }

    val drives = c?.drives.orEmpty()
    if (drives.isNotEmpty()) SettingsGroup("Latest drives") {
        val km = car?.odometerUnit == "km"
        drives.take(6).forEachIndexed { i, d ->
            if (i > 0) RowLine()
            DriveRow(d, f, km, now, car?.name.orEmpty())
        }
    }

    SettingsGroup("Details") {
        val at = car?.name ?: f.carName.ifBlank { f.newCar?.let { n -> n.ifBlank { "A car" } + ", not in your garage yet" } ?: if (c == null) "Known once it has connected" else if (f.byVin && !f.heard) "Glovebox tells from its VIN" else "Choose the car" }
        val byVin = car != null && f.byVin && f.carHow == "vin"
        NavRow(Icons.Outlined.DirectionsCar, "The car it's in", if (byVin) "$at, by its VIN" else at,
            if (car == null && c != null && f.carName.isBlank() && f.newCar == null) Tone.BAD else null, chevron = false) { if (c != null) onChooseCar() }
        if (home != null && home.stays.isNotEmpty()) {
            RowLine()
            StaysRow(home)
        }
        if (data.canaryPhones.isNotEmpty()) {
            RowLine()
            DriverRow(data)
        }
        car?.canaryDevice?.takeIf { it.odometer > 0 }?.let { dev ->
            RowLine()
            InfoRow("Odometer", if (dev.recordsOdometer) canaryOdometerText(dev, car.odometerUnit, now) ?: "" else "Not recorded (switched off for this car)", if (dev.recordsOdometer) Tone.GOOD else Tone.BUSY)
        }
        if (f.firmware.isNotBlank()) {
            RowLine()
            InfoRow("Firmware", f.firmware, if (Checkup.run(f).any { it.fix == Fix.UPDATE }) Tone.BUSY else Tone.GOOD)
        }
        RowLine()
        NavRow(Icons.Outlined.TaskAlt, "Check everything", "Each step of a drive's way to Glovebox", onClick = onCheck)
    }
}

/** CANary → this phone → Glovebox: how many drives are where, and the one that is moving. */
@Composable
private fun RouteStrip(f: Facts) {
    @Composable
    fun place(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, count: String, what: String, modifier: Modifier) =
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = gb.text2, modifier = Modifier.size(22.dp))
            Text(title, style = MaterialTheme.typography.labelMedium, color = gb.text3, modifier = Modifier.padding(top = 2.dp))
            Text(count, style = MaterialTheme.typography.titleLarge)
            Text(what, style = MaterialTheme.typography.bodySmall, color = gb.text2, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    val c = f.copying
    val copying = c != null && c.drive.isNotEmpty() && c.size > 0 && c.have < c.size && !c.recording
    val d = f.delivery
    Column(Modifier.fillMaxWidth().background(gb.sunken, MaterialTheme.shapes.medium).padding(horizontal = 10.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            place(Icons.Outlined.MonitorHeart, "CANary", "${f.onCanary}", "to copy", Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, "then", tint = if (copying) gb.amber else gb.text3, modifier = Modifier.size(20.dp))
            place(Icons.Outlined.PhoneAndroid, "This phone", "${f.onPhone}", "to deliver", Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, "then", tint = if (d.busy) gb.amber else gb.text3, modifier = Modifier.size(20.dp))
            place(Icons.Outlined.CloudDone, "Glovebox", f.inGlovebox?.toString() ?: "–", if (f.inGlovebox == 1) "drive" else "drives", Modifier.weight(1f))
        }
        if (copying) Moving("Copying from CANary", c!!.have, c.size, if (c.bytesPerS > 0) "${c.bytesPerS / 1024} KB/s" else null)
        if (d.busy && d.size > 0) Moving("Sending to Glovebox", d.sent, d.size, null)
        if (c?.driving == true && !copying) Text("This drive is recorded and copied as you go.", style = MaterialTheme.typography.bodySmall, color = gb.text2, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

@Composable
private fun Moving(what: String, done: Long, all: Long, speed: String?) = Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row {
        Text(what, style = MaterialTheme.typography.bodySmall, color = gb.text2, modifier = Modifier.weight(1f))
        Text("${100 * done / all.coerceAtLeast(1)}%" + (speed?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = gb.text2)
    }
    LinearProgressIndicator(progress = { (done.toFloat() / all.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = gb.amber, trackColor = gb.line)
}

@Composable
private fun DriveRow(d: Drive, f: Facts, km: Boolean, now: Long, car: String) {
    val when_ = if (d.start <= 0) "Date not known yet" else {
        val t = Date(d.start * 1000)
        if (now - t.time < 6 * 86_400_000L) SimpleDateFormat("EEEE HH:mm", Locale.getDefault()).format(t) else SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(t)
    }
    val far = if (km) "%.1f km".format(d.km) else "%.1f mi".format(d.km * 0.621371)
    val moving = f.copying?.takeIf { it.drive == d.id && it.size > 0 }
    val (text, tone) = when {
        d.stage == Stage.DELIVERED -> (if (d.wentTo.isNotBlank() && car.isNotBlank() && d.wentTo != car) "Went to the ${d.wentTo}" else "In Glovebox") to Tone.GOOD
        d.recording -> "Recording" to Tone.BUSY
        d.stage == Stage.HERE && f.delivery.busy && f.delivery.drive == d.id && f.delivery.size > 0 -> "Sending, ${100 * f.delivery.sent / f.delivery.size}%" to Tone.BUSY
        d.stage == Stage.HERE && d.error.isNotBlank() -> d.error to (if (d.tries == 0) Tone.BUSY else Tone.BAD) // someone else sending it is nothing wrong
        d.stage == Stage.HERE -> "On this phone" to Tone.BUSY
        moving != null -> "Copying, ${100 * moving.have / moving.size}%" to Tone.BUSY
        d.have > 0 && d.size > 0 -> "${100 * d.have / d.size}% copied" to Tone.BUSY
        else -> "On CANary" to Tone.IDLE
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(when_, style = MaterialTheme.typography.bodyMedium)
            Text("$far, ${(d.durationS + 30) / 60} min", style = MaterialTheme.typography.bodySmall, color = gb.text2)
        }
        StatusDot(tone, 8)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 200.dp))
    }
}

@Composable
private fun CarDialog(data: GarageData, onDismiss: () -> Unit, onPick: (Int, String) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Which car is it in?") },
    text = {
        Column {
            Text(if (data.canaryByVin) "Glovebox goes by the VIN the car says, so this is only needed when it says none, or when Glovebox has it wrong. That VIN is then this car's, and its drives move along."
                else "Its drives and odometer go to this car.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            data.vehicles.forEach { v ->
                Row(Modifier.fillMaxWidth().clickable { onPick(v.id, v.name) }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.DirectionsCar, null, tint = gb.text2)
                    Spacer(Modifier.width(12.dp))
                    Text(v.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
            if (data.vehicles.isEmpty()) Text("No cars on this phone yet. Sync first.", style = MaterialTheme.typography.bodyMedium)
        }
    },
    confirmButton = {},
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

/** For a CANary that already belongs to another phone. */
@Composable
private fun CodeCard(name: String?) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    SetupCard(Icons.Outlined.ReportProblem, "CANary wants its code",
        "It already belongs to a phone, so another one shows it knows the code. Glovebox fills it in by itself as soon as the first phone has brought a check-in; you can also type it. It's on the web under Admin › CANary, " +
            "or on the first phone: Open CANary, then Settings › Phone app.") {
        CodeField(code) { code = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InkButton("Pair", Modifier.weight(1f), enabled = code.length == 6) { CanaryPairing.retry(ctx, code) }
            QuietButton("Try again", Modifier.weight(1f), icon = Icons.Outlined.Refresh) { CanaryPairing.retry(ctx, null) }
        }
    }
}

@Composable
private fun CodeField(code: String, onChange: (String) -> Unit) = OutlinedTextField(code, { v -> onChange(v.filter(Char::isDigit).take(6)) }, label = { Text("6-digit code") }, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())

/** CANary's own Wi-Fi, set from the phone. Not needed: it is for drives that should reach Glovebox with no phone around. */
@Composable
private fun WifiGroup(f: Facts, vehicleId: Int) {
    val ctx = LocalContext.current
    val ready = f.link is LinkState.Ready
    val scope = rememberCoroutineScope()
    var networks by remember { mutableStateOf<List<String>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var ssid by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready) {
        networks = if (ready) CanarySetup.wifiNetworks() else null
        if (ready) CanarySetup.ownWay(ctx, vehicleId)
    }
    SettingsGroup("CANary's own Wi-Fi (optional)") {
        val n = networks
        when {
            n == null -> InfoRow("Networks", "Shown while connected", Tone.IDLE)
            n.isEmpty() -> InfoRow("None", "The phone brings the drives", Tone.GOOD)
            else -> n.forEachIndexed { i, name -> if (i > 0) RowLine(); InfoRow(name, "Saved", Tone.GOOD) }
        }
        if (ready) {
            RowLine()
            NavRow(Icons.Outlined.Wifi, "Add your home Wi-Fi", "Then drives also reach Glovebox without the phone") { error = null; adding = true }
        }
    }
    if (adding) AlertDialog(
        onDismissRequest = { if (!busy) adding = false },
        title = { Text("Add a Wi-Fi network") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("CANary joins it whenever it's in range, like your home network.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                OutlinedTextField(ssid, { ssid = it.take(32) }, label = { Text("Network name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pass, { pass = it.take(64) }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.redText) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && ssid.isNotBlank() && (pass.isEmpty() || pass.length >= 8), onClick = {
                scope.launch {
                    busy = true
                    error = CanarySetup.addWifi(ssid.trim(), pass) ?: CanarySetup.ownWay(ctx, vehicleId)
                    busy = false
                    networks = CanarySetup.wifiNetworks() ?: networks
                    if (error == null) { adding = false; ssid = ""; pass = "" }
                }
            }) { Text(if (busy) "Saving…" else "Save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { adding = false }) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------- setting it up

/** Setting a CANary up: find it, and the rest happens by itself. A step only asks when it can't know. */
@Composable
fun CanarySetupFlow(activity: MainActivity, onOpenCanary: () -> Unit, onDone: () -> Unit, onAddCar: (Int) -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val carried by Carrier.store(ctx).flow.collectAsStateWithLifecycle()
    val delivery by Carrier.delivery.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    val scope = rememberCoroutineScope()
    var enableError by remember { mutableStateOf<String?>(null) }
    var enabling by remember { mutableStateOf(false) }
    var old by remember { mutableStateOf<OldWay>(OldWay.Idle) }

    val ready = link as? LinkState.Ready
    val c = ready?.let { r -> carried.firstOrNull { it.device == r.deviceId } }
    val found = s.canaryMac != null
    // in the garage, or found by its VIN and not in it yet: then there is a car to add, not one to choose
    val newCar = c?.newCar?.takeIf { it != 0 && c.vehicleId <= 0 }
    val carKnown = (c?.vehicleId ?: 0) > 0 || newCar != null
    val heard = if (ready?.collects == false) old == OldWay.Heard else c?.checkinDelivered == true
    // Glovebox tells the car from its VIN (0.14): hearing from it and knowing the car are one step
    val byVin = data.canaryByVin && ready?.collects != false

    // The phone's own car follows, if it has none yet
    LaunchedEffect(c?.vehicleId) {
        val id = c?.vehicleId ?: return@LaunchedEffect
        if (id > 0 && s.vehicleId <= 0) data.vehicle(id)?.let { chooseVehicle(ctx, it.id, it.name, it.odometerUnit) }
    }
    // A CANary from before 0.8 sends by itself, so it has to be told where to
    LaunchedEffect(ready?.deviceId, ready?.collects, c?.vehicleId) {
        if (ready != null && !ready.collects && (c?.vehicleId ?: 0) > 0) old = oldWay(ctx, c!!.vehicleId) { old = it }
    }

    Hint("CANary is a small device in the car's OBD port (a WiCAN Pro with CANary's firmware). It records the odometer and every drive and watches for problems, " +
        "with any phone in the car or none. Once it's paired, this phone connects to it by itself in the car, collects its drives and brings them to Glovebox.")

    Step(1, "Find CANary", done = found, current = !found, summary = s.canaryName) {
        val btOn = remember(perms) { runCatching { ctx.getSystemService(BluetoothManager::class.java).adapter.isEnabled }.getOrDefault(true) }
        Bullet("Plug CANary into the car's OBD port and switch the ignition on.")
        Bullet("Stay in or next to the car with this phone.")
        if (!btOn) Notice("Bluetooth is off. Switch it on first.", icon = Icons.Outlined.Bluetooth, tone = DueStatus.URGENT)
        InkButton("Look for CANary", Modifier.fillMaxWidth(), icon = Icons.Outlined.Bluetooth, enabled = perms) { activity.canaryPairing.start(null) }
        if (!perms) PermissionHint(activity)
        Hint("Android shows the CANary it finds; tap it. Nothing there? Check that its light is on.")
    }

    Step(2, "Connect", done = ready != null, current = found && ready == null, summary = ready?.let { it.name.ifBlank { null } ?: s.canaryName }) {
        when (val st = link) {
            is LinkState.Refused -> {
                Notice(st.reason + ".", icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON)
                CodeCard(s.canaryName)
            }
            is LinkState.Elsewhere -> {
                Text("This phone is set up: it goes along from now on. ${data.phoneWithCanary(st.by)} has CANary right now, and it talks to one phone at a time.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                InkButton("Done", Modifier.fillMaxWidth(), onClick = onDone)
                QuietButton("Use this phone instead", Modifier.fillMaxWidth()) { CanaryLinkService.take(ctx) }
            }
            is LinkState.Failed -> if (st.stuck) {
                Notice(st.reason, icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
                QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh) { CanaryPairing.retry(ctx, null) }
            } else Busy("Looking for it. Is the ignition on?")
            else -> Busy(if (st == LinkState.Pairing) "Signing in…" else "Connecting… Android may ask to pair with ${s.canaryName ?: "CANary"}: tap Pair.")
        }
    }

    val carSummary = when {
        c == null -> null
        newCar != null -> "${c.newCarName.ifBlank { "A new car" }}, not in your garage yet"
        c.vehicleId <= 0 -> null
        else -> (data.vehicle(c.vehicleId)?.name ?: c.vehicleName).let { n -> if (c.picked) n else if (c.how == "vin") "$n, by its VIN" else "$n, by itself" }
    }
    val chooseIt: @Composable ColumnScope.() -> Unit = {
        Text("Which car is it plugged into? Glovebox couldn't tell from the car's VIN.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
        var open by remember { mutableStateOf(false) }
        Box {
            InkButton(if (data.vehicles.isEmpty()) "Sync first" else "Choose the car", Modifier.fillMaxWidth(), enabled = data.vehicles.isNotEmpty()) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                data.vehicles.forEach { v -> DropdownMenuItem(text = { Text(v.name) }, onClick = { open = false; ready?.let { chooseCar(ctx, it.deviceId, v.id, v.name) } }) }
            }
        }
    }
    val hearIt: @Composable ColumnScope.() -> Unit = {
        when {
            delivery.blocked == Blocked.CANARY_OFF || old is OldWay.Off -> {
                val may = data.account.owner || (old as? OldWay.Off)?.canEnable == true
                Notice(if (may) "CANary is switched off on your Glovebox server, so it takes no drives yet. You're the owner account: switch it on from here."
                    else "CANary is switched off on this Glovebox server. Ask whoever runs it to switch it on (on the web, Admin › CANary).", icon = Icons.Outlined.PowerSettingsNew, tone = DueStatus.SOON)
                if (may) InkButton("Switch CANary on", Modifier.fillMaxWidth(), icon = Icons.Outlined.PowerSettingsNew, busy = enabling) {
                    scope.launch {
                        enabling = true
                        enableError = CanarySetup.enableOnServer(ctx)
                        enabling = false
                        Carrier.retry(ctx)
                        if (ready?.collects == false) old = oldWay(ctx, c!!.vehicleId) { old = it }
                    }
                } else QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh) { Carrier.retry(ctx) }
                enableError?.let { Notice(it, icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT) }
            }
            delivery.blocked == Blocked.OFFLINE -> {
                Notice("The phone can't reach your server right now${if (delivery.detail.isBlank()) "" else " (${delivery.detail})"}. What CANary has is on the phone and goes as soon as it can. You're done here.",
                    icon = Icons.Outlined.CloudDone, tone = DueStatus.INFO)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkButton("Try now", Modifier.weight(1f), icon = Icons.Outlined.Refresh) { Carrier.retry(ctx) }
                    QuietButton("Finish", Modifier.weight(1f), onClick = onDone)
                }
            }
            delivery.blocked == Blocked.NOT_ALLOWED -> Notice("Your account can see this car but not add to it. Ask for the Editor role.", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
            delivery.blocked == Blocked.SIGNED_OUT -> Notice("This phone is signed out of Glovebox. Sign in again first.", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
            old is OldWay.Failed -> {
                Notice((old as OldWay.Failed).why, icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON)
                QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh) { scope.launch { old = oldWay(ctx, c!!.vehicleId) { old = it } } }
            }
            else -> Busy((old as? OldWay.Working)?.line ?: "Bringing its first check-in to Glovebox…")
        }
    }
    if (byVin) Step(3, "Glovebox knows the car", done = heard && carKnown, current = ready != null && !(heard && carKnown), summary = carSummary) { if (heard) chooseIt() else hearIt() }
    else {
        Step(3, "The car", done = ready != null && carKnown, current = ready != null && !carKnown, summary = carSummary) { chooseIt() }
        Step(4, "Glovebox hears from it", done = heard, current = ready != null && carKnown && !heard, summary = if (heard) "Just now" else null) { hearIt() }
    }

    if (heard && carKnown && ready != null) {
        SetupCard(Icons.Outlined.Check, "It works",
            "Nothing else to set up. In the car the phone connects by itself, and every drive and the odometer reach Glovebox, now or as soon as the phone is online." +
                if (!ready.collects) " This CANary runs older firmware that needs the phone the whole time: update it from its page when you're parked, Settings › Update CANary." else "") {
            if (newCar != null) {
                Text("It is in a car that isn't in your garage yet. Its drives are kept until you add it.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                InkButton("Add the car", Modifier.fillMaxWidth(), icon = Icons.Outlined.Add) { onAddCar(newCar) }
            } else InkButton("Open CANary", Modifier.fillMaxWidth(), icon = Icons.Outlined.MonitorHeart, onClick = onOpenCanary)
            QuietButton(if (newCar != null) "Later" else "Done", Modifier.fillMaxWidth(), onClick = onDone)
        }
    }
}

/** Setting up a CANary from before 0.8, which sends its drives itself, through the phone. */
private sealed interface OldWay {
    data object Idle : OldWay
    data class Working(val line: String) : OldWay
    data object Heard : OldWay
    data class Off(val canEnable: Boolean) : OldWay
    data class Failed(val why: String) : OldWay
}

private suspend fun oldWay(ctx: Context, vehicleId: Int, say: (OldWay) -> Unit): OldWay {
    say(OldWay.Working("Telling CANary where to send its drives…"))
    val u = CanarySetup.uploads()
    val badKey = CanarySetup.deviceSync()?.lastError?.contains("API key") == true
    val since = if (u != null && !badKey && CanarySetup.isOurs(ctx, u, vehicleId)) {
        CanaryLinkService.api("POST", "/api/sync", null, "{}")
        CanarySetup.serverView(ctx, vehicleId)?.serverTime?.minus(120) ?: (System.currentTimeMillis() / 1000 - 180)
    } else when (val r = CanarySetup.connect(ctx, vehicleId)) {
        is CanarySetup.Result.Off -> return OldWay.Off(r.canEnable)
        is CanarySetup.Result.Failed -> return OldWay.Failed(r.message)
        is CanarySetup.Result.Sent -> r.since
    }
    return when (val v = CanarySetup.verify(ctx, vehicleId, since) { say(OldWay.Working(it)) }) {
        CanarySetup.Verified.Heard -> OldWay.Heard
        is CanarySetup.Verified.NotYet -> OldWay.Failed("CANary knows where to send its drives, but Glovebox hasn't heard from it yet." + (v.why?.let { " $it" } ?: ""))
    }
}

// ------------------------------------------------------------------- pieces

/** One numbered step: a green tick once done, its instructions only while it is the current one. */
@Composable
private fun Step(n: Int, title: String, done: Boolean, current: Boolean, summary: String?, content: @Composable ColumnScope.() -> Unit) {
    GbCard(Modifier.fillMaxWidth(), color = if (current) gb.surface else gb.bg) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val badge = Modifier.size(28.dp)
                Box(if (done) badge.background(gb.green, CircleShape) else if (current) badge.background(gb.ink, CircleShape)
                    else badge.border(1.dp, gb.lineStrong, CircleShape), contentAlignment = Alignment.Center) {
                    if (done) Icon(Icons.Outlined.Check, null, tint = gb.onInk, modifier = Modifier.size(18.dp))
                    else Text("$n", style = MaterialTheme.typography.labelLarge, color = if (current) gb.onInk else gb.text3)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = if (done || current) gb.text else gb.text3)
                    if (done && summary != null) Text(summary, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                }
            }
            if (current) content()
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row {
        Text("•", style = MaterialTheme.typography.bodyMedium, color = gb.text2, modifier = Modifier.padding(end = 8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
    }
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
    }
}
