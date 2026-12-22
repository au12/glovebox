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
    HOME("Settings"), ACCOUNT("Glovebox account"), CANARY("CANary"), CANARY_SETUP("Set up CANary"),
    DONGLE("OBD dongle"), DRIVING("Knowing you're in the car"), ODOMETER("Odometer records"), PERMISSIONS("Permissions"),
    ADVANCED("Advanced"), HELP("Help and support"), CHECK("Check everything"),
}

@Composable
fun SettingsScreen(activity: MainActivity, onOpenCanary: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    var checkFrom by rememberSaveable { mutableStateOf(SettingsPage.HELP) }
    fun back() { page = when { page == SettingsPage.CANARY_SETUP && s.canaryMac != null -> SettingsPage.CANARY; page == SettingsPage.CHECK -> checkFrom; else -> SettingsPage.HOME } }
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
                    SettingsPage.CANARY -> CanaryPage(activity, onOpenCanary, onSetUp = { page = SettingsPage.CANARY_SETUP }, onForgotten = { page = SettingsPage.HOME },
                        onCheck = { checkFrom = SettingsPage.CANARY; page = SettingsPage.CHECK }, onAccount = account)
                    SettingsPage.CANARY_SETUP -> CanarySetupFlow(activity, onOpenCanary, onDone = { page = SettingsPage.CANARY })
                    SettingsPage.DONGLE -> DonglePage(activity)
                    SettingsPage.DRIVING -> DrivingPage(activity)
                    SettingsPage.ODOMETER -> OdometerPage()
                    SettingsPage.PERMISSIONS -> PermissionsPage(activity)
                    SettingsPage.ADVANCED -> AdvancedPage()
                    SettingsPage.HELP -> HelpPage { checkFrom = SettingsPage.HELP; page = SettingsPage.CHECK }
                    SettingsPage.CHECK -> CheckPage(activity, onPair = { page = SettingsPage.CANARY_SETUP }, onOpenCanary, account, onChooseCar = { page = SettingsPage.CANARY })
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
    if (!perms) Notice("Glovebox can't reach the dongle or CANary without the Nearby devices permission.", Modifier.clickable { activity.requestPermissions() },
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

    val carCanary = phoneCarCanary(s, data)
    val canaryReads = s.canaryMac != null || carCanary != null
    SettingsGroup("This phone") {
        VehicleRow(s, data)
        // The owner account sees CANary even while it is off on the server: setting it up switches it on.
        if (data.canaryOnServer || s.canaryMac != null || data.account.owner) {
            RowLine()
            val (text, tone) = if (s.canaryMac == null) "Set up" to Tone.IDLE else canaryLine(facts)
            NavRow(Icons.Outlined.MonitorHeart, "CANary", text, tone) {
                open(if (s.canaryMac == null) SettingsPage.CANARY_SETUP else SettingsPage.CANARY)
            }
        }
        RowLine()
        NavRow(Icons.Outlined.Sensors, "OBD dongle",
            s.dongleName?.let { n -> n + (s.odoSource?.let { " · ${sourceName(it)}" } ?: "") }
                ?: if (canaryReads) "Not needed: CANary reads the odometer" else "Not paired",
            if (s.dongleMac != null) Tone.GOOD else Tone.IDLE) { open(SettingsPage.DONGLE) }
    }

    SettingsGroup("Driving") {
        val cars = s.carBtMacs.size
        NavRow(Icons.Outlined.Route, "In the car",
            (if (cars == 0) "Any car audio" else "$cars car Bluetooth device${if (cars == 1) "" else "s"}") + if (s.useAndroidAuto) " · Android Auto" else "") {
            open(SettingsPage.DRIVING)
        }
        RowLine()
        NavRow(Icons.Outlined.Speed, "Odometer records",
            if (s.dongleMac == null && canaryReads) "Written by CANary" + (canaryOdometerText(carCanary, data.vehicle(s.vehicleId)?.odometerUnit, now)?.let { " · $it" } ?: "")
            else (if (s.uploadUnit == UploadUnit.MILES) "Miles" else "Kilometres") + (if (s.offset != 0) " · offset ${if (s.offset > 0) "+" else ""}${s.offset}" else "") +
                if (s.wifiOnly) " · Wi-Fi only" else "") { open(SettingsPage.ODOMETER) }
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
        RowLine()
        NavRow(Icons.Outlined.Tune, "Advanced", "For an OBD dongle: ignition voltage, which names count") { open(SettingsPage.ADVANCED) }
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
private fun VehicleRow(s: SettingsSnapshot, data: GarageData) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        NavRow(Icons.Outlined.DirectionsCar, "This phone's car",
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

/** Makes [id] this phone's car: odometer readings and CANary go to it. */
fun chooseVehicle(ctx: android.content.Context, id: Int, name: String, unit: String) {
    val store = Settings.get(ctx)
    if (store.current.vehicleId != id) TripStore.get(ctx).resetUploadBaseline()
    store.update {
        putInt("vehicleId", id)
        putString("vehicleName", name)
        putString("uploadUnit", if (unit == "km") UploadUnit.KILOMETERS.name else UploadUnit.MILES.name)
    }
    PhoneCanary.configure(ctx)
}

/** This phone's car's CANary as Glovebox last synced it (the server sends it to people who can edit the car). */
fun phoneCarCanary(s: SettingsSnapshot, data: GarageData): GCanaryDevice? =
    if (s.vehicleId > 0) data.vehicle(s.vehicleId)?.canaryDevice else null

/** "61,234 mi · 2 h ago": the odometer CANary last wrote to the car; null before the first one. */
fun canaryOdometerText(dev: GCanaryDevice?, unit: String?, now: Long): String? =
    dev?.takeIf { it.odometer > 0 }?.let {
        "${java.text.NumberFormat.getIntegerInstance().format(it.odometer)} ${if (unit == "km") "km" else "mi"} · ${relativeTime(it.odometerAt * 1000, now)}"
    }

fun canaryStatus(s: SettingsSnapshot, link: LinkState): Pair<String, Tone> = when {
    s.canaryMac == null -> "Set up" to Tone.IDLE
    link is LinkState.Ready -> "Connected" to Tone.GOOD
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
                " The dongle and CANary stay paired.") },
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

// ------------------------------------------------------------------- dongle

@Composable
private fun DonglePage(activity: MainActivity) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    val now = rememberNow()
    val carCanary = phoneCarCanary(s, data)
    if (s.dongleMac == null && (s.canaryMac != null || carCanary != null)) {
        Notice("You don't need a dongle for the ${s.vehicleName.ifBlank { "this car" }}. Its CANary reads the odometer and writes it to Glovebox " +
            "whenever it checks in" + (canaryOdometerText(carCanary, data.vehicle(s.vehicleId)?.odometerUnit, now)?.let { " (last: $it)." } ?: "."),
            icon = Icons.Outlined.CheckCircle, tone = DueStatus.OK)
    }
    if (s.dongleMac == null) {
        SetupCard(Icons.Outlined.Sensors, "Pair an OBD dongle",
            "For a car without CANary. A Bluetooth LE OBD dongle (like the Veepeak OBDCheck BLE) reads the odometer on every drive, " +
                "and Glovebox writes it to the car. Plug it in, switch the ignition on, then tap Pair. " +
                "Don't pair it in Android's Bluetooth settings: Glovebox talks to it directly.") {
            InkButton("Pair dongle", Modifier.fillMaxWidth(), icon = Icons.Outlined.Bluetooth, enabled = perms) { activity.pairing.start() }
            if (!perms) PermissionHint(activity)
        }
    } else {
        val associated = remember(s.dongleMac) { DonglePairing.isAssociated(ctx, s.dongleMac) }
        SettingsGroup(null) {
            InfoRow(s.dongleName ?: "OBD dongle", s.dongleMac!!, if (associated) Tone.GOOD else Tone.BAD)
            RowLine()
            InfoRow("Odometer from", s.odoSource?.let(::sourceName) ?: "Found on the first read")
        }
        if (!associated) Notice("Android has lost the pairing. Unpair and pair again.", icon = Icons.Outlined.ReportProblem, tone = DueStatus.URGENT)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Find the odometer again", Modifier.weight(1f)) {
                store.update { remove("odoSource"); remove("bmwVariableDlc") }
                EventLog.log("Odometer source reset; will auto-detect on next read")
            }
            QuietButton("Unpair", Modifier.weight(0.6f)) { DonglePairing.unpair(ctx) }
        }
    }
    // A WiCAN with CANary does all of this itself; the phone's own checks are for a car with only a dongle.
    if (data.canaryOnServer && s.canaryMac == null && carCanary == null) {
        SettingsGroup("CANary with this dongle") {
            SwitchSettingRow(Icons.Outlined.MonitorHeart, "Run CANary's checks on the phone",
                "Untested in a car so far", s.phoneCanary, enabled = s.vehicleId > 0) { v ->
                store.update { putBoolean("phoneCanary", v) }
                PhoneCanary.configure(ctx)
            }
        }
        Hint("Without a CANary device in the car, the dongle can also read the engine during a drive for CANary's checks, record the drive and send it to " +
            "Glovebox afterwards. It only reads from the car, and it is much slower than a CANary device, so it covers fewer readings, less often.")
    }
}

