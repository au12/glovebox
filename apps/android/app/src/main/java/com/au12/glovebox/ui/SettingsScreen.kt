package com.au12.glovebox.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.GCanaryDevice
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.data.UploadUnit
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings: one short list of what matters, each row saying where it stands, and a page behind each
 * row for the details. Nothing here has a Save button: every change is kept as it is made.
 */
enum class SettingsPage(val title: String) {
    HOME("Settings"), ACCOUNT("Glovebox account"), DEVICE("Car device"), ADD_DEVICE("Add a device"), CANARY_SETUP("Set up CANary"),
    DRIVING("Knowing you're in the car"), ODOMETER("Odometer"), PERMISSIONS("Permissions"),
    HELP("Help and support"), CHECK("Check everything"), DONGLE_TEST("Test an OBD dongle"),
}

@Composable
fun SettingsScreen(activity: MainActivity, onOpenDevice: () -> Unit, onOpenPhone: () -> Unit, onAddCar: (Int) -> Unit) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    var checkFrom by rememberSaveable { mutableStateOf(SettingsPage.HELP) }
    var testFrom by rememberSaveable { mutableStateOf(SettingsPage.HELP) }
    fun back() {
        page = when (page) {
            SettingsPage.CANARY_SETUP, SettingsPage.ADD_DEVICE, SettingsPage.DRIVING, SettingsPage.ODOMETER -> SettingsPage.DEVICE
            SettingsPage.CHECK -> checkFrom
            SettingsPage.DONGLE_TEST -> testFrom
            else -> SettingsPage.HOME
        }
    }
    val test = { testFrom = page; page = SettingsPage.DONGLE_TEST }
    val account = { page = SettingsPage.ACCOUNT }
    BackHandler(enabled = page != SettingsPage.HOME) { back() }
    Column(Modifier.fillMaxSize()) {
        GbTopBar(page.title, onBack = if (page == SettingsPage.HOME) null else ::back)
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val forward = targetState.ordinal >= initialState.ordinal && targetState != SettingsPage.HOME
                (slideInHorizontally(tween(260)) { w -> if (forward) w / 4 else -w / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(260)) { w -> if (forward) -w / 6 else w / 4 } + fadeOut(tween(160)))
            },
            label = "settings",
        ) { p ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
                    .padding(PaddingValues(16.dp, 4.dp, 16.dp, 32.dp)),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (p) {
                    SettingsPage.HOME -> HomePage(activity) { page = it }
                    SettingsPage.ACCOUNT -> AccountPage()
                    SettingsPage.DEVICE -> CarDevicePage(activity, onOpenDevice, onOpenPhone, onAdd = { page = SettingsPage.ADD_DEVICE }, onSetUp = { page = SettingsPage.CANARY_SETUP },
                        onCheck = { checkFrom = SettingsPage.DEVICE; page = SettingsPage.CHECK }, onAccount = account, onOdometer = { page = SettingsPage.ODOMETER }, onDriving = { page = SettingsPage.DRIVING }, onTest = test, onAddCar = onAddCar)
                    SettingsPage.ADD_DEVICE -> AddDevicePage(activity, onCanary = { page = SettingsPage.CANARY_SETUP }, onDongle = { page = SettingsPage.DEVICE }, onTest = test)
                    SettingsPage.CANARY_SETUP -> CanarySetupFlow(activity, onOpenDevice, onDone = { page = SettingsPage.DEVICE }, onAddCar = onAddCar)
                    SettingsPage.DRIVING -> DrivingPage(activity)
                    SettingsPage.ODOMETER -> OdometerPage()
                    SettingsPage.PERMISSIONS -> PermissionsPage(activity)
                    SettingsPage.HELP -> HelpPage(onTest = test) { checkFrom = SettingsPage.HELP; page = SettingsPage.CHECK }
                    SettingsPage.CHECK -> CheckPage(activity, onPair = { page = if (Settings.get(ctx).current.canaries.isEmpty()) SettingsPage.ADD_DEVICE else SettingsPage.CANARY_SETUP }, onOpenDevice, account, onChooseCar = { page = SettingsPage.DEVICE },
                        onAddCar = { onAddCar(Garage.get(ctx).current.newCars.firstOrNull()?.id ?: 0) })
                    SettingsPage.DONGLE_TEST -> { val perms by activity.permissionsGranted; DongleTestPage(perms) { activity.requestPermissions() } }
                }
            }
        }
    }
}

// ------------------------------------------------------------------- home

