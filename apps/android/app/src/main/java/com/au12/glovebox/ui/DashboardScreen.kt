package com.au12.glovebox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.DongleState
import com.au12.glovebox.data.Garage
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.UploadUnit
import kotlin.math.roundToLong
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.service.TripService
import com.au12.glovebox.upload.UploadWorker
import java.text.NumberFormat

/**
 * The Drive tab: the odometer of the car you are in (or were in last) and what is connecting to it. It reads the
 * same for a car with CANary (which records the odometer itself) and one with a plain OBD dongle, and never asks
 * for both. In another car of the garage it is that car's.
 */
@Composable
fun DashboardScreen(activity: MainActivity, onOpenSettings: () -> Unit, onOpenCanary: () -> Unit, onAddCar: (Int) -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val trip by TripStore.get(ctx).flow.collectAsStateWithLifecycle()
    val live by LiveStatus.flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val link by CanaryLinkService.state.collectAsStateWithLifecycle()
    val perms by activity.permissionsGranted
    val now = rememberNow()
    val nf = remember { NumberFormat.getIntegerInstance() }
    val car = rememberCarNow()
    val carCanary = data.vehicle(car.id)?.canaryDevice?.takeIf { !it.onPhone }
    // the dongle counts while the phone is in its car
    val hasDongle = s.dongleMac != null && (s.canaryMac == null || car.id == s.vehicleId)
    val hasCanary = s.canaryMac != null || carCanary != null
    val carUnit = if (data.vehicle(car.id)?.odometerUnit == "km") "km" else "mi"
    val newCar = data.newCars.firstOrNull { c -> c.device == (link as? LinkState.Ready)?.deviceId } ?: data.newCars.firstOrNull().takeIf { car.id == 0 && s.canaryMac != null }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        (link as? LinkState.Elsewhere)?.let { e -> ElsewhereCard(data.phoneWithCanary(e.by)) { CanaryLinkService.take(ctx) } }
        // ---------------------------------------------------------------- hero
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Speed, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("ODOMETER", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    if (hasDongle) TripPill(live.phase, live.serviceRunning, live.tripStartKm, trip.lastKm, s.uploadUnit)
                    else if (s.canaryMac != null) {
                        val (text, tone) = canaryStatus(s, link)
                        StatusPill("CANary · $text", tone, MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                    }
                }
                Spacer(Modifier.size(14.dp))
                // The dongle's own reading when it has one, else what CANary last wrote to Glovebox
                val fromDongle = hasDongle && trip.lastKm > 0
                val fromCanary = !fromDongle && (carCanary?.odometer ?: 0) > 0
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(when {
                        fromDongle -> nf.format(s.toUploadValue(trip.lastKm))
                        fromCanary -> nf.format(carCanary!!.odometer)
                        else -> "—"
                    }, style = OdometerStyle)
                    Spacer(Modifier.width(8.dp))
                    Text(if (fromDongle) s.uploadUnit.label else carUnit, style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 8.dp))
                }
                Text(
                    when {
                        fromDongle -> "Read by the ${s.dongleName ?: "OBD dongle"} · ${relativeTime(trip.lastKmAt, now)}"
                        newCar != null && car.id == 0 -> "This car isn't in your garage yet. Its drives are kept until you add it."
                        fromCanary -> "Written to Glovebox by CANary · ${relativeTime(carCanary!!.odometerAt * 1000, now)}"
                        hasCanary -> "CANary sends it with its first check-in after a drive"
                        hasDongle -> "Appears after your first drive"
                        else -> "Add the device in your car and it fills in by itself"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                )
                if (newCar != null && car.id == 0) {
                    Spacer(Modifier.size(14.dp))
                    InkButton("Add the car", icon = Icons.Outlined.Add) { onAddCar(newCar.id) }
                }
                if (hasDongle || s.canaryMac != null) {
                    Spacer(Modifier.size(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasDongle) {
                            Button(
                                enabled = perms,
                                onClick = { TripService.send(ctx, TripService.ACTION_READ_NOW) },
                                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                            ) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Read now")
                            }
                            if (trip.pendingKm > 0 && s.lubeLoggerConfigured) OutlinedButton(
                                onClick = { UploadWorker.enqueue(ctx, "manual") },
                                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                            ) {
                                Icon(Icons.Outlined.CloudUpload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Send now")
                            }
                        }
                        if (s.canaryMac != null || PhoneCanary.enabled(ctx)) {
                            val open: @Composable () -> Unit = {
                                Icon(Icons.Outlined.MonitorHeart, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (PhoneCanary.pagesHere(ctx)) "Live data" else "Open CANary")
                            }
                            if (hasDongle) OutlinedButton(onClick = onOpenCanary, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) { open() }
                            else Button(onClick = onOpenCanary, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) { open() }
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------------------- setup checklist
        val steps = listOfNotNull(
            "Add the device in the car" to (hasCanary || s.dongleMac != null),
            if (s.dongleMac != null || !data.canaryByVin) (if (s.dongleMac != null) "Choose the dongle's car" else "Choose this phone's car") to (s.vehicleId > 0) else null,
            "Allow Nearby devices, so the phone can reach it" to perms,
        )
        if (steps.any { !it.second }) {
            Section("Finish setting up", subtitle = "${steps.count { it.second }} of ${steps.size} done") {
                steps.forEach { (label, done) ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !done) {
                            if (!perms && label.startsWith("Allow")) activity.requestPermissions() else onOpenSettings()
                        }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (done) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                            tint = if (done) toneColor(Tone.GOOD) else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                            color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        if (!done) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                            tint = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }

        // ---------------------------------------------------------------- in the car
        Section("In the car", icon = Icons.Outlined.Link) {
            if (s.canaryMac != null) {
                val (text, tone) = canaryStatus(s, link)
                StatusRow(Icons.Outlined.MonitorHeart, "CANary", text, tone)
            }
            if (s.dongleMac != null || s.canaryMac == null) {
                val (dongleText, dongleTone) = when {
                    s.dongleMac == null -> (if (hasCanary) "Not on this phone" else "None yet") to Tone.IDLE
                    live.dongle == DongleState.CONNECTED -> "Connected" to Tone.GOOD
                    live.dongle == DongleState.ERROR -> "Problem" to Tone.BAD
                    live.dongle in listOf(DongleState.CONNECTING, DongleState.WAITING, DongleState.INITIALISING) ->
                        live.dongle.label.removeSuffix("…") to Tone.BUSY
                    else -> "Asleep until the next drive" to Tone.IDLE
                }
                StatusRow(Icons.Outlined.Sensors, s.dongleName ?: "Car device", dongleText, dongleTone)
            }
            StatusRow(Icons.Outlined.Bluetooth, "Car Bluetooth",
                when { live.carBluetooth -> "Connected"; s.carBtMacs.isEmpty() -> "Any car audio counts"; else -> "Not connected" },
                if (live.carBluetooth) Tone.GOOD else Tone.IDLE)
            if (s.useAndroidAuto) StatusRow(Icons.Outlined.DirectionsCar, "Android Auto",
                if (live.androidAuto) "Projecting" else "Not projecting",
                if (live.androidAuto) Tone.GOOD else Tone.IDLE)
            if (hasDongle) StatusRow(Icons.Outlined.BatteryChargingFull, "Car battery",
                live.voltage?.let { "%.1f V".format(it) } ?: "Read during a drive")
            if (live.phase == TripPhase.ACTIVE && live.engineRpm != null) {
                StatusRow(Icons.Outlined.Autorenew, "Engine", "${live.engineRpm} rpm")
            }
            if (live.message.isNotBlank() && live.dongle == DongleState.ERROR) {
                ProblemBanner(live.message)
            }
            if (live.elmVersion.isNotBlank() && live.dongle == DongleState.CONNECTED) Hint(live.elmVersion)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint(
                    when {
                        hasDongle && live.serviceRunning -> "Connected while you're in the car; lets go when you leave"
                        hasDongle -> "Connects by itself when your phone joins the car's Bluetooth, and lets go when you leave. Nothing runs at home."
                        s.canaryMac != null -> "Connects by itself whenever CANary is awake nearby. Nothing runs while the car stands still."
                        else -> "Nothing to connect to yet"
                    },
                    Modifier.weight(1f),
                )
                if (hasDongle) {
                    if (live.serviceRunning) {
                        TextButton(onClick = { TripService.send(ctx, TripService.ACTION_STOP) }) { Text("Let go") }
                    } else {
                        TextButton(enabled = perms, onClick = { TripService.start(ctx, "manual connect") }) { Text("Connect now") }
                    }
                } else if (s.canaryMac != null && link !is LinkState.Ready && link !is LinkState.Elsewhere) {
                    TextButton(enabled = perms, onClick = { CanaryPairing.retry(ctx, null) }) { Text("Connect now") }
                }
            }
        }

        // ---------------------------------------------------------------- cars whose CANary this phone doesn't know yet
        data.vehicles.filter { v -> v.canEdit && v.canaryDevice?.let { d -> !d.onPhone && d.id.isNotBlank() && s.canaries.none { it.device == d.id } } == true }
            .forEach { v -> ConnectCard(v) { activity.connectCanary(v.canaryDevice!!.id) } }

        // ---------------------------------------------------------------- the dongle's odometer records
        if (hasDongle) {
            Section("Sent to Glovebox", icon = Icons.Outlined.CloudUpload,
                subtitle = s.vehicleName.ifBlank { "No car chosen for this phone" }) {
                StatusRow(Icons.Outlined.CheckCircle, "Last sent",
                    if (trip.lastUploadedValue >= 0) "${nf.format(trip.lastUploadedValue)} ${s.uploadUnit.label} · ${relativeTime(trip.lastUploadedAt, now)}"
                    else "Nothing yet")
                StatusRow(Icons.Outlined.CloudUpload, "Waiting to send",
                    if (trip.pendingKm > 0) "${nf.format(s.toUploadValue(trip.pendingKm))} ${s.uploadUnit.label}" else "Nothing",
                    if (trip.pendingKm > 0) Tone.BUSY else null)
                if (trip.lastUploadError.isNotBlank()) ProblemBanner(trip.lastUploadError)
                if (!s.lubeLoggerConfigured) {
                    FilledTonalButton(onClick = onOpenSettings) { Text("Choose this phone's car") }
                }
            }
        }
    }
}

@Composable
private fun TripPill(phase: TripPhase, running: Boolean, startKm: Long, lastKm: Long, unit: UploadUnit) {
    val container = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
    when {
        phase == TripPhase.ACTIVE -> {
            val km = if (startKm > 0 && lastKm > 0) lastKm - startKm else 0
            val d = if (unit == UploadUnit.MILES) (km * SettingsSnapshot.KM_TO_MI).roundToLong() else km
            StatusPill("Driving · +$d ${unit.label}", Tone.GOOD, container)
        }
        running -> StatusPill("Waiting for ignition", Tone.BUSY, container)
        else -> StatusPill("Parked", Tone.IDLE, container)
    }
}

@Composable
private fun ProblemBanner(text: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer,
                fontWeight = FontWeight.Medium)
        }
    }
}