// ------------------------------------------------------------------- trip detection

@Composable
private fun DrivingPage(activity: MainActivity) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    Hint("How Glovebox knows a drive has started, for the OBD dongle. CANary needs none of this: Android tells the app when it's nearby and awake.")
    SettingsGroup("The car's Bluetooth") {
        BondedDevicePicker(s.carBtMacs, perms) { macs -> store.update { putStringSet("carBtMacs", macs) } }
    }
    Hint("Tick your head unit or wireless Android Auto adapter. With none ticked, anything that says it is car audio counts.")
    SettingsGroup("Also") {
        SwitchSettingRow(Icons.Outlined.Route, "Android Auto", "Projecting to the car counts as a drive", s.useAndroidAuto) {
            store.update { putBoolean("useAndroidAuto", it) }
        }
    }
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
    val now = rememberNow()
    val carCanary = phoneCarCanary(s, data)
    if (s.canaryMac != null || carCanary != null) {
        val car = s.vehicleName.ifBlank { "this car" }
        val last = canaryOdometerText(carCanary, data.vehicle(s.vehicleId)?.odometerUnit, now)
        if (carCanary?.recordsOdometer == false) {
            Notice("CANary's odometer records are switched off for the $car. To switch them on: on the web, open the car's CANary tab, then its settings.",
                icon = Icons.Outlined.ReportProblem, tone = DueStatus.SOON)
        } else {
            Notice("CANary writes the $car's odometer to Glovebox each time it checks in: one record a day, only ever going up." +
                (last?.let { " Last: $it." } ?: " The first one comes with its first check-in after a drive."),
                icon = Icons.Outlined.CheckCircle, tone = DueStatus.OK)
        }
        if (s.dongleMac == null) {
            Hint("The settings below are only for an OBD dongle, which this car doesn't need.")
        }
    }
    Hint("With an OBD dongle, its reading is written to the car in Glovebox after each drive, as an odometer record.")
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
}