@Composable
private fun HomePage(activity: MainActivity, open: (SettingsPage) -> Unit) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val garage = Garage.get(ctx)
    val data by garage.flow.collectAsStateWithLifecycle()
    val last by garage.lastSync.collectAsStateWithLifecycle()
    val error by garage.lastError.collectAsStateWithLifecycle()
    val outbox by Outbox.get(ctx).items.collectAsStateWithLifecycle()
    val facts = rememberFacts()
    val perms by activity.permissionsGranted
    val now = rememberNow()

    // What needs doing, first and only when it does
    val refused = outbox.count { it.error != null }
    if (!perms) Notice("Glovebox can't reach the car's device without the Nearby devices permission.", Modifier.clickable { activity.requestPermissions() },
        Icons.Outlined.ReportProblem, DueStatus.URGENT)
    if (refused > 0) Notice("Glovebox refused $refused record${if (refused == 1) "" else "s"} from this phone. Tap to see why.",
        Modifier.clickable { open(SettingsPage.ACCOUNT) }, Icons.Outlined.ErrorOutline, DueStatus.OVERDUE)

    // The account, as one card
    GbCard(Modifier.fillMaxWidth(), onClick = { open(SettingsPage.ACCOUNT) }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            BrandMark(Modifier.width(46.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.accountName.ifBlank { "Glovebox" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.baseUrl.removePrefix("https://").removePrefix("http://"), style = MaterialTheme.typography.bodySmall, color = gb.text2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    StatusDot(if (error != null) Tone.BAD else if (outbox.isNotEmpty()) Tone.BUSY else Tone.GOOD, 8)
                    Spacer(Modifier.width(6.dp))
                    Text(when {
                        error != null -> "Sync failed"
                        outbox.isNotEmpty() -> "${outbox.size} waiting to send"
                        else -> "Synced ${relativeTime(last, now)}"
                    }, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                }
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = gb.text3)
        }
    }

    val live by LiveStatus.flow.collectAsStateWithLifecycle()
    SettingsGroup("In the car") {
        // A CANary says which car it is in; only a dongle's car, or that of an older server, is this phone's to know.
        if (!data.canaryByVin || s.dongleMac != null) {
            VehicleRow(s, data, if (s.dongleMac != null) "The dongle's car" else "This phone's car")
            RowLine()
        }
        val (text, tone, any) = carDeviceRow(s, data, live, facts)
        NavRow(Icons.Outlined.Sensors, "Car device", text, tone) { open(if (any) SettingsPage.DEVICE else SettingsPage.ADD_DEVICE) }
    }

    SettingsGroup("App") {
        SwitchSettingRow(Icons.Outlined.OfflinePin, "Keep documents on the phone", "Otherwise each one downloads the first time you open it", s.offlineDocs) { v ->
            store.update { putBoolean("offlineDocs", v) }
            if (v) SyncWorker.now(ctx)
        }
        RowLine()
        val allowed = perms && notificationsAllowed(ctx) && backgroundAllowed(ctx)
        NavRow(Icons.Outlined.VerifiedUser, "Permissions", if (allowed) "All set" else "Needs attention", if (allowed) Tone.GOOD else Tone.BUSY) {
            open(SettingsPage.PERMISSIONS)
        }
    }

    SettingsGroup("Help") {
        val debug = s.debugUntil * 1000 > now
        NavRow(Icons.AutoMirrored.Outlined.HelpOutline, "Help and support", if (debug) "Debug mode is on" else "Check everything, send a report, debug mode", if (debug) Tone.BUSY else null) { open(SettingsPage.HELP) }
    }

    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Hint("Glovebox ${BuildConfig.VERSION_NAME}" + (data.serverVersion.takeIf { it.isNotBlank() }?.let { " · server $it" } ?: ""))
        Hint("github.com/au12/glovebox", Modifier.clickable {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/au12/glovebox".toUri()))
        }.padding(4.dp))
    }
}

/** "This phone's car": the car the dongle and CANary belong to. A menu straight from the row. */
@Composable
fun VehicleRow(s: SettingsSnapshot, data: GarageData, title: String = "This phone's car") {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        NavRow(Icons.Outlined.DirectionsCar, title,
            s.vehicleName.ifBlank { if (data.vehicles.isEmpty()) "Sync first" else "Choose the car you drive" },
            if (s.vehicleId > 0) null else Tone.BUSY, chevron = false) { if (data.vehicles.isNotEmpty()) open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            data.vehicles.forEach { v ->
                DropdownMenuItem(text = { Text(v.name + (v.plate.takeIf { p -> p.isNotBlank() }?.let { p -> " ($p)" } ?: "")) }, onClick = {
                    open = false
                    chooseVehicle(ctx, v.id, v.name, v.odometerUnit)
                })
            }
        }
    }
}

