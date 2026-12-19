package com.au12.glovebox.ui

import android.bluetooth.BluetoothManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.canary.CanarySetup
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import kotlinx.coroutines.launch

/** Where CANary's uploads stand, as the setup and CANary pages show it. */
private sealed interface UploadState {
    data object Unknown : UploadState
    data object Checking : UploadState
    data object Ours : UploadState
    data object NotOurs : UploadState
    data object Working : UploadState
    data class Failed(val why: String) : UploadState
}

/**
 * Setting CANary up, one step at a time: which car, find it, sign in (no code needed the first time on
 * CANary 0.4+, else the code from Glovebox or its own page), then tell it where to send drives. Each
 * step says what to do and goes green when it's done, so the next one is always obvious.
 */
@Composable
fun CanarySetupFlow(activity: MainActivity, onOpenCanary: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    val scope = rememberCoroutineScope()
    var uploads by remember { mutableStateOf<UploadState>(UploadState.Unknown) }
    var code by remember { mutableStateOf("") }

    val haveCar = s.vehicleId > 0
    val found = s.canaryMac != null
    val signedIn = link is LinkState.Ready
    val sending = uploads == UploadState.Ours

    // Once signed in, check where CANary sends its drives and set it up for this car if it isn't yet.
    LaunchedEffect(signedIn, s.vehicleId) {
        if (!signedIn) return@LaunchedEffect
        uploads = UploadState.Checking
        val u = CanarySetup.uploads()
        uploads = if (u != null && CanarySetup.isOurs(ctx, u)) UploadState.Ours else {
            uploads = UploadState.Working
            CanarySetup.connect(ctx)?.let { UploadState.Failed(it) } ?: UploadState.Ours
        }
    }

    Hint("CANary is a WiCAN Pro running CANary firmware. Once it's set up, the phone connects by itself whenever you're in the car: " +
        "its live readings, checks and codes in the app, and its drives sent to Glovebox even without Wi-Fi.")

    // 1. the car
    Step(1, "Choose the car", done = haveCar, current = !haveCar, summary = s.vehicleName.ifBlank { null }) {
        var open by remember { mutableStateOf(false) }
        Box {
            InkButton(if (data.vehicles.isEmpty()) "Sync first" else "Choose the car CANary is in", Modifier.fillMaxWidth(),
                enabled = data.vehicles.isNotEmpty()) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                data.vehicles.forEach { v ->
                    DropdownMenuItem(text = { Text(v.name) }, onClick = { open = false; chooseVehicle(ctx, v.id, v.name, v.odometerUnit) })
                }
            }
        }
    }

    // 2. find it
    Step(2, "Find CANary", done = found, current = haveCar && !found, summary = s.canaryName) {
        val btOn = remember(perms) { runCatching { ctx.getSystemService(BluetoothManager::class.java).adapter.isEnabled }.getOrDefault(true) }
        Bullet("Plug CANary into the car's OBD port.")
        Bullet("Switch the ignition on. The engine can be running.")
        Bullet("Stay in or next to the car with this phone.")
        if (!btOn) Notice("Bluetooth is off. Switch it on first.", icon = Icons.Outlined.Bluetooth, tone = DueStatus.URGENT)
        InkButton("Look for CANary", Modifier.fillMaxWidth(), icon = Icons.Outlined.Bluetooth, enabled = perms) {
            activity.canaryPairing.start(null)
        }
        if (!perms) PermissionHint(activity)
        Hint("Android shows the CANary it finds; tap it. Nothing shows up? Check that its light is on and that it runs CANary 0.3.0 or later.")
    }

    // 3. sign in
    Step(3, "Connect", done = signedIn, current = found && !signedIn, summary = (link as? LinkState.Ready)?.name?.ifBlank { null } ?: s.canaryName) {
        when (val st = link) {
            is LinkState.Refused -> {
                Notice(st.reason + ".", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
                Text("CANary wants its 6-digit pairing code. To find it:", style = MaterialTheme.typography.bodyMedium)
                Bullet("On this phone, join the Wi-Fi network called ${s.canaryName?.takeIf { it.startsWith("CANary") } ?: "CANary-…"} (password canary-setup). CANary's page opens; the code is under Device › Phone app.")
                Bullet("Or, if no phone has ever been paired with it: switch the car off and on again and tap Try again within 15 minutes. CANary 0.4 and later need no code then.")
                OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkButton("Pair", Modifier.weight(1f), enabled = code.length == 6) { CanaryPairing.retry(ctx, code) }
                    QuietButton("Try again", Modifier.weight(1f), icon = Icons.Outlined.Refresh) { CanaryPairing.retry(ctx, null) }
                }
            }
            is LinkState.Failed -> {
                Notice(st.reason, icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON)
                QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh) { CanaryPairing.retry(ctx, null) }
            }
            else -> Busy(if (st == LinkState.Pairing) "Signing in…" else "Connecting over Bluetooth… Android may ask to pair with ${s.canaryName ?: "CANary"}: allow it.")
        }
    }

    // 4. uploads
    Step(4, "Send drives to Glovebox", done = sending, current = signedIn && !sending,
        summary = if (sending) "To this Glovebox, for ${s.vehicleName.ifBlank { "this car" }}" else null) {
        when (val u = uploads) {
            is UploadState.Failed -> {
                Notice(u.why, icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
                QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh) {
                    scope.launch {
                        uploads = UploadState.Working
                        uploads = CanarySetup.connect(ctx)?.let { UploadState.Failed(it) } ?: UploadState.Ours
                    }
                }
            }
            else -> Busy("Giving CANary this server's address and a key for ${s.vehicleName.ifBlank { "the car" }}…")
        }
    }

    if (haveCar && found && signedIn && sending) {
        SetupCard(Icons.Outlined.Check, "CANary is set up",
            "From now on the phone connects in the car by itself, and CANary's drives reach Glovebox through it. Give CANary your home Wi-Fi too, " +
                "so drives go straight to Glovebox when you're home.") {
            InkButton("Open CANary", Modifier.fillMaxWidth(), icon = Icons.Outlined.MonitorHeart, onClick = onOpenCanary)
            QuietButton("Add home Wi-Fi", Modifier.fillMaxWidth(), icon = Icons.Outlined.Wifi, onClick = onDone)
        }
    }
}