// ------------------------------------------------------------------- permissions

@Composable
private fun PermissionsPage(activity: MainActivity) {
    val ctx = LocalContext.current
    val perms by activity.permissionsGranted
    val background = backgroundAllowed(ctx)
    val notifications = notificationsAllowed(ctx)
    SettingsGroup(null) {
        ActionRow(Icons.Outlined.Bluetooth, "Nearby devices", "To reach the dongle and CANary", perms, "Allow") { activity.requestPermissions() }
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

// ------------------------------------------------------------------- advanced

@Composable
private fun AdvancedPage() {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    Text("Ignition voltage: %.1f V".format(s.voltageThreshold), style = MaterialTheme.typography.titleSmall)
    Slider(
        value = s.voltageThreshold, valueRange = 12.8f..14.0f, steps = 11,
        onValueChange = { v -> store.update { putFloat("voltageThreshold", (v * 10).toInt() / 10f) } },
    )
    Hint("Without Android Auto or car Bluetooth, a jump above this (the alternator charging) starts one check of the car.")
    OutlinedTextField(
        value = s.dongleNamePattern,
        onValueChange = { v -> store.update { putString("dongleNamePattern", v) } },
        label = { Text("Dongle name filter (regex)") }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("Which Bluetooth names count as an OBD dongle when pairing") },
    )
}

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