/** Makes [id] the dongle's car: its odometer readings and drives go to it. [moved]: the dongle was in another car before, by the VIN. */
fun chooseVehicle(ctx: android.content.Context, id: Int, name: String, unit: String, moved: Boolean = false) {
    val store = Settings.get(ctx)
    if (store.current.vehicleId != id) {
        if (moved) TripStore.get(ctx).movedOn(store.current.vehicleId)
        TripStore.get(ctx).resetUploadBaseline()
    }
    store.update {
        putInt("vehicleId", id)
        putString("vehicleName", name)
        putString("uploadUnit", if (unit == "km") UploadUnit.KILOMETERS.name else UploadUnit.MILES.name)
    }
    PhoneCanary.configure(ctx)
}

/** This phone's car's CANary device as Glovebox last synced it (the server sends it to people who can edit the car).
 *  CANary's engine in a phone, reading through a dongle, checks in too; that is no device in the car. */
fun phoneCarCanary(s: SettingsSnapshot, data: GarageData): GCanaryDevice? =
    if (s.vehicleId > 0) data.vehicle(s.vehicleId)?.canaryDevice?.takeIf { !it.onPhone } else null

/** "61,234 mi · 2 h ago": the odometer CANary last wrote to the car; null before the first one. */
fun canaryOdometerText(dev: GCanaryDevice?, unit: String?, now: Long): String? =
    dev?.takeIf { it.odometer > 0 }?.let {
        "${java.text.NumberFormat.getIntegerInstance().format(it.odometer)} ${if (unit == "km") "km" else "mi"} · ${relativeTime(it.odometerAt * 1000, now)}"
    }

fun canaryStatus(s: SettingsSnapshot, link: LinkState): Pair<String, Tone> = when {
    s.canaryMac == null -> "Set up" to Tone.IDLE
    link is LinkState.Ready -> "Connected" to Tone.GOOD
    link is LinkState.Elsewhere -> "With another phone" to Tone.GOOD
    link == LinkState.Connecting -> "Connecting" to Tone.BUSY
    link == LinkState.Pairing -> "Signing in" to Tone.BUSY
    link is LinkState.Refused -> "Needs its code" to Tone.BAD
    link is LinkState.Failed -> "Connects in the car" to Tone.IDLE
    else -> "Connects in the car" to Tone.IDLE
}

// ------------------------------------------------------------------- account