/** The CANary page, once a device is paired: how it stands, its uploads, and what can be done. */
@Composable
fun CanaryPage(onOpenCanary: () -> Unit, onSetUp: () -> Unit, onForgotten: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var uploads by remember { mutableStateOf<UploadState>(UploadState.Unknown) }
    var code by remember { mutableStateOf("") }
    var confirmForget by remember { mutableStateOf(false) }

    if (s.canaryMac == null) {
        SetupCard(Icons.Outlined.MonitorHeart, "No CANary on this phone", "Set one up in a few steps, in the car.") {
            InkButton("Set up CANary", Modifier.fillMaxWidth(), onClick = onSetUp)
        }
        return
    }
    val ready = link is LinkState.Ready
    LaunchedEffect(ready, s.vehicleId) {
        if (!ready) { uploads = UploadState.Unknown; return@LaunchedEffect }
        uploads = UploadState.Checking
        uploads = CanarySetup.uploads()?.let { if (CanarySetup.isOurs(ctx, it)) UploadState.Ours else UploadState.NotOurs } ?: UploadState.Unknown
    }

    val (status, tone) = canaryStatus(s, link)
    GbCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.MonitorHeart, size = 40.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text((link as? LinkState.Ready)?.name?.ifBlank { null } ?: s.canaryName ?: "CANary", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(tone, 8); Spacer(Modifier.width(6.dp))
                        Text(status, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                    }
                }
            }
            Text(when (link) {
                is LinkState.Ready -> "Live readings, checks and codes are in the app. When CANary has no Wi-Fi, its drives go to Glovebox through this phone."
                is LinkState.Refused -> "CANary turned this phone away. Pair it again with its code below."
                else -> "The phone connects by itself when the car is on, and lets go after you leave. Nothing runs at home."
            }, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkButton("Open CANary", Modifier.weight(1f), icon = Icons.Outlined.MonitorHeart, onClick = onOpenCanary)
                if (!ready) QuietButton("Connect now", Modifier.weight(1f), icon = Icons.Outlined.Refresh) { CanaryPairing.retry(ctx, null) }
            }
        }
    }

    if (link is LinkState.Refused) {
        SetupCard(Icons.Outlined.ReportProblem, "Enter CANary's code",
            "Join the Wi-Fi network called ${s.canaryName?.takeIf { it.startsWith("CANary") } ?: "CANary-…"} (password canary-setup) on this phone; the code is on CANary's page under Device › Phone app. " +
                "Glovebox fills it in by itself once CANary has checked in.") {
            OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            InkButton("Pair", Modifier.fillMaxWidth(), enabled = code.length == 6) { CanaryPairing.retry(ctx, code) }
        }
    }

    SettingsGroup("Drives") {
        val (text, t) = when (val u = uploads) {
            UploadState.Ours -> "To this Glovebox, for ${s.vehicleName.ifBlank { "this car" }}" to Tone.GOOD
            UploadState.NotOurs -> "Not to this Glovebox yet" to Tone.BUSY
            UploadState.Checking, UploadState.Working -> "Checking…" to Tone.BUSY
            is UploadState.Failed -> u.why to Tone.BAD
            UploadState.Unknown -> "Shown while CANary is connected" to Tone.IDLE
        }
        InfoRow("Sent to", text, t)
        if (uploads == UploadState.NotOurs || uploads is UploadState.Failed) {
            RowLine()
            NavRow(Icons.Outlined.CloudUpload, "Send drives to this Glovebox", "Gives CANary this server's address and a key") {
                scope.launch {
                    uploads = UploadState.Working
                    uploads = CanarySetup.connect(ctx)?.let { UploadState.Failed(it) } ?: UploadState.Ours
                }
            }
        }
    }

    WifiGroup(ready)

    TextButton(onClick = { confirmForget = true }) { Text("Forget this CANary", color = gb.redText) }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget this CANary?") },
            text = { Text("The phone stops connecting to it. CANary keeps recording; set it up again any time.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; CanaryPairing.forget(ctx); onForgotten() }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}

/** CANary's own Wi-Fi networks, set from the phone: at home it sends drives straight to Glovebox. */
@Composable
private fun WifiGroup(ready: Boolean) {
    val scope = rememberCoroutineScope()
    var networks by remember { mutableStateOf<List<String>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var ssid by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready) { networks = if (ready) CanarySetup.wifiNetworks() else null }
    SettingsGroup("CANary's Wi-Fi") {
        val n = networks
        when {
            n == null -> InfoRow("Networks", "Shown while connected", Tone.IDLE)
            n.isEmpty() -> InfoRow("No network yet", "Drives go through the phone", Tone.BUSY)
            else -> n.forEachIndexed { i, name -> if (i > 0) RowLine(); InfoRow(name, "Saved", Tone.GOOD) }
        }
        if (ready) {
            RowLine()
            NavRow(Icons.Outlined.Wifi, "Add a network", "So drives go straight to Glovebox at home") { error = null; adding = true }
        }
    }
    if (adding) {
        AlertDialog(
            onDismissRequest = { if (!busy) adding = false },
            title = { Text("Add a Wi-Fi network") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CANary joins it whenever it's in range, like your home network.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                    OutlinedTextField(ssid, { ssid = it.take(32) }, label = { Text("Network name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(pass, { pass = it.take(64) }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.redText) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && ssid.isNotBlank() && (pass.isEmpty() || pass.length >= 8), onClick = {
                    scope.launch {
                        busy = true
                        error = CanarySetup.addWifi(ssid.trim(), pass)
                        busy = false
                        if (error == null) { adding = false; ssid = ""; pass = ""; networks = CanarySetup.wifiNetworks() }
                    }
                }) { Text(if (busy) "Saving…" else "Save") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { adding = false }) { Text("Cancel") } },
        )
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
