package com.au12.glovebox.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.Settings
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Date

enum class AddKind(val title: String) { FUEL("Add fuel"), ODOMETER("Add odometer reading"), SERVICE("Add service") }

/** A few fields, Save. Offline, it is kept on the phone and sent at the next sync. */
@Composable
fun QuickAddDialog(v: GVehicle, kind: AddKind, fillUp: com.au12.glovebox.data.GFillUp? = null, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var odometer by remember { mutableStateOf(fillUp?.odometer?.toString() ?: if (v.odometer > 0) v.odometer.toString() else "") }
    var fuel by remember { mutableStateOf("") }
    var cost by remember { mutableStateOf("") }
    var full by remember { mutableStateOf(true) }
    var description by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf(if (fillUp != null) "Fill-up noticed by CANary (${fillUp.from} % to ${fillUp.to} %)" else "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun d(s: String) = s.replace(',', '.').toDoubleOrNull()
    val odo = odometer.filter { it.isDigit() }.toLongOrNull()
    val valid = odo != null && when (kind) {
        AddKind.FUEL -> (d(fuel) ?: 0.0) > 0
        AddKind.SERVICE -> description.isNotBlank()
        AddKind.ODOMETER -> true
    }
    val warnLower = odo != null && v.odometer > 0 && odo < v.odometer

    fun save() {
        busy = true
        error = null
        val fields = JSONObject().put("date", fillUp?.date?.takeIf { it.length == 10 } ?: GloveboxClient.day(Date())).put("odometer", odo).put("notes", notes)
        val k = when (kind) {
            AddKind.FUEL -> { fields.put("fuel", d(fuel)).put("cost", d(cost) ?: 0.0).put("full", full); "fuel" }
            AddKind.SERVICE -> { fields.put("description", description.trim()).put("cost", d(cost) ?: 0.0); "service" }
            AddKind.ODOMETER -> { fields.put("tags", "app"); "odometer" }
        }
        val item = Outbox.Item(0, k, v.id, fields, null)
        scope.launch {
            val sent = withContext(Dispatchers.IO) {
                runCatching { Outbox.send(GloveboxClient(Settings.get(ctx).current), item) }
            }
            busy = false
            val e = sent.exceptionOrNull()
            when {
                e == null -> { SyncWorker.now(ctx); Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show(); onDone() }
                e is GloveboxClient.HttpError && e.code in 400..499 && e.code != 401 && e.code != 403 -> error = e.message
                else -> {
                    Outbox.get(ctx).add(k, v.id, fields)
                    SyncWorker.now(ctx)
                    Toast.makeText(ctx, "Saved on the phone. It goes to the server when you're back online.", Toast.LENGTH_LONG).show()
                    onDone()
                }
            }
        }
    }

    val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(kind.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint(if (fillUp != null) "${v.name}, filled up on ${fillUp.date}" else v.name)
                if (kind == AddKind.SERVICE) {
                    OutlinedTextField(description, { description = it }, label = { Text("What was done") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(odometer, { odometer = it }, label = { Text("Odometer (${unitWord(v)})") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    supportingText = if (warnLower) ({ Text("Lower than the last reading, ${v.odometer}") }) else null)
                if (kind == AddKind.FUEL) {
                    OutlinedTextField(fuel, { fuel = it }, label = { Text("Fuel added") }, singleLine = true, keyboardOptions = num, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(full, { full = it })
                        Text("Filled to full")
                    }
                }
                if (kind != AddKind.ODOMETER) {
                    OutlinedTextField(cost, { cost = it }, label = { Text("Cost") }, singleLine = true, keyboardOptions = num, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
                if (error != null) Text(error!!, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { save() }, enabled = valid && !busy) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDone, enabled = !busy) { Text("Cancel") } },
    )
}