@Composable
private fun AccountPage() {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val garage = Garage.get(ctx)
    val data by garage.flow.collectAsStateWithLifecycle()
    val last by garage.lastSync.collectAsStateWithLifecycle()
    val error by garage.lastError.collectAsStateWithLifecycle()
    val outbox by Outbox.get(ctx).items.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    var confirmSignOut by remember { mutableStateOf(false) }

    SettingsGroup(null) {
        InfoRow("Server", s.baseUrl.removePrefix("https://").removePrefix("http://"))
        RowLine()
        InfoRow("Signed in as", s.accountName.ifBlank { "a token" })
        RowLine()
        InfoRow("Last synced", relativeTime(last, now), if (error != null) Tone.BAD else Tone.GOOD)
        if (data.serverVersion.isNotBlank()) {
            RowLine()
            InfoRow("Server version", "Glovebox ${data.serverVersion}")
        }
    }
    if (error != null) Notice(error!!, icon = Icons.Outlined.CloudOff, tone = DueStatus.OVERDUE)
    if (outbox.isNotEmpty()) {
        SettingsGroup("Waiting to send") {
            outbox.forEachIndexed { i, item ->
                if (i > 0) RowLine()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
                        if (item.error != null) Text("Refused: ${item.error}", style = MaterialTheme.typography.bodySmall, color = gb.redText)
                    }
                    if (item.error != null) TextButton(onClick = { Outbox.get(ctx).discard(item.id) }) { Text("Discard") }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        InkButton("Sync now", Modifier.weight(1f), icon = Icons.Outlined.Sync) { SyncWorker.now(ctx) }
        QuietButton("Sign out", Modifier.weight(1f)) { confirmSignOut = true }
    }
    Hint("To sign this phone out from elsewhere: on the web, Admin › Phones & keys (or Phones & keys in your account menu), then Remove.")
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of Glovebox?") },
            text = { Text("The phone's copy of your garage and documents is deleted" +
                (if (outbox.isNotEmpty()) ", and ${outbox.size} unsent record${if (outbox.size == 1) " is" else "s are"} lost." else ".") +
                " The device in the car stays paired.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { GloveboxClient(store.current).signOut() } }
                        SyncWorker.cancel(ctx)
                        Outbox.get(ctx).clear()
                        garage.clear()
                        com.au12.glovebox.data.DocumentStore.clear(ctx)
                        com.au12.glovebox.data.RecordStore.get(ctx).clear()
                        Photos.forget()
                        store.update { putString("apiKey", ""); putString("accountName", "") }
                    }
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------------------- trip detection

@Composable
private fun DrivingPage(activity: MainActivity) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    Hint("How the phone knows it's time to connect to the OBD dongle. A CANary device needs none of this: Android tells the app when it's nearby and awake.")
    SettingsGroup("The car's Bluetooth") {
        BondedDevicePicker(s.carBtMacs, perms) { macs -> store.update { putStringSet("carBtMacs", macs) } }
    }
    Hint("Tick your head unit or wireless Android Auto adapter. With none ticked, anything that says it is car audio counts.")
    SettingsGroup("Also") {
        SwitchSettingRow(Icons.Outlined.Route, "Android Auto", "Projecting to the car counts as a drive", s.useAndroidAuto) {
            store.update { putBoolean("useAndroidAuto", it) }
        }
    }
    Text("Engine running from %.1f V".format(s.voltageThreshold), style = MaterialTheme.typography.titleSmall)
    Slider(
        value = s.voltageThreshold, valueRange = 12.8f..14.0f, steps = 11,
        onValueChange = { v -> store.update { putFloat("voltageThreshold", (v * 10).toInt() / 10f) } },
    )
    Hint("Without Android Auto or car Bluetooth, a jump above this (the alternator charging) starts one look at the car.")
}

@SuppressLint("MissingPermission")
@Composable
private fun BondedDevicePicker(selected: Set<String>, permitted: Boolean, onChange: (Set<String>) -> Unit) {
    val ctx = LocalContext.current
    val devices = remember(permitted) {
        runCatching {
            ctx.getSystemService(BluetoothManager::class.java).adapter.bondedDevices
                .map { (it.name ?: it.address) to it.address }
                .sortedWith(compareByDescending<Pair<String, String>> { it.second in selected }.thenBy { it.first.lowercase() })
        }.getOrDefault(emptyList())
    }
    if (devices.isEmpty()) {
        Hint(if (permitted) "No paired Bluetooth devices." else "Allow Nearby devices to list them.", Modifier.padding(16.dp))
        return
    }
    devices.forEachIndexed { i, (name, mac) ->
        if (i > 0) RowLine()
        val checked = mac in selected
        Row(
            Modifier.fillMaxWidth().clickable { onChange(if (checked) selected - mac else selected + mac) }
                .padding(start = 6.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = { on -> onChange(if (on) selected + mac else selected - mac) })
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
                Text(mac, style = MaterialTheme.typography.bodySmall, color = gb.text3)
            }
        }
    }
}

// ------------------------------------------------------------------- odometer

@Composable
private fun OdometerPage() {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val trips = TripStore.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val trip by trips.flow.collectAsStateWithLifecycle()
    val now = rememberNow()
    Hint("After each drive the dash odometer, read through the dongle, is written to the car in Glovebox as an odometer record.")
    SettingsGroup(null) {
        val nf = java.text.NumberFormat.getIntegerInstance()
        InfoRow("Last sent", if (trip.lastUploadedValue >= 0) "${nf.format(trip.lastUploadedValue)} ${s.uploadUnit.label} · ${relativeTime(trip.lastUploadedAt, now)}" else "Nothing yet")
        if (trip.pendingKm > 0) { RowLine(); InfoRow("Waiting to send", "${nf.format(s.toUploadValue(trip.pendingKm))} ${s.uploadUnit.label}", Tone.BUSY) }
        s.odoSource?.let { RowLine(); InfoRow("Read from", sourceName(it)) }
    }
    if (trip.lastUploadError.isNotBlank()) Notice(trip.lastUploadError, icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        UploadUnit.entries.forEachIndexed { i, u ->
            SegmentedButton(
                selected = s.uploadUnit == u,
                onClick = { store.update { putString("uploadUnit", u.name) }; trips.resetUploadBaseline() },
                shape = SegmentedButtonDefaults.itemShape(i, UploadUnit.entries.size),
            ) { Text(if (u == UploadUnit.MILES) "Miles" else "Kilometres") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        IntField("Offset", s.offset, "± to match the dash", Modifier.weight(1f)) {
            store.update { putInt("offset", it) }; trips.resetUploadBaseline()
        }
        IntField("Smallest change", s.minDelta, "Shorter drives are skipped", Modifier.weight(1f)) {
            store.update { putInt("minDelta", it.coerceAtLeast(0)) }
        }
    }
    OutlinedTextField(value = s.notes, onValueChange = { v -> store.update { putString("notes", v) } },
        label = { Text("Notes on each record") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = s.tag, onValueChange = { v -> store.update { putString("tag", v.trim()) } },
        label = { Text("Tag") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("Lets you filter these records in Glovebox") })
    SettingsGroup(null) {
        SwitchSettingRow(Icons.Outlined.CloudDone, "Send on Wi-Fi only", "Otherwise mobile data is used after a drive", s.wifiOnly) {
            store.update { putBoolean("wifiOnly", it) }
        }
    }
    QuietButton("Find the odometer again", Modifier.fillMaxWidth()) {
        store.update { remove("odoSource"); remove("bmwVariableDlc") }
        EventLog.log("Odometer source reset; will auto-detect on next read")
    }
    Hint("For a dongle that moved to another car, or readings that look wrong.")
}

// ------------------------------------------------------------------- permissions

@Composable
private fun PermissionsPage(activity: MainActivity) {
    val ctx = LocalContext.current
    val perms by activity.permissionsGranted
    val background = backgroundAllowed(ctx)
    val notifications = notificationsAllowed(ctx)
    SettingsGroup(null) {
        ActionRow(Icons.Outlined.Bluetooth, "Nearby devices", "To reach the device in the car", perms, "Allow") { activity.requestPermissions() }
        RowLine()
        ActionRow(Icons.Outlined.NotificationsNone, "Notifications", "Drive summaries and critical alerts", notifications, "Allow") {
            if (Build.VERSION.SDK_INT >= 33 && !notifications) activity.requestPermissions()
            else ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
        }
        RowLine()
        ActionRow(Icons.Outlined.BatteryChargingFull, "Background use", "So a drive is caught with the screen off", background, "Allow") {
            @SuppressLint("BatteryLife")
            val i = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())
            ctx.startActivity(i)
        }
    }
}

private fun notificationsAllowed(ctx: android.content.Context) = Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun backgroundAllowed(ctx: android.content.Context) =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

// ------------------------------------------------------------------- shared rows

/** A labelled card of rows, with hairlines between them. */
@Composable
fun SettingsGroup(label: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = gb.text3, modifier = Modifier.padding(start = 4.dp))
        GbCard(Modifier.fillMaxWidth()) { Column(content = content) }
    }
}

/** Icon · title, with where it stands underneath · › */
@Composable
fun NavRow(icon: ImageVector, title: String, value: String? = null, tone: Tone? = null, chevron: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconChip(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (value != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (tone != null) { StatusDot(tone, 7); Spacer(Modifier.width(6.dp)) }
                Text(value, style = MaterialTheme.typography.bodySmall, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chevron) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = gb.text3)
        else Icon(Icons.Outlined.ArrowDropDown, null, tint = gb.text3)
    }
}

@Composable
fun SwitchSettingRow(icon: ImageVector, title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconChip(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) gb.text else gb.text3)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = gb.text2)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Label ............ ● value */
@Composable
fun InfoRow(label: String, value: String, tone: Tone? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (tone != null) { StatusDot(tone, 8); Spacer(Modifier.width(8.dp)) }
        Text(value, style = MaterialTheme.typography.bodyMedium, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.4f, fill = false))
    }
}

