package com.au12.glovebox.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.data.AuthMode
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.data.UploadUnit
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(activity: MainActivity) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val trips = TripStore.get(ctx)
    val perms by activity.permissionsGranted

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
            .padding(PaddingValues(16.dp, 8.dp, 16.dp, 32.dp)),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ServerSection(store, trips)
        CanaryDeviceSection(activity, perms)
        DongleSection(activity, perms)
        TripDetectionSection(store, perms)
        OdometerSection(store, trips)
        AdvancedSection(activity, store, perms)
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Hint("Glovebox ${BuildConfig.VERSION_NAME}")
            Hint("github.com/au12/glovebox", Modifier.clickable {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/au12/glovebox".toUri()))
            }.padding(4.dp))
        }
    }
}

// ------------------------------------------------------------------- Server

@Composable
private fun ServerSection(store: Settings, trips: TripStore) {
    val ctx = LocalContext.current
    val s by store.flow.collectAsStateWithLifecycle()
    val garage = Garage.get(ctx)
    val data by garage.flow.collectAsStateWithLifecycle()
    val last by garage.lastSync.collectAsStateWithLifecycle()
    val error by garage.lastError.collectAsStateWithLifecycle()
    val outbox by Outbox.get(ctx).items.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    var confirmSignOut by remember { mutableStateOf(false) }

    Section("Glovebox", icon = Icons.Outlined.CloudUpload, subtitle = s.baseUrl.removePrefix("https://")) {
        StatusRow(Icons.Outlined.CheckCircle, "Signed in", s.accountName.ifBlank { "with a token" })
        StatusRow(Icons.Outlined.CloudUpload, "Last synced", relativeTime(last, now), if (error != null) Tone.BAD else Tone.GOOD)
        if (error != null) Hint(error!!)
        if (data.serverVersion.isNotBlank()) Hint("Server Glovebox ${data.serverVersion}")
        if (outbox.isNotEmpty()) {
            Hint("${outbox.size} record${if (outbox.size == 1) "" else "s"} saved on the phone, waiting to be sent:")
            outbox.forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.summary + (item.error?.let { " · refused: $it" } ?: ""), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (item.error != null) OutlinedButton(onClick = { Outbox.get(ctx).discard(item.id) }) { Text("Discard") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Keep all documents on the phone", modifier = Modifier.weight(1f))
            Switch(s.offlineDocs, { v -> store.update { putBoolean("offlineDocs", v) }; if (v) SyncWorker.now(ctx) })
        }
        Hint("Otherwise a document is downloaded the first time you open it.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = { SyncWorker.now(ctx) }) { Text("Sync now") }
            OutlinedButton(onClick = { confirmSignOut = true }) { Text("Sign out") }
        }
        HorizontalDivider()
        Text("This phone's car", style = MaterialTheme.typography.titleSmall)
        Hint("The car the OBD dongle is plugged into. Odometer readings from the drive go to it.")
        SelectField(
            label = "Vehicle",
            value = s.vehicleName,
            placeholder = if (data.vehicles.isEmpty()) "Sync first" else "Choose…",
            options = data.vehicles,
            optionLabel = { it.name + (it.plate.takeIf { p -> p.isNotBlank() }?.let { p -> " ($p)" } ?: "") },
            enabled = data.vehicles.isNotEmpty(),
        ) { v ->
            if (store.current.vehicleId != v.id) trips.resetUploadBaseline()
            store.update {
                putInt("vehicleId", v.id)
                putString("vehicleName", v.name)
                putString("uploadUnit", if (v.odometerUnit == "km") UploadUnit.KILOMETERS.name else UploadUnit.MILES.name)
            }
            com.au12.glovebox.canary.PhoneCanary.configure(ctx)
        }
        if (data.canaryOnServer) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Run CANary's checks on the phone", modifier = Modifier.weight(1f))
                Switch(s.phoneCanary, { v ->
                    store.update { putBoolean("phoneCanary", v) }
                    com.au12.glovebox.canary.PhoneCanary.configure(ctx)
                }, enabled = s.vehicleId > 0)
            }
            Hint("During a drive the dongle also reads the engine for CANary's checks, records the drive and sends it to " +
                "Glovebox afterwards, like a WiCAN Pro. It only reads from the car. A Bluetooth OBD dongle is much slower " +
                "than a WiCAN Pro, so it covers fewer readings, less often. Untested on a car so far.")
        }
    }
    if (confirmSignOut) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of Glovebox?") },
            text = { Text("The phone's copy of your garage and documents is deleted" +
                (if (outbox.isNotEmpty()) ", and ${outbox.size} unsent record${if (outbox.size == 1) " is" else "s are"} lost." else ".") +
                " The dongle stays paired.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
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
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

private sealed interface TestState {
    data object Idle : TestState
    data object Running : TestState
    data class Ok(val msg: String) : TestState
    data class Failed(val msg: String) : TestState
}

@Composable
private fun ResultLabel(text: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null,
            tint = if (ok) toneColor(Tone.GOOD) else MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 2)
    }
}

