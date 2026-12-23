package com.au12.glovebox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.canary.CanarySetup
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Facts
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.DongleState
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.Status
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.data.TripState
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.dongle.Nearby
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.service.TripService
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** A dongle's row in one line, wherever it is listed. */
fun dongleLine(live: Status, s: SettingsSnapshot, checks: Boolean): Pair<String, Tone> = when {
    s.dongleMac == null -> "None yet" to Tone.IDLE
    live.dongle == DongleState.ERROR -> live.message.ifBlank { "Problem" } to Tone.BAD
    live.phase == TripPhase.ACTIVE -> (if (checks) "Connected, recording this drive" else "Connected, reading the odometer") to Tone.GOOD
    live.dongle == DongleState.CONNECTED -> "Connected" to Tone.GOOD
    live.dongle in listOf(DongleState.CONNECTING, DongleState.WAITING, DongleState.INITIALISING) -> "Connecting" to Tone.BUSY
    else -> "Connects by itself in the car" to Tone.GOOD
}

/** The Settings row for whatever is in the car: one line for one device, a count for more. */
@Composable
fun carDeviceRow(s: SettingsSnapshot, data: GarageData, live: Status, facts: Facts): Triple<String, Tone, Boolean> {
    val ctx = LocalContext.current
    val n = s.canaries.size + if (s.dongleMac != null) 1 else 0
    if (n == 0) return Triple(if (phoneCarCanary(s, data) != null) "This car has one; add it to this phone too" else "Add one to record drives and the odometer", Tone.IDLE, false)
    val checks = PhoneCanary.enabled(ctx)
    val dongle = dongleLine(live, s, checks)
    val canary = canaryLine(facts)
    val showDongle = s.dongleMac != null && (s.canaryMac == null || dongle.second == Tone.BAD || live.serviceRunning)
    val (text, tone) = if (showDongle) dongle else canary
    val name = if (showDongle) s.dongleName ?: "OBD dongle" else facts.carName.ifBlank { s.canaryName ?: "CANary" }
    return Triple("$name: ${text.replaceFirstChar { it.lowercase() }}".replace(": cANary", ": CANary"), tone, true)
}

/**
 * Settings > Car device: the one place for what is in the car's OBD port, be it a CANary device (a WiCAN Pro) or an
 * OBD dongle. Both do the same things for Glovebox; a dongle does fewer of them, and only while the phone is there.
 */
@Composable
fun CarDevicePage(activity: MainActivity?, onOpenDevice: () -> Unit, onOpenPhone: () -> Unit, onAdd: () -> Unit, onSetUp: () -> Unit, onCheck: () -> Unit, onAccount: () -> Unit, onOdometer: () -> Unit,
    onDriving: () -> Unit, onTest: () -> Unit, onAddCar: (Int) -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val live by LiveStatus.flow.collectAsStateWithLifecycle()
    val trip by TripStore.get(ctx).flow.collectAsStateWithLifecycle()
    val carried by Carrier.store(ctx).flow.collectAsStateWithLifecycle()
    // which one is shown: the dongle when it is what this phone's car has, else a CANary
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val dongle = s.dongleMac
    val showDongle = dongle != null && (picked == DONGLE || (picked == null && (s.canaries.isEmpty() || phoneCarCanary(s, data) == null)) || s.canaries.isEmpty())

    val states by CanaryLinkService.states.collectAsStateWithLifecycle()
    val devices = carDevices(s, data, carried, states) + listOfNotNull(dongle?.let {
        val (what, tone) = dongleLine(live, s, PhoneCanary.enabled(ctx))
        CarDevice(DONGLE, "", s.vehicleName.ifBlank { s.dongleName ?: "OBD dongle" }, "${s.dongleName ?: "OBD dongle"} · ${goingOn(what)}", tone)
    })
    // every car's device in one list: this phone goes with whichever car you are in
    if (devices.size > 1 || devices.any { it.key.isEmpty() }) {
        SettingsGroup("Your cars' devices") {
            devices.forEachIndexed { i, d ->
                if (i > 0) RowLine()
                CarDeviceListRow(d, on = if (d.key == DONGLE) showDongle else !showDongle && d.key.isNotEmpty() && d.key == s.canaryMac,
                    onPick = { picked = d.key; if (d.key != DONGLE) Settings.get(ctx).showCanary(d.key) }, onConnect = { activity?.connectCanary(d.device) })
            }
        }
        if (devices.any { it.key.isEmpty() }) Hint("To connect this phone, sit in that car with the ignition on. Once is enough: from then on it collects the drives whenever it is along.")
    }
    if (showDongle) {
        DongleBody(s, data, live, trip, PhoneCanary.enabled(ctx), rememberNow(), associated = remember(dongle) { s.dongleKind == "classic" || DonglePairing.isAssociated(ctx, dongle) },
            onOpen = onOpenPhone, onOdometer, onDriving, onTest)
        var confirm by remember { mutableStateOf(false) }
        TextButton(onClick = { confirm = true }) { Text("Forget this dongle", color = gb.redText) }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Forget this dongle?") },
            text = { Text("The phone stops connecting to it. What it recorded stays, and you can add it again any time.") },
            confirmButton = { TextButton(onClick = { confirm = false; picked = null; DonglePairing.unpair(ctx) }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } },
        )
    } else if (s.canaryMac != null) {
        CanaryPage(activity, onOpenDevice, onSetUp, onForgotten = { picked = null }, onCheck, onAccount, onAddCar)
    } else {
        AddCard(onAdd)
        return
    }
    SettingsGroup(null) { NavRow(Icons.Outlined.Add, "Add another device", "For a second car, or in place of this one", onClick = onAdd) }
}

