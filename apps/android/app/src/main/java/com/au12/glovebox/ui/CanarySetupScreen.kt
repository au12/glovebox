package com.au12.glovebox.ui

import android.bluetooth.BluetoothManager
import android.content.Context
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
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PowerSettingsNew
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
import com.au12.glovebox.data.GCanaryDevice
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import kotlinx.coroutines.launch

/** Where CANary's uploads stand, as its own settings say. */
private sealed interface UploadState {
    data object Unknown : UploadState
    data object Checking : UploadState
    data object Ours : UploadState
    data object NotOurs : UploadState
}

/** The Glovebox step: giving CANary this server's details and hearing back from it. */
private sealed interface GbState {
    data object Idle : GbState
    data object Sending : GbState
    data class Verifying(val line: String) : GbState
    data object Heard : GbState
    data class Off(val canEnable: Boolean, val message: String) : GbState
    data object Enabling : GbState
    data class NotYet(val why: String?) : GbState
    data class Failed(val why: String) : GbState
}

/** Gives CANary this server's address and a key, then waits for its first check-in to reach Glovebox. */
private suspend fun connectAndVerify(ctx: Context, set: (GbState) -> Unit) {
    set(GbState.Sending)
    when (val r = CanarySetup.connect(ctx)) {
        is CanarySetup.Result.Off -> set(GbState.Off(r.canEnable, r.message))
        is CanarySetup.Result.Failed -> set(GbState.Failed(r.message))
        is CanarySetup.Result.Sent -> {
            set(GbState.Verifying("Waiting for CANary to check in…"))
            when (val v = CanarySetup.verify(ctx, r.since) { set(GbState.Verifying(it)) }) {
                CanarySetup.Verified.Heard -> set(GbState.Heard)
                is CanarySetup.Verified.NotYet -> set(GbState.NotYet(v.why))
            }
        }
    }
}

/** For a CANary that already sends here: asks it to check in now and waits for Glovebox to hear it. */
private suspend fun checkAndVerify(ctx: Context, set: (GbState) -> Unit) {
    set(GbState.Verifying("Checking that Glovebox hears from CANary…"))
    val server = CanarySetup.serverView(ctx)
    if (server != null && !server.enabled) {
        set(GbState.Off(server.canEnable, "CANary is switched off on this server."))
        return
    }
    val since = server?.serverTime?.minus(5) ?: (System.currentTimeMillis() / 1000 - 60)
    CanaryLinkService.api("POST", "/api/sync", null, "{}")
    when (val v = CanarySetup.verify(ctx, since, 45) { set(GbState.Verifying(it)) }) {
        CanarySetup.Verified.Heard -> set(GbState.Heard)
        is CanarySetup.Verified.NotYet -> set(GbState.NotYet(v.why))
    }
}

/**
 * Setting CANary up, one step at a time and mostly by itself: find it, connect (no code needed the first
 * time on CANary 0.4+), the car (picked by CANary's VIN when Glovebox knows it, or the only car), then
 * Glovebox: CANary gets this server's address and a key, switched on first if the owner account needs to,
 * and the step goes green only once Glovebox has actually heard from it.
 */