// ------------------------------------------------------------------- CANary device

@Composable
private fun CanaryDeviceSection(activity: MainActivity, perms: Boolean) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val garage by com.au12.glovebox.data.Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val device = garage.vehicle(s.vehicleId)?.canaryDevice
    // Shown whenever the server has CANary on, not only once Glovebox knows the device: a device that
    // has never checked in over Wi-Fi pairs with the code from its Device page. Hidden on servers
    // without CANary, to keep Settings short.
    if (s.canaryMac == null && device == null && !garage.canaryOnServer) return
    val state by com.au12.glovebox.service.CanaryLinkService.state.collectAsStateWithLifecycle()
    var code by remember { mutableStateOf("") }
    Section("CANary in the car", icon = Icons.Outlined.Bluetooth, subtitle = "A WiCAN Pro running CANary 0.3.0 or later") {
        if (s.canaryMac == null) {
            Hint("Connects to ${device?.name?.ifBlank { null } ?: "the car's CANary"} over Bluetooth while you're in the car: " +
                "its live readings and codes in the app, and its drives sent to Glovebox through the phone when it has no Wi-Fi. " +
                "Switch the ignition on, then look for it." +
                if (device?.linkCode != null) " The pairing code comes from Glovebox." else " You'll need the 6-digit code from CANary's Device page.")
            if (device?.linkCode == null) {
                OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            }
            Button(enabled = perms && (device?.linkCode != null || code.length == 6),
                onClick = { activity.canaryPairing.start(code.takeIf { it.length == 6 }) }) { Text("Look for CANary") }
            if (!perms) Hint("Needs the Nearby devices permission first.")
        } else {
            val (label, tone) = when (val st = state) {
                is com.au12.glovebox.canary.LinkState.Ready -> "Connected" to Tone.GOOD
                com.au12.glovebox.canary.LinkState.Connecting -> "Connecting" to Tone.BUSY
                com.au12.glovebox.canary.LinkState.Pairing -> "Signing in" to Tone.BUSY
                is com.au12.glovebox.canary.LinkState.Refused -> st.reason to Tone.BAD
                is com.au12.glovebox.canary.LinkState.Failed -> st.reason to Tone.IDLE
                com.au12.glovebox.canary.LinkState.Off -> "Connects in the car" to Tone.IDLE
            }
            StatusRow(Icons.Outlined.Bluetooth, s.canaryName ?: "CANary", label, tone)
            if (state is com.au12.glovebox.canary.LinkState.Refused) {
                OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6) }, label = { Text("Pairing code") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { CanaryPairing.retry(ctx, code.takeIf { it.length == 6 }) }) { Text("Connect now") }
                OutlinedButton(onClick = { CanaryPairing.forget(ctx) }) { Text("Forget") }
            }
        }
    }
}

// ------------------------------------------------------------------- Dongle

@Composable
private fun DongleSection(activity: MainActivity, perms: Boolean) {
    val ctx = LocalContext.current
    val store = Settings.get(ctx)
    val s by store.flow.collectAsStateWithLifecycle()
    Section("OBD dongle", icon = Icons.Outlined.Sensors, subtitle = "Veepeak OBDCheck BLE in the driver's footwell") {
        if (s.dongleMac == null) {
            Hint("Plug the dongle in and switch the ignition on, then pair. Don't pair it in Android's " +
                "Bluetooth settings - Glovebox talks to it over Bluetooth LE directly.")
            Button(enabled = perms, onClick = { activity.pairing.start() }) { Text("Pair dongle") }
            if (!perms) Hint("Needs the Nearby devices permission first.")
        } else {
            val associated = remember(s.dongleMac) { DonglePairing.isAssociated(ctx, s.dongleMac) }
            StatusRow(Icons.Outlined.Bluetooth, s.dongleName ?: "OBD dongle", s.dongleMac!!,
                if (associated) Tone.GOOD else Tone.BAD)
            if (!associated) Hint("The system pairing is missing - unpair and pair again.")
            StatusRow(Icons.Outlined.Speed, "Odometer source",
                s.odoSource?.let(::sourceName) ?: "Detected on first read")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { DonglePairing.unpair(ctx) }) { Text("Unpair") }
                OutlinedButton(onClick = {
                    store.update { remove("odoSource"); remove("bmwVariableDlc") }
                    EventLog.log("Odometer source reset; will auto-detect on next read")
                }) { Text("Re-detect source") }
            }
        }
    }
}