/** A permission or similar: what it's for, and either "Allowed" or a button to fix it. */
@Composable
private fun ActionRow(icon: ImageVector, title: String, subtitle: String, ok: Boolean, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconChip(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = gb.text2)
        }
        if (ok) Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(Tone.GOOD, 8); Spacer(Modifier.width(6.dp))
            Text("Allowed", style = MaterialTheme.typography.bodySmall, color = gb.text2)
        } else TextButton(onClick = onAction) { Text(action) }
    }
}

/** A card that explains one thing to set up, with its buttons under the text. */
@Composable
fun SetupCard(icon: ImageVector, title: String, text: String, content: @Composable ColumnScope.() -> Unit) {
    GbCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(icon, size = 40.dp)
                Spacer(Modifier.width(14.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            content()
        }
    }
}

@Composable
fun PermissionHint(activity: MainActivity) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Hint("Needs the Nearby devices permission first.", Modifier.weight(1f))
        TextButton(onClick = { activity.requestPermissions() }) { Text("Allow") }
    }
}

@Composable
private fun IntField(label: String, value: Int, help: String, modifier: Modifier, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { t -> text = t; t.toIntOrNull()?.let(onChange) },
        label = { Text(label) }, singleLine = true, modifier = modifier,
        supportingText = { Text(help) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