private const val DONGLE = "dongle"

@Composable
private fun AddCard(onAdd: () -> Unit) = SetupCard(Icons.Outlined.Sensors, "Nothing in the car yet",
    "A small device in the car's OBD port records the odometer and every drive, and watches for problems. Two kinds work:") {
    Kind("An OBD dongle", "A Bluetooth adapter like the Veepeak. This phone reads the car through it while you drive.")
    Kind("A CANary device", "A WiCAN Pro with CANary's firmware. It records by itself, with any phone or none, and reads many times more often.")
    InkButton("Add a device", Modifier.fillMaxWidth(), icon = Icons.Outlined.Add, onClick = onAdd)
}

@Composable
private fun Kind(title: String, text: String) = Column {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(text, style = MaterialTheme.typography.bodySmall, color = gb.text2)
}

/** A dongle's page: how it stands, what it does, and what belongs to it. Drawn the same for real and in the screenshots. */
@Composable
fun DongleBody(s: SettingsSnapshot, data: GarageData, live: Status, trip: TripState, checks: Boolean, now: Long, associated: Boolean, onOpen: () -> Unit, onOdometer: () -> Unit, onDriving: () -> Unit, onTest: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val (line, tone) = dongleLine(live, s, checks)
    val car = data.vehicle(s.vehicleId)
    if (!associated) Notice("Android has lost its link to this dongle, so it can't start by itself. Forget it and add it again.", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
    if (s.vehicleId <= 0) Notice("Choose the car it's in, below. Until then nothing is recorded.", icon = Icons.Outlined.DirectionsCar, tone = DueStatus.SOON)

    GbCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.Sensors, size = androidx.compose.ui.unit.Dp(40f))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.dongleName ?: "OBD dongle", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.Top) {
                        StatusDot(tone, 8, Modifier.padding(top = 5.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(line, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (checks) InkButton("Open", Modifier.weight(1f), icon = Icons.Outlined.MonitorHeart, onClick = onOpen)
                if (live.serviceRunning) QuietButton("Let go", Modifier.weight(1f)) { TripService.send(ctx, TripService.ACTION_STOP) }
                else QuietButton("Connect now", Modifier.weight(1f), icon = Icons.Outlined.Refresh) { TripService.start(ctx, "manual connect") }
            }
        }
    }

    SettingsGroup("What it does") {
        val nf = NumberFormat.getIntegerInstance()
        NavRow(Icons.Outlined.Speed, "Odometer", when {
            trip.lastKm > 0 -> "${nf.format(s.toUploadValue(trip.lastKm))} ${s.uploadUnit.label} · ${relativeTime(trip.lastKmAt, now)}"
            else -> "Read on the first drive, if this car gives it"
        }, if (trip.lastUploadError.isNotBlank()) Tone.BAD else if (trip.lastKm > 0) Tone.GOOD else null, onClick = onOdometer)
        RowLine()
        if (data.canaryOnServer || !data.account.owner) SwitchSettingRow(Icons.Outlined.MonitorHeart, "Health checks and drive reports",
            when {
                !data.canaryOnServer -> "CANary is switched off on this Glovebox server"
                phoneCarCanary(s, data) != null -> "This car's CANary device does this"
                s.phoneCanary -> "Reads the engine on every drive and watches for problems"
                else -> "Off: only the odometer is read"
            }, s.phoneCanary && data.canaryOnServer, enabled = data.canaryOnServer && s.vehicleId > 0) { v ->
            Settings.get(ctx).update { putBoolean("phoneCanary", v) }
            PhoneCanary.configure(ctx)
        } else {
            var why by remember { mutableStateOf<String?>(null) }
            NavRow(Icons.Outlined.PowerSettingsNew, "Health checks and drive reports", why ?: "Off on your server. Tap to switch CANary on", Tone.IDLE) {
                scope.launch { why = CanarySetup.enableOnServer(ctx); if (why == null) SyncWorker.now(ctx) }
            }
        }
    }

    SettingsGroup("Details") {
        VehicleRow(s, data, "The car it's in")
        RowLine()
        val cars = s.carBtMacs.size
        NavRow(Icons.Outlined.Route, "Knowing you're in the car", (if (cars == 0) "Any car audio" else "$cars car Bluetooth device${if (cars == 1) "" else "s"}") + if (s.useAndroidAuto) " · Android Auto" else "", onClick = onDriving)
        if (live.dongle == DongleState.CONNECTED && live.voltage != null) { RowLine(); InfoRow("Car battery", "%.1f V".format(live.voltage)) }
        if (live.elmVersion.isNotBlank()) { RowLine(); InfoRow("Answers as", live.elmVersion) }
        val e = if (checks) PhoneCanary.now() else null
        e?.msPerRequest?.let { RowLine(); InfoRow("One request takes", "${it.toInt()} ms", if (it < 90) Tone.GOOD else if (it < 220) Tone.BUSY else Tone.BAD) }
        RowLine()
        NavRow(Icons.Outlined.Science, "Test this dongle", "See what it can do, and send it in", onClick = onTest)
    }
    Hint("It works while this phone is in the car: it connects when the phone joins the car's Bluetooth and lets go when you leave." +
        if (car != null && checks) " A CANary device would also record without this phone, check the battery after a night's rest, and read quick changes a dongle is too slow for." else "")
}

