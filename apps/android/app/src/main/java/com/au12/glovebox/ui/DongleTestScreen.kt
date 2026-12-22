package com.au12.glovebox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.dongle.DongleTester
import com.au12.glovebox.dongle.Nearby

/**
 * Test an OBD dongle: find out what one is and can do, and send the result. For anyone with a dongle nobody has
 * tried yet; needs no account, no car device and, for the first half, no car.
 */
@Composable
fun DongleTestPage(allowed: Boolean, onAllow: () -> Unit) {
    val ctx = LocalContext.current
    val state by DongleTester.state.collectAsStateWithLifecycle()
    var withCar by rememberSaveable { mutableStateOf(true) }
    val searching = state is DongleTester.State.Idle
    val scan = rememberNearby(allowed && searching)
    val found by scan.found.collectAsStateWithLifecycle()
    // the phone going to sleep would cut a test short
    DisposableEffect(state is DongleTester.State.Running) {
        val w = (ctx as? ComponentActivity)?.window
        if (state is DongleTester.State.Running) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DongleTestBody(state, found, withCar, { withCar = it }, allowed, onAllow, { DongleTester.start(ctx, it, withCar, scan) })
}

@Composable
fun DongleTestBody(state: DongleTester.State, found: List<Nearby>, withCar: Boolean, onWithCar: (Boolean) -> Unit, allowed: Boolean, onAllow: () -> Unit, onPick: (Nearby) -> Unit) {
    val ctx = LocalContext.current
    var said by remember(state) { mutableStateOf<String?>(null) }
    when (state) {
        is DongleTester.State.Idle -> {
            Hint("Have an OBD dongle that isn't supported, or acts up? This finds out how it connects, which commands it knows and how quick it is, and puts it in one file to send in. " +
                "That file is what's needed to support it. It takes about a minute, only reads, and changes nothing in the car.")
            SettingsGroup(null) {
                SwitchSettingRow(Icons.Outlined.DirectionsCar, "Test it with the car", if (withCar) "Plug it in and switch the ignition on, engine off" else "Only the dongle itself; the car half is what helps most", withCar, onChange = onWithCar)
            }
            if (!allowed) SetupCard(Icons.Outlined.ReportProblem, "Allow Nearby devices", "To find the dongle, the app needs Android's Nearby devices permission. It isn't used for your location.") {
                InkButton("Allow", Modifier.fillMaxWidth(), onClick = onAllow)
            } else {
                NearbyList(found, canaries = false, onPick)
                Hint("Tap your dongle. A classic Bluetooth one has to be paired first (its code is usually 1234 or 0000). For a Wi-Fi dongle, join its network in Android's settings, then come back. " +
                    "Another app that's connected to the dongle has to be closed.")
            }
        }
        is DongleTester.State.Running -> SetupCard(Icons.Outlined.Science, "Testing ${state.name}", "Keep the phone near it, and the ignition on.") {
            LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = gb.amber, trackColor = gb.line)
            Text(state.doing, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            QuietButton("Stop", Modifier.fillMaxWidth()) { DongleTester.cancel() }
        }
        is DongleTester.State.Failed -> SetupCard(Icons.Outlined.ReportProblem, "The test didn't work", state.why) {
            InkButton("Try again", Modifier.fillMaxWidth()) { DongleTester.reset() }
        }
        is DongleTester.State.Done -> {
            SetupCard(if (state.verdict in setOf("full", "good")) Icons.Outlined.CheckCircle else Icons.Outlined.ReportProblem, state.name, state.summary) {
                Text("${state.file.name}. It leaves out Bluetooth addresses and the last six characters of the VIN.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
                InkButton("Share the file", Modifier.fillMaxWidth(), icon = Icons.Outlined.Share) { ctx.startActivity(DongleTester.shareIntent(ctx, state.file)) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuietButton("Save", Modifier.weight(1f), icon = Icons.Outlined.Download) { said = if (DongleTester.save(ctx, state.file)) "Saved to Downloads." else "The phone wouldn't save it." }
                    QuietButton("Copy result", Modifier.weight(1f), icon = Icons.Outlined.ContentCopy) {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Dongle", "${state.name}: ${state.summary}")); said = "Copied."
                    }
                }
                QuietButton("Send it on GitHub", Modifier.fillMaxWidth(), icon = Icons.Outlined.OpenInNew) {
                    DongleTester.save(ctx, state.file)
                    ctx.startActivity(DongleTester.issueIntent(state.name))
                }
                Text(said ?: "Sending it on GitHub saves the file to Downloads and opens a form; attach the file there.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
            }
            if (!state.sawCar && withCar) Notice("No car answered. If it was plugged in, switch the ignition on and test again: that half says most.", icon = Icons.Outlined.DirectionsCar, tone = DueStatus.SOON)
            QuietButton("Test another", Modifier.fillMaxWidth()) { DongleTester.reset() }
        }
    }
}
