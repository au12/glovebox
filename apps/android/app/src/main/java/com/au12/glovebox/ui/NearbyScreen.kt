package com.au12.glovebox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.dongle.Nearby
import com.au12.glovebox.dongle.NearbyScan

/** Looks around while it is on screen. */
@Composable
fun rememberNearby(allowed: Boolean): NearbyScan {
    val ctx = LocalContext.current
    val scan = remember { NearbyScan(ctx.applicationContext) }
    DisposableEffect(allowed) {
        if (allowed) scan.start()
        onDispose { scan.stop() }
    }
    return scan
}

/** What is around, the likeliest first; the rest of the neighbourhood only on request. [canaries]: list CANary devices too. */
@Composable
fun NearbyList(found: List<Nearby>, canaries: Boolean, onPick: (Nearby) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    val likely = found.filter { it.score > 0 && (canaries || it.kind != Nearby.Kind.CANARY) }
    val rest = found.filter { it.score == 0 && it.kind == Nearby.Kind.BLE }.sortedByDescending { it.name.isNotBlank() }
    SettingsGroup("Nearby") {
        likely.forEachIndexed { i, n -> if (i > 0) RowLine(); NearbyRow(n, onPick) }
        if (likely.isNotEmpty()) RowLine()
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(14.dp))
            Text(if (likely.isEmpty()) "Looking…" else "Still looking…", style = MaterialTheme.typography.bodyMedium, color = gb.text2, modifier = Modifier.weight(1f))
            if (rest.isNotEmpty() && !all) TextButton(onClick = { all = true }) { Text("Not in the list?") }
        }
    }
    if (all) SettingsGroup("Everything else on Bluetooth") {
        rest.take(40).forEachIndexed { i, n -> if (i > 0) RowLine(); NearbyRow(n, onPick) }
        if (rest.isEmpty()) InfoRow("Nothing else", "")
    }
}

@Composable
private fun NearbyRow(n: Nearby, onPick: (Nearby) -> Unit) {
    val what = when {
        n.kind == Nearby.Kind.CANARY -> "CANary device"
        n.kind == Nearby.Kind.WIFI -> "Wi-Fi dongle at ${n.address}"
        n.kind == Nearby.Kind.CLASSIC -> "OBD dongle, classic Bluetooth" + if (n.bonded) "" else ", not paired yet"
        n.score >= 2 -> "OBD dongle, Bluetooth LE"
        n.score == 1 -> "May be an OBD dongle"
        else -> "Bluetooth LE"
    } + (n.rssi?.let { if (it > -60) ", very near" else if (it > -80) ", near" else ", further away" } ?: "")
    Row(Modifier.fillMaxWidth().clickable { onPick(n) }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconChip(when {
            n.kind == Nearby.Kind.CANARY -> Icons.Outlined.MonitorHeart
            n.kind == Nearby.Kind.WIFI -> Icons.Outlined.Wifi
            n.score > 0 -> Icons.Outlined.Sensors
            else -> Icons.Outlined.Bluetooth
        })
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(n.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(what, style = MaterialTheme.typography.bodySmall, color = gb.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = gb.text3)
    }
}
