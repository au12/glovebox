package com.au12.glovebox.ui

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.GNewCar
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.Vin
import com.au12.glovebox.data.bool
import com.au12.glovebox.data.int
import com.au12.glovebox.data.intOrNull
import com.au12.glovebox.data.obj
import com.au12.glovebox.data.str
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

/** Asks the server for something and syncs, so the garage shows what came of it. Null when it worked, else why not. */
private suspend fun ask(ctx: Context, what: (GloveboxClient) -> Unit): String? = withContext(Dispatchers.IO) {
    val client = GloveboxClient(Settings.get(ctx).current)
    runCatching { what(client) }.fold({
        // at once, not when the scheduler gets to it: the next screen shows the car
        runCatching { client.sync(null)?.let { Garage.get(ctx).store(it) } }.onFailure { SyncWorker.now(ctx) }
        null
    }, { (it as? GloveboxClient.HttpError)?.message ?: "The server couldn't be reached. Try again when you're online." })
}

/** A car CANary is in that isn't in the garage yet: add it, say which one it is, or that it isn't yours. As on the web. */
@Composable
fun NewCarCard(car: GNewCar, data: GarageData, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var refusing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val editable = data.vehicles.filter { it.canEdit }
    val near = editable.firstOrNull { it.id == car.nearId }
    fun act(what: (GloveboxClient) -> Unit) { scope.launch { busy = true; problem = ask(ctx, what); busy = false } }

    GbCard(Modifier.fillMaxWidth(), color = gb.blueSoft) {
        Column(Modifier.padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.DirectionsCar, size = 40.dp)
                Spacer(Modifier.width(14.dp))
                Text("CANary is in a car that isn't in your garage", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            Text(car.title, style = MaterialTheme.typography.headlineSmall)
            if (car.details.isNotBlank()) Text(car.details, style = MaterialTheme.typography.bodySmall, color = gb.text2)
            if (car.vin.isNotEmpty()) Text(car.vin, style = TextStyle(fontFamily = BarlowDisplay, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, letterSpacing = 0.08.em), color = gb.text)
            Text(when {
                near != null -> "Its VIN is nearly that of your ${near.name}, so it is probably that one, mistyped."
                car.drives == 1 -> "1 drive is kept for it."
                car.drives > 0 -> "${car.drives} drives are kept for it."
                else -> "Its drives are kept until you say what it is."
            }, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.redText) }
            if (refusing) {
                Text(if (car.drives > 0) "Its drives are deleted, and nothing more is kept while CANary is in this car." else "Nothing is kept while CANary is in this car.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { act { it.dismissCar(car.id) } }, enabled = !busy, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.buttonColors(containerColor = gb.red, contentColor = Color.White)) { Text("Not my car", style = MaterialTheme.typography.labelLarge) }
                    QuietButton("Keep it", Modifier.weight(1f), enabled = !busy) { refusing = false }
                }
            } else {
                if (near != null) InkButton("Yes, correct the VIN", Modifier.fillMaxWidth(), icon = Icons.Outlined.Check, busy = busy) { act { it.claimCar(car.id, near.id) } }
                if (near == null) InkButton("Add it to the garage", Modifier.fillMaxWidth(), icon = Icons.Outlined.Add, enabled = !busy, onClick = onAdd)
                else QuietButton("No, add it", Modifier.fillMaxWidth(), icon = Icons.Outlined.Add, enabled = !busy, onClick = onAdd)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (editable.any { it.id != car.nearId }) QuietButton("It's one of mine", Modifier.weight(1f), enabled = !busy) { picking = true }
                    TextButton(onClick = { refusing = true }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Not my car", style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
    if (picking) PickCar("Which one is it?", "Its drives join that car, which gets the VIN.",
        editable.filter { it.id != car.nearId }.sortedWith(compareBy({ it.vin.isNotEmpty() }, { if (car.year > 0 && it.year > 0) kotlin.math.abs(it.year - car.year) else 99 })),
        onDismiss = { picking = false }) { v -> picking = false; act { it.claimCar(car.id, v.id) } }
}

/** A short list of cars to choose from. */
@Composable
fun PickCar(title: String, text: String, cars: List<GVehicle>, onDismiss: () -> Unit, onPick: (GVehicle) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = gb.text2)
            cars.forEach { v ->
                Row(Modifier.fillMaxWidth().clickable { onPick(v) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.DirectionsCar, null, tint = gb.text2)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(v.name, style = MaterialTheme.typography.bodyLarge)
                        if (v.plateText.isNotBlank()) Text(v.plateText, style = MaterialTheme.typography.bodySmall, color = gb.text2)
                    }
                }
            }
            if (cars.isEmpty()) Text("No cars on this phone yet. Sync first.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
        }
    },
    confirmButton = {},
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

/**
 * Adding a car. Its VIN, typed or scanned, fills in the year, the make and the model; what someone typed themselves
 * stays. [newCar]: one CANary found, whose drives join it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddCarScreen(newCar: Int, nav: Navigator) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val found = remember(newCar) { data.newCars.firstOrNull { it.id == newCar } }
    var vin by rememberSaveable { mutableStateOf(found?.vin.orEmpty()) }
    var year by rememberSaveable { mutableStateOf(found?.year?.takeIf { it > 0 }?.toString().orEmpty()) }
    var make by rememberSaveable { mutableStateOf(found?.make.orEmpty()) }
    var model by rememberSaveable { mutableStateOf(found?.model.orEmpty()) }
    var plate by rememberSaveable { mutableStateOf("") }
    var fuel by rememberSaveable { mutableStateOf(found?.fuelType?.ifBlank { null } ?: "Gasoline") }
    // which fields the VIN filled in, so that another VIN may change them again
    var filled by rememberSaveable { mutableStateOf(if (found != null) "year make model fuel" else "fuel") }
    var good by rememberSaveable { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<Vin.Said?>(null) }
    var busy by remember { mutableStateOf(false) }
    var tried by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun mine(field: String) { filled = filled.replace(field, "") }

    LaunchedEffect(vin) {
        good = null
        // the car said this one itself: whatever its check digit is, it's right
        said = if (vin == found?.vin) null else Vin.whileTyping(vin)
        if (!Vin.isFull(vin)) return@LaunchedEffect
        delay(300)
        val d = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).vin(vin) }.getOrNull() } ?: return@LaunchedEffect
        if (d.has("vehicle") && !d.isNull("vehicle")) { said = Vin.Said("${d.obj("vehicle").str("name")} is in Glovebox with this VIN already.", true); return@LaunchedEffect }
        d.intOrNull("year")?.let { if (year.isBlank() || "year" in filled) { year = it.toString(); if ("year" !in filled) filled += " year" } }
        d.str("make").ifBlank { null }?.let { if (make.isBlank() || "make" in filled) { make = it; if ("make" !in filled) filled += " make" } }
        d.str("model").ifBlank { null }?.let { if (model.isBlank() || "model" in filled) { model = it; if ("model" !in filled) filled += " model" } }
        d.str("fuelType").ifBlank { null }?.let { if ("fuel" in filled) fuel = it }
        if (said == null) good = listOf(d.intOrNull("year")?.toString().orEmpty(), d.str("make"), d.str("model")).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
            ?.let { it + d.str("details").let { more -> if (more.isBlank()) "" else ": $more" } }
    }

    val yearOk = year.toIntOrNull()?.let { it in 1900..LocalDate.now().year + 2 } == true
    val valid = yearOk && make.isNotBlank() && model.isNotBlank() && (plate.isNotBlank() || vin.length >= 5 || found != null) && Vin.whileTyping(vin)?.text?.startsWith("A VIN has no") != true
    fun save() {
        tried = true
        if (!valid || busy) return
        scope.launch {
            busy = true
            var id = 0
            val body = JSONObject().put("year", year.toInt()).put("make", make.trim()).put("model", model.trim()).put("vin", vin).put("licensePlate", plate.trim()).put("fuelType", fuel)
            if (found != null) body.put("newCar", found.id)
            problem = ask(ctx) { id = it.addVehicle(body).int("id") }
            busy = false
            if (problem == null) if (id > 0 && Garage.get(ctx).current.vehicle(id) != null) nav.replace(Screen.Vehicle(id)) else nav.pop()
        }
    }

    Column(Modifier.fillMaxSize()) {
        GbTopBar("Add a car", if (found != null) "Found by CANary" else null, onBack = { nav.pop() }) {
            TextButton(onClick = ::save, enabled = !busy) { Text(if (busy) "Adding…" else "Add", style = MaterialTheme.typography.labelLarge) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp, 4.dp, 16.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            problem?.let { Notice(it, icon = Icons.Outlined.ErrorOutline, tone = DueStatus.OVERDUE) }
            if (found != null && found.drives > 0) Notice("Its ${if (found.drives == 1) "drive joins" else "${found.drives} drives join"} it as soon as it's added.", icon = Icons.Outlined.MonitorHeart, tone = DueStatus.INFO)
            VinField(vin, { vin = it }, said = said, good = good)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4); mine("year") }, label = { Text("Year") }, singleLine = true, isError = tried && !yearOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                OutlinedTextField(make, { make = it.take(80); mine("make") }, label = { Text("Make") }, singleLine = true, isError = tried && make.isBlank(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words), modifier = Modifier.weight(1.8f))
            }
            OutlinedTextField(model, { model = it.take(120); mine("model") }, label = { Text("Model") }, singleLine = true, isError = tried && model.isBlank(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(plate, { plate = it.take(20) }, label = { Text(if (vin.isBlank() && found == null) "License plate" else "License plate (optional)") }, singleLine = true,
                isError = tried && plate.isBlank() && vin.isBlank() && found == null, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.fillMaxWidth())
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Fuel", style = MaterialTheme.typography.labelLarge, color = gb.text2)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("Gasoline", "Diesel", "Electric").forEachIndexed { i, o ->
                        SegmentedButton(fuel == o, { fuel = o; mine("fuel") }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(o, maxLines = 1) }
                    }
                }
            }
            InkButton("Add to the garage", Modifier.fillMaxWidth(), Icons.Outlined.Check, busy = busy, onClick = ::save)
            if (tried && !valid) Text("A car needs a year, a make, a model, and a license plate or VIN.", color = gb.redText, style = MaterialTheme.typography.bodySmall)
            Hint("A photo, tags and the rest are on its full page.")
        }
    }
}

/** For a car whose CANary this phone isn't connected to yet: one tap, and it collects the drives when it is along. */
@Composable
fun ConnectCard(v: GVehicle, onConnect: () -> Unit) = GbCard(Modifier.fillMaxWidth(), color = gb.blueSoft) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.MonitorHeart, null, tint = gb.blueText)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Connect to the ${v.title}", style = MaterialTheme.typography.titleSmall)
            Text("It has a CANary. Connect this phone once, in that car, and it brings its drives to Glovebox whenever it's along.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
        }
        TextButton(onClick = onConnect) { Text("Connect") }
    }
}

/** Another phone has CANary for this drive. Nothing is wrong; but its owner may want it on this one. */
@Composable
fun ElsewhereCard(who: String, onTake: () -> Unit) = GbCard(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(Icons.Outlined.MonitorHeart, size = 40.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("$who has CANary for this drive", style = MaterialTheme.typography.titleMedium)
                Text("It talks to one phone at a time. That one collects the drives; this phone steps in when it has been gone for a minute.", style = MaterialTheme.typography.bodySmall, color = gb.text2)
            }
        }
        QuietButton("Use this phone instead", Modifier.fillMaxWidth(), onClick = onTake)
    }
}
