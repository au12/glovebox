package com.au12.glovebox.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.Vin
import com.au12.glovebox.sync.SyncWorker
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sticker's own colours: paper and ink in either theme, so its barcode always scans. */
private val Paper = Color(0xFFF7F7F4)
private val PaperEdge = Color(0xFFB9BAB4)
private val Print = Color(0xFF1B1C1E)
private val PrintSoft = Color(0xFF55585C)
private val PrintGreen = Color(0xFF157A49)

/** "View VIN" under a car's name, which opens the label from the car's door frame; "Add the VIN" when there is none yet. */
@Composable
fun VinSection(v: GVehicle, canEdit: Boolean) {
    var open by rememberSaveable(v.id) { mutableStateOf(false) }
    var editing by rememberSaveable(v.id) { mutableStateOf(false) }
    if (v.vin.isEmpty() && !canEdit) return
    Column {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { if (v.vin.isEmpty()) editing = true else open = !open }.padding(top = 8.dp, bottom = 8.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarsGlyph(gb.text2)
            Spacer(Modifier.width(8.dp))
            Text(if (v.vin.isEmpty()) "Add the VIN" else if (open) "Hide VIN" else "View VIN", style = MaterialTheme.typography.labelLarge, color = gb.text2)
        }
        AnimatedVisibility(open && v.vin.isNotEmpty(), enter = expandVertically(tween(220)) + fadeIn(tween(180)), exit = shrinkVertically(tween(200)) + fadeOut(tween(120))) {
            Column(Modifier.padding(top = 2.dp, bottom = 6.dp)) {
                VinLabel(v.name, v.vin)
                if (canEdit) Text("Correct it", style = MaterialTheme.typography.bodySmall, color = gb.text2,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { editing = true }.padding(horizontal = 4.dp, vertical = 6.dp))
            }
        }
    }
    if (editing) VinDialog(v) { saved -> editing = false; if (saved) open = true }
}

/** A few bars, as the web's icon has them. */
@Composable
fun BarsGlyph(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(18.dp)) {
    val u = size.width / 16f
    for ((x, w) in listOf(1f to 1f, 3f to 1f, 5f to 1f, 7f to 2f, 10f to 1f, 12f to 1f, 14f to 1f)) drawRect(color, Offset(x * u, 3 * u), Size(w * u, 10 * u))
}

/** The label: the car, a Code 39 barcode a scanner reads, and the VIN to select or copy. */
@Composable
fun VinLabel(car: String, vin: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var copied by remember(vin) { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) { delay(1_800); copied = false }
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.fillMaxWidth().background(Paper, shape).border(1.5.dp, PaperEdge, shape).padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(car, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = Print, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (copied) "Copied" else "VIN", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = if (copied) PrintGreen else Print)
        }
        Spacer(Modifier.height(8.dp))
        val elements = remember(vin) { Vin.elements(vin) }
        Canvas(Modifier.fillMaxWidth().height(46.dp).semantics { contentDescription = "Barcode of the VIN" }) {
            val (narrow, wide) = Vin.widths(elements, size.width.toInt())
            var x = ((size.width.toInt() - elements.sumOf { if (it) wide else narrow }) / 2).coerceAtLeast(0)
            elements.forEachIndexed { i, w ->
                val n = if (w) wide else narrow
                if (i % 2 == 0) drawRect(Print, Offset(x.toFloat(), 0f), Size(n.toFloat(), size.height))
                x += n
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            SelectionContainer(Modifier.weight(1f, fill = false)) {
                Text(vin, style = TextStyle(fontFamily = BarlowDisplay, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, letterSpacing = 0.1.em), color = Print, maxLines = 1)
            }
            Spacer(Modifier.width(2.dp))
            IconButton(onClick = {
                ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("VIN", vin))
                copied = true
            }, modifier = Modifier.size(40.dp)) {
                Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, "Copy the VIN", tint = if (copied) PrintGreen else PrintSoft, modifier = Modifier.size(19.dp))
            }
        }
    }
}

/** Reads a VIN with the camera: the barcode on the sticker in the driver's door frame, or the one on the papers. */
@Composable
fun rememberVinScanner(onVin: (String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ScanContract()) { r ->
        r.contents?.let { text -> Vin.scanned(text)?.let(onVin) ?: Toast.makeText(ctx, "There's no VIN in that code. The sticker may have a second one.", Toast.LENGTH_LONG).show() }
    }
    return remember(launcher) {
        {
            launcher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.CODE_39, ScanOptions.CODE_128, ScanOptions.DATA_MATRIX, ScanOptions.QR_CODE)
                .setPrompt("The barcode on the sticker in the driver's door frame").setBeepEnabled(false).setOrientationLocked(false))
        }
    }
}

/** The VIN as it is typed: capitals, a camera button, and a word when something can't be right. */
@Composable
fun VinField(vin: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, said: Vin.Said? = Vin.whileTyping(vin), good: String? = null, enabled: Boolean = true) {
    val scan = rememberVinScanner(onChange)
    OutlinedTextField(
        vin, { onChange(Vin.clean(it).take(20)) }, label = { Text("VIN") }, singleLine = true, enabled = enabled, isError = said?.warn == true,
        supportingText = { Text(good ?: said?.text ?: "On the driver's door frame, behind the windshield or on the insurance card", color = if (good != null) gb.greenText else if (said?.warn == true) gb.orangeText else gb.text2) },
        trailingIcon = { IconButton(onClick = scan, enabled = enabled) { Icon(Icons.Outlined.PhotoCamera, "Scan it with the camera") } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun VinDialog(v: GVehicle, onDone: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var vin by rememberSaveable { mutableStateOf(v.vin) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(false) },
        title = { Text(if (v.vin.isEmpty()) "Add the VIN" else "Correct the VIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Of the ${v.name}. CANary finds its car by it.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                VinField(vin, { vin = it; problem = null })
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.redText) }
            }
        },
        confirmButton = {
            // a car from before 1981 has a shorter one, and an odd one may still be right: only what can't be a VIN is held back
            TextButton(enabled = !busy && vin != v.vin && (vin.isEmpty() || vin.length in 5..17 && Vin.whileTyping(vin)?.text?.startsWith("A VIN has no") != true), onClick = {
                scope.launch {
                    busy = true
                    val r = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).setVin(v.id, vin) } }
                    busy = false
                    r.onSuccess { Garage.get(ctx).setVin(v.id, vin); SyncWorker.now(ctx); onDone(vin.isNotEmpty()) }
                        .onFailure { problem = (it as? GloveboxClient.HttpError)?.message ?: "The server couldn't be reached. Try again when you're online." }
                }
            }) { Text(if (busy) "Saving…" else "Save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { onDone(false) }) { Text("Cancel") } },
    )
}