@Composable
fun CanarySetupFlow(activity: MainActivity, onOpenCanary: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    val scope = rememberCoroutineScope()
    var gbState by remember { mutableStateOf<GbState>(GbState.Idle) }
    var carHint by remember { mutableStateOf<String?>(null) }
    var suggested by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var finishedAnyway by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }

    val found = s.canaryMac != null
    val signedIn = link is LinkState.Ready
    val haveCar = s.vehicleId > 0
    val carSettled = haveCar && suggested == null
    val heard = gbState == GbState.Heard
    val set: (GbState) -> Unit = { gbState = it }

    // The car: by CANary's VIN when Glovebox knows it, else the only car there is.
    LaunchedEffect(signedIn) {
        if (!signedIn) return@LaunchedEffect
        val vin = CanarySetup.deviceSync()?.vin.orEmpty()
        val match = CanarySetup.vehicleFor(ctx, vin)
        val current = Settings.get(ctx).current.vehicleId
        when {
            match != null && current <= 0 -> {
                val v = data.vehicle(match.first)
                chooseVehicle(ctx, match.first, v?.name ?: match.second, v?.odometerUnit ?: "mi")
                carHint = "Found by its VIN"
            }
            match != null && match.first != current -> suggested = match
            current <= 0 && data.vehicles.size == 1 -> {
                val v = data.vehicles.first()
                chooseVehicle(ctx, v.id, v.name, v.odometerUnit)
                carHint = "Your only car"
            }
        }
    }

    // Glovebox: once connected with the car settled, make sure CANary sends here and Glovebox hears it.
    LaunchedEffect(signedIn, s.vehicleId, carSettled) {
        if (!signedIn || !carSettled) return@LaunchedEffect
        val u = CanarySetup.uploads()
        if (u != null && CanarySetup.isOurs(ctx, u)) checkAndVerify(ctx, set) else connectAndVerify(ctx, set)
    }

    Hint("CANary is a small device that plugs into the car's OBD port (a WiCAN Pro running CANary firmware). It records the odometer and every drive, " +
        "and watches for problems, so the car needs no OBD dongle as well. Once it's set up, the phone connects to it by itself whenever you're in the car, " +
        "shows its live readings, checks and codes, and carries its drives to Glovebox when there's no Wi-Fi.")

    // 1. find it
    Step(1, "Find CANary", done = found, current = !found, summary = s.canaryName) {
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

    // 2. sign in
    Step(2, "Connect", done = signedIn, current = found && !signedIn, summary = (link as? LinkState.Ready)?.name?.ifBlank { null } ?: s.canaryName) {
        when (val st = link) {
            is LinkState.Refused -> {
                Notice(st.reason + ".", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
                Text("CANary wants its 6-digit pairing code. To find it:", style = MaterialTheme.typography.bodyMedium)
                Bullet("If CANary has checked in with Glovebox before: it's on the web under Admin › CANary, beside the car.")
                Bullet("Or on this phone, join the Wi-Fi network called ${s.canaryName?.takeIf { it.startsWith("CANary") } ?: "CANary-…"} (password canary-setup). CANary's page opens; the code is under Settings › Phone app.")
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

    // 3. the car
    Step(3, "The car", done = signedIn && carSettled, current = signedIn && !carSettled,
        summary = listOfNotNull(s.vehicleName.ifBlank { null }, carHint).joinToString(" · ").ifBlank { null }) {
        suggested?.let { (id, name) ->
            val carName = data.vehicle(id)?.name ?: name
            Notice("CANary is in the $carName, by its VIN. This phone's car is the ${s.vehicleName.ifBlank { "another car" }}.",
                icon = Icons.Outlined.DirectionsCar, tone = DueStatus.INFO)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkButton("Use the $carName", Modifier.weight(1f)) {
                    chooseVehicle(ctx, id, carName, data.vehicle(id)?.odometerUnit ?: "mi")
                    carHint = "Found by its VIN"
                    suggested = null
                }
                QuietButton("Keep it", Modifier.weight(0.6f)) { suggested = null }
            }
        } ?: run {
            Text("Which car is CANary plugged into? It becomes this phone's car too.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            var open by remember { mutableStateOf(false) }
            Box {
                InkButton(if (data.vehicles.isEmpty()) "Sync first" else "Choose the car", Modifier.fillMaxWidth(), enabled = data.vehicles.isNotEmpty()) { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    data.vehicles.forEach { v ->
                        DropdownMenuItem(text = { Text(v.name) }, onClick = { open = false; chooseVehicle(ctx, v.id, v.name, v.odometerUnit); carHint = null })
                    }
                }
            }
        }
    }

    // 4. Glovebox
    Step(4, "Send drives to Glovebox", done = heard || finishedAnyway, current = signedIn && carSettled && !heard && !finishedAnyway,
        summary = if (heard) "Glovebox heard from it just now" else if (finishedAnyway) "Set up; Glovebox hasn't heard from it yet" else null) {
        GloveboxStepBody(gbState,
            onEnable = { scope.launch { gbState = GbState.Enabling; CanarySetup.enableOnServer(ctx)?.let { gbState = GbState.Failed(it) } ?: connectAndVerify(ctx, set) } },
            onRetry = { scope.launch { connectAndVerify(ctx, set) } },
            onFinishAnyway = { finishedAnyway = true })
    }

    if (found && signedIn && carSettled && (heard || finishedAnyway)) {
        SetupCard(Icons.Outlined.Check, "CANary is set up",
            (if (heard) "Glovebox heard from CANary just now. " else "CANary has this server's details and sends its drives as soon as it can. ") +
                "From now on the phone connects in the car by itself and lets go after you leave, and CANary's drives and odometer reach Glovebox through it. " +
                "There's nothing else to set up for the odometer. Add your home Wi-Fi too, so drives go straight to Glovebox when you're home.") {
            InkButton("Open CANary", Modifier.fillMaxWidth(), icon = Icons.Outlined.MonitorHeart, onClick = onOpenCanary)
            QuietButton("Add home Wi-Fi", Modifier.fillMaxWidth(), icon = Icons.Outlined.Wifi, onClick = onDone)
        }
    }
}

/** What the Glovebox step shows while it works, and what to do when it can't finish. */
@Composable
private fun GloveboxStepBody(state: GbState, onEnable: () -> Unit, onRetry: () -> Unit, onFinishAnyway: (() -> Unit)?) {
    when (state) {
        GbState.Idle, GbState.Sending -> Busy("Giving CANary this server's address and a key of its own…")
        is GbState.Verifying -> Busy(state.line)
        GbState.Enabling -> Busy("Switching CANary on for this Glovebox…")
        GbState.Heard -> Text("Glovebox heard from CANary.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
        is GbState.Off -> {
            if (state.canEnable) {
                Notice("CANary is switched off on your Glovebox server, so it can't take CANary's drives yet. You're signed in as the owner account: switch it on from here.",
                    icon = Icons.Outlined.PowerSettingsNew, tone = DueStatus.SOON)
                InkButton("Switch CANary on", Modifier.fillMaxWidth(), icon = Icons.Outlined.PowerSettingsNew, onClick = onEnable)
            } else {
                Notice("CANary is switched off on this Glovebox server. Ask whoever runs it to switch it on (on the web, Admin › CANary), then tap Try again.",
                    icon = Icons.Outlined.PowerSettingsNew, tone = DueStatus.SOON)
                QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh, onClick = onRetry)
            }
        }
        is GbState.NotYet -> {
            Notice("CANary has its settings, but Glovebox hasn't heard from it yet." + (state.why?.let { " $it" } ?: " It may still be starting up."),
                icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkButton("Try again", Modifier.weight(1f), icon = Icons.Outlined.Refresh, onClick = onRetry)
                if (onFinishAnyway != null) QuietButton("Finish anyway", Modifier.weight(1f), onClick = onFinishAnyway)
            }
        }
        is GbState.Failed -> {
            Notice(state.why, icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
            QuietButton("Try again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh, onClick = onRetry)
        }
    }
}

/** The CANary page, once a device is paired: how it stands at both ends, and fixing it in one tap. */
@Composable
fun CanaryPage(onOpenCanary: () -> Unit, onSetUp: () -> Unit, onForgotten: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    var uploads by remember { mutableStateOf<UploadState>(UploadState.Unknown) }
    var device by remember { mutableStateOf<CanarySetup.DeviceSync?>(null) }
    var server by remember { mutableStateOf<CanarySetup.ServerView?>(null) }
    var serverLoaded by remember { mutableStateOf(false) }
    var fix by remember { mutableStateOf<GbState>(GbState.Idle) }
    var code by remember { mutableStateOf("") }
    var confirmForget by remember { mutableStateOf(false) }

    if (s.canaryMac == null) {
        SetupCard(Icons.Outlined.MonitorHeart, "No CANary on this phone", "Set one up in a few steps, in the car.") {
            InkButton("Set up CANary", Modifier.fillMaxWidth(), onClick = onSetUp)
        }
        return
    }
    val ready = link is LinkState.Ready

    suspend fun refresh() {
        server = CanarySetup.serverView(ctx)
        serverLoaded = true
        if (link is LinkState.Ready) {
            uploads = CanarySetup.uploads()?.let { if (CanarySetup.isOurs(ctx, it)) UploadState.Ours else UploadState.NotOurs } ?: UploadState.Unknown
            device = CanarySetup.deviceSync()
        }
    }
    LaunchedEffect(s.vehicleId) { server = CanarySetup.serverView(ctx); serverLoaded = true }
    LaunchedEffect(ready, s.vehicleId) {
        if (!ready) { uploads = UploadState.Unknown; device = null; return@LaunchedEffect }
        uploads = UploadState.Checking
        refresh()
    }
    val set: (GbState) -> Unit = { st ->
        fix = st
        if (st == GbState.Heard || st is GbState.NotYet || st is GbState.Failed) scope.launch { refresh() }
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
                        Text(status + (server?.firmware?.takeIf { it.isNotBlank() }?.let { " · CANary $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = gb.text2)
                    }
                }
            }
            Text(when (link) {
                is LinkState.Ready -> "Live readings, checks and codes: tap Open CANary. When CANary has no Wi-Fi, its drives and odometer go to Glovebox through this phone."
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
            "It's on the web under Admin › CANary once CANary has checked in, and Glovebox fills it in here by itself. Otherwise join the Wi-Fi network called " +
                "${s.canaryName?.takeIf { it.startsWith("CANary") } ?: "CANary-…"} (password canary-setup) on this phone; the code is on CANary's page under Settings › Phone app.") {
            OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            InkButton("Pair", Modifier.fillMaxWidth(), enabled = code.length == 6) { CanaryPairing.retry(ctx, code) }
        }
    }

    val sv = server
    if (serverLoaded && sv != null && !sv.enabled && fix !is GbState.Enabling) {
        SetupCard(Icons.Outlined.PowerSettingsNew, "CANary is off on your Glovebox",
            if (sv.canEnable) "Glovebox won't take CANary's drives or show its reports until it's switched on. You're the owner account, so you can do it from here."
            else "Glovebox won't take CANary's drives until it's switched on. Ask whoever runs this Glovebox to switch it on (on the web, Admin › CANary).") {
            if (sv.canEnable) InkButton("Switch CANary on", Modifier.fillMaxWidth(), icon = Icons.Outlined.PowerSettingsNew) {
                scope.launch {
                    fix = GbState.Enabling
                    CanarySetup.enableOnServer(ctx)?.let { fix = GbState.Failed(it) } ?: run { fix = GbState.Idle; refresh() }
                }
            }
        }
    }

    val problem = device?.lastError?.takeIf { it.isNotBlank() }?.let(CanarySetup::friendly)
        ?: if (sv?.keyless == true && sv.auth) "CANary has no key, and Glovebox turns it away since sign-in is on. Tap Fix it." else null
    val needsFix = ready && (uploads == UploadState.NotOurs || problem != null || (sv != null && sv.enabled && !sv.hasDevice))
    val working = fix == GbState.Sending || fix is GbState.Verifying || fix == GbState.Enabling

    SettingsGroup("Glovebox") {
        val (text, t) = when (uploads) {
            UploadState.Ours -> "This Glovebox, for ${s.vehicleName.ifBlank { "this car" }}" to Tone.GOOD
            UploadState.NotOurs -> "Not this Glovebox yet" to Tone.BUSY
            UploadState.Checking -> "Checking…" to Tone.BUSY
            UploadState.Unknown -> "Shown while CANary is connected" to Tone.IDLE
        }
        InfoRow("Sends to", text, t)
        RowLine()
        val seen = sv?.seenAt ?: 0
        InfoRow("Last heard from it",
            when {
                sv == null -> if (serverLoaded) "Glovebox can't be reached" else "Checking…"
                !sv.enabled -> "CANary is off on the server"
                seen <= 0 -> "Never"
                else -> relativeTime(seen * 1000, now)
            },
            when {
                sv == null || !sv.enabled -> Tone.IDLE
                seen <= 0 -> Tone.BUSY
                now / 1000 - seen > 14 * 86_400 -> Tone.BUSY
                else -> Tone.GOOD
            })
        if (sv != null && sv.enabled && sv.hasDevice) {
            RowLine()
            val unit = data.vehicle(s.vehicleId)?.odometerUnit
            val odo = canaryOdometerText(GCanaryDevice("", "", null, "", odometer = sv.odometer, odometerAt = sv.odometerAt), unit, now)
            InfoRow("Odometer",
                when { !sv.recordsOdometer -> "Not recorded (switched off for this car)"; odo != null -> odo; else -> "Comes with its next check-in" },
                when { !sv.recordsOdometer -> Tone.BUSY; odo != null -> Tone.GOOD; else -> Tone.IDLE })
        }
        val pending = device?.pending ?: sv?.pending ?: 0
        if (pending > 0) {
            RowLine()
            InfoRow("Drives waiting to send", "$pending", Tone.BUSY)
        }
        if (sv != null && sv.drives > 0) {
            RowLine()
            InfoRow("Drives in Glovebox", "${sv.drives}")
        }
        if (problem != null && fix == GbState.Idle) {
            RowLine()
            Column(Modifier.padding(16.dp)) { Notice(problem, icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON) }
        }
        if (fix != GbState.Idle && fix != GbState.Heard) {
            RowLine()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GloveboxStepBody(fix,
                    onEnable = { scope.launch { fix = GbState.Enabling; CanarySetup.enableOnServer(ctx)?.let { fix = GbState.Failed(it) } ?: connectAndVerify(ctx, set) } },
                    onRetry = { scope.launch { connectAndVerify(ctx, set) } },
                    onFinishAnyway = null)
            }
        } else if (fix == GbState.Heard) {
            RowLine()
            InfoRow("Connection checked", "Glovebox heard from it just now", Tone.GOOD)
        }
        if (ready && !working) {
            RowLine()
            if (needsFix) NavRow(Icons.Outlined.Build, "Fix it", "Gives CANary this server's address and a new key, then checks it arrives") {
                scope.launch { connectAndVerify(ctx, set) }
            } else NavRow(Icons.Outlined.Refresh, "Check the connection", "Asks CANary to check in now, and waits for Glovebox to hear it") {
                scope.launch { checkAndVerify(ctx, set) }
            }
        }
    }

    WifiGroup(ready)

    TextButton(onClick = { confirmForget = true }) { Text("Forget this CANary", color = gb.redText) }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget this CANary?") },
            text = { Text("The phone stops connecting to it. CANary keeps recording and keeps its Glovebox settings; set it up again any time.") },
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