/** Finding what is in the car, whichever kind it is. */
@Composable
fun AddDevicePage(activity: MainActivity, onCanary: () -> Unit, onDongle: () -> Unit, onTest: () -> Unit) {
    val ctx = LocalContext.current
    val perms by activity.permissionsGranted
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    var wifi by remember { mutableStateOf(false) }
    val scan = rememberNearby(perms)
    val found by scan.found.collectAsStateWithLifecycle()
    AddDeviceBody(found.filter { n -> n.address != s.dongleMac && s.canaries.none { it.mac == n.address } }, perms, onAllow = { activity.requestPermissions() }) { n ->
        when (n.kind) {
            Nearby.Kind.CANARY -> { scan.stop(); activity.canaryPairing.start(null, n.address); onCanary() }
            Nearby.Kind.WIFI -> wifi = true
            else -> { scan.stop(); activity.pairing.start(n) { onDongle() } }
        }
    }
    NavRowCard(Icons.Outlined.Science, "My dongle isn't there, or doesn't work", "Test it and send in what it can do", onTest)
    if (wifi) AlertDialog(
        onDismissRequest = { wifi = false },
        title = { Text("Wi-Fi dongles can't record drives") },
        text = { Text("The phone would have to leave every other network for it, wireless Android Auto's included, on every drive. A Bluetooth dongle or a CANary device doesn't have that problem. You can still test this one, which helps others.") },
        confirmButton = { TextButton(onClick = { wifi = false; onTest() }) { Text("Test it") } },
        dismissButton = { TextButton(onClick = { wifi = false }) { Text("Close") } },
    )
}

@Composable
fun AddDeviceBody(found: List<Nearby>, allowed: Boolean, onAllow: () -> Unit, onPick: (Nearby) -> Unit) {
    Hint("Plug the CANary device or OBD dongle into the car's OBD port, switch the ignition on, and tap it here. You don't need to pair a Bluetooth LE one in Android's settings first.")
    if (!allowed) SetupCard(Icons.Outlined.ReportProblem, "Allow Nearby devices", "To find it, the app needs Android's Nearby devices permission. It isn't used for your location.") {
        InkButton("Allow", Modifier.fillMaxWidth(), onClick = onAllow)
    } else NearbyList(found, canaries = true, onPick)
}

@Composable
private fun NavRowCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, value: String, onClick: () -> Unit) = SettingsGroup(null) { NavRow(icon, title, value, onClick = onClick) }