// ------------------------------------------------------------------- Trip detection

@Composable
private fun TripDetectionSection(store: Settings, perms: Boolean) {
    val s by store.flow.collectAsStateWithLifecycle()
    Section("Trip detection", icon = Icons.Outlined.Route, subtitle = "How the app knows you're driving") {
        Text("Car Bluetooth", style = MaterialTheme.typography.labelLarge)
        Hint("Glovebox only connects to the dongle after your phone joins one of these (your wireless " +
            "Android Auto adapter or head unit), and lets go when it disconnects. With none ticked, any " +
            "device that reports itself as car audio counts.")
        BondedDevicePicker(s.carBtMacs, perms) { macs -> store.update { putStringSet("carBtMacs", macs) } }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SwitchRow("Android Auto", "Treat projecting to the car as a trip signal", s.useAndroidAuto) {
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
        Hint(if (permitted) "No paired Bluetooth devices." else "Grant the Nearby devices permission to list devices.")
        return
    }
    Column {
        devices.forEach { (name, mac) ->
            val checked = mac in selected
            Row(
                Modifier.fillMaxWidth().clickable { onChange(if (checked) selected - mac else selected + mac) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = { on -> onChange(if (on) selected + mac else selected - mac) })
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                    Text(mac, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ------------------------------------------------------------------- Odometer

@Composable
private fun OdometerSection(store: Settings, trips: TripStore) {
    val s by store.flow.collectAsStateWithLifecycle()
    Section("Odometer records", icon = Icons.Outlined.Speed, subtitle = "What gets written to LubeLogger") {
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
            IntField("Min. change", s.minDelta, "Skip smaller trips", Modifier.weight(1f)) {
                store.update { putInt("minDelta", it.coerceAtLeast(0)) }
            }
        }
        OutlinedTextField(value = s.notes, onValueChange = { v -> store.update { putString("notes", v) } },
            label = { Text("Notes") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = s.tag, onValueChange = { v -> store.update { putString("tag", v.trim()) } },
            label = { Text("Tag") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("Lets you filter the app's records in Glovebox") })
        SwitchRow("Upload on Wi-Fi only", "Otherwise mobile data is used after a trip", s.wifiOnly) {
            store.update { putBoolean("wifiOnly", it) }
        }
    }
}

// ------------------------------------------------------------------- Advanced

@Composable
private fun AdvancedSection(activity: MainActivity, store: Settings, perms: Boolean) {
    val ctx = LocalContext.current
    val s by store.flow.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    Section("Advanced", icon = Icons.Outlined.Tune, trailing = {
        IconButton(onClick = { open = !open }) {
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Collapse" else "Expand")
        }
    }) {
        AnimatedVisibility(open) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ignition voltage: %.1f V".format(s.voltageThreshold), style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = s.voltageThreshold, valueRange = 12.8f..14.0f, steps = 11,
                    onValueChange = { v -> store.update { putFloat("voltageThreshold", (v * 10).toInt() / 10f) } },
                )
                Hint("Without Android Auto or car Bluetooth, a jump above this (alternator charging) triggers one check of the car.")
                OutlinedTextField(
                    value = s.dongleNamePattern,
                    onValueChange = { v -> store.update { putString("dongleNamePattern", v) } },
                    label = { Text("Dongle name filter (regex)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val ignoring = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
                StatusRow(Icons.Outlined.CheckCircle, "Background use", if (ignoring) "Unrestricted" else "Optimised",
                    if (ignoring) Tone.GOOD else Tone.BUSY)
                if (!ignoring) {
                    FilledTonalButton(onClick = {
                        @SuppressLint("BatteryLife")
                        val i = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            "package:${ctx.packageName}".toUri())
                        ctx.startActivity(i)
                    }) { Text("Allow background use") }
                }
                StatusRow(Icons.Outlined.Bluetooth, "Nearby devices", if (perms) "Granted" else "Not granted",
                    if (perms) Tone.GOOD else Tone.BAD)
                if (!perms) Button(onClick = { activity.requestPermissions() }) { Text("Grant permission") }
            }
        }
        if (!open) Hint("Ignition voltage, dongle name filter, background permissions")
    }
}

// ------------------------------------------------------------------- shared bits

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(subtitle)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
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
