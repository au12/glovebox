package com.au12.glovebox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Check
import com.au12.glovebox.canary.Checkup
import com.au12.glovebox.canary.Facts
import com.au12.glovebox.canary.Fix
import com.au12.glovebox.canary.Verdict
import com.au12.glovebox.data.DueStatus
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.DebugMode
import com.au12.glovebox.debug.DebugReport
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.service.CanaryLinkService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Help and support: check every step, send a report, and debug mode for when a report has to say more. */
@Composable
fun HelpPage(onTest: () -> Unit, onCheck: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val data by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val now = rememberNow()
    val on = s.debugUntil * 1000 > now
    var said by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var recorded by remember { mutableStateOf(0L) }
    LaunchedEffect(on) { while (true) { recorded = Trace.bytes(); delay(3_000) } }

    Hint("Something doesn't work? Check every step first: it says what's in the way and has a button to put it right. A report is for when that isn't enough.")
    SettingsGroup(null) {
        NavRow(Icons.Outlined.TaskAlt, "Check everything", "The phone, the car's device, the server", onClick = onCheck)
        RowLine()
        NavRow(Icons.Outlined.Summarize, "Send a report", "One file with what's needed to find out why") { report = true }
        RowLine()
        NavRow(Icons.Outlined.Science, "Test an OBD dongle", "See what it can do, and send it in", onClick = onTest)
    }

    SettingsGroup("Debug mode") {
        SwitchSettingRow(Icons.Outlined.BugReport, "Debug mode",
            if (on) "On until ${SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(s.debugUntil * 1000))}" else "Off. Records everything in detail, for finding a problem", on) { v ->
            said = null
            DebugMode.set(ctx, v) { said = it }
        }
        if (on) {
            RowLine()
            NavRow(Icons.Outlined.Flag, "Mark this moment", "Tap it the moment something goes wrong") { marking = true }
        }
        if (recorded > 0) {
            RowLine()
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recorded so far: ${size(recorded)}", style = MaterialTheme.typography.bodyMedium, color = gb.text2, modifier = Modifier.weight(1f))
                TextButton(onClick = { Trace.clear(); recorded = 0 }) { Text("Delete") }
            }
        }
    }
    said?.let { Notice(it, tone = DueStatus.INFO) }
    Hint("Switch it on, let it go wrong again, then send a report. It covers this phone, the CANary it's connected to and, if you're an admin, the server. It switches itself off after a week. " +
        "Passwords, keys, addresses, Wi-Fi names and the end of the VIN are never recorded.")

    SettingsGroup("About") {
        InfoRow("This app", BuildConfig.VERSION_NAME)
        RowLine()
        InfoRow("The server", data.serverVersion.ifBlank { "unknown" })
        RowLine()
        NavRow(Icons.Outlined.Share, "Report a problem on GitHub", "github.com/au12/glovebox") {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/au12/glovebox/issues".toUri()))
        }
    }

    if (report) ReportDialog { report = false }
    if (marking) {
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { marking = false },
            title = { Text("Mark this moment") },
            text = { OutlinedTextField(note, { note = it.take(60) }, label = { Text("What just happened? (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { DebugMode.mark(note); marking = false; Toast.makeText(ctx, "Marked", Toast.LENGTH_SHORT).show() }) { Text("Mark") } },
            dismissButton = { TextButton(onClick = { marking = false }) { Text("Cancel") } },
        )
    }
}

private fun size(b: Long) = if (b < 1024 * 1024) "${(b + 1023) / 1024} KB" else "%.1f MB".format(b / 1048576.0)

/** Makes the report and offers the ways to send it. */
@Composable
private fun ReportDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val s by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var doing by remember { mutableStateOf<String?>("Starting") }
    var file by remember { mutableStateOf<File?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { DebugReport.make(ctx) { doing = it } }.onSuccess { file = it }.onFailure { said = "The report couldn't be made: ${it.message ?: it.javaClass.simpleName}" }
        doing = null
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (file == null) "Making the report" else "The report is ready") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val f = file
                if (doing != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("$doing…", style = MaterialTheme.typography.bodyMedium)
                }
                if (f != null) {
                    Text("${f.name}, ${size(f.length())}. It leaves out passwords, keys, addresses and the end of the VIN.", style = MaterialTheme.typography.bodyMedium, color = gb.text2)
                    InkButton("Share it", Modifier.fillMaxWidth(), icon = Icons.Outlined.Share) { ctx.startActivity(DebugReport.shareIntent(ctx, f)) }
                    if (s.signedIn) QuietButton("To my Glovebox", Modifier.fillMaxWidth(), icon = Icons.Outlined.CloudUpload, busy = sending) {
                        scope.launch { sending = true; said = DebugReport.toServer(ctx, f) ?: "It's on your Glovebox: on the web, Admin › Help and diagnostics."; sending = false }
                    }
                    QuietButton("Save to Downloads", Modifier.fillMaxWidth(), icon = Icons.Outlined.Download) {
                        said = if (DebugReport.save(ctx, f)) "Saved to Downloads." else "The phone wouldn't save it."
                    }
                    QuietButton("Copy the summary", Modifier.fillMaxWidth(), icon = Icons.Outlined.ContentCopy) { scope.launch { copy(ctx, DebugReport.summaryText(ctx)); said = "Copied. Paste it into a message." } }
                }
                said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = gb.text2) }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
    )
}

private fun copy(ctx: Context, text: String) = ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Glovebox report", text))

/** Every step of a drive's way, with what's in the way and a button for it. */
@Composable
fun CheckPage(activity: MainActivity?, onPair: () -> Unit, onOpenCanary: () -> Unit, onAccount: () -> Unit, onChooseCar: () -> Unit, onAddCar: () -> Unit) {
    val ctx = LocalContext.current
    val facts = rememberFacts()
    LaunchedEffect(Unit) { Carrier.retry(ctx); CanaryLinkService.poke() }
    CheckBody(facts, rememberFixer(activity, onPair, onOpenCanary, onAccount, onChooseCar, onAddCar)) {
        Carrier.retry(ctx)
        CanaryLinkService.poke()
        CanaryPairing.retry(ctx, null)
    }
}

@Composable
fun CheckBody(facts: Facts, onFix: (Fix) -> Unit, onAgain: () -> Unit) {
    val checks = Checkup.run(facts)
    val problem = Checkup.problem(facts)
    Notice(when {
        problem != null -> "${problem.title}: ${problem.text.replaceFirstChar { it.lowercase() }}".replace(": cANary", ": CANary").replace(": glovebox", ": Glovebox").replace(": android", ": Android")
        else -> Checkup.allWell(facts)
    }, tone = if (problem == null) DueStatus.OK else if (problem.verdict == Verdict.BAD) DueStatus.URGENT else DueStatus.SOON)
    SettingsGroup(null) {
        checks.forEachIndexed { i, c ->
            if (i > 0) RowLine()
            CheckRow(c, onFix)
        }
    }
    QuietButton("Check again", Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh, onClick = onAgain)
}

@Composable
private fun CheckRow(c: Check, onFix: (Fix) -> Unit) {
    val fix = if (c.verdict != Verdict.GOOD) fixLabel(c.fix) else null
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = if (fix != null) 2.dp else 12.dp), verticalAlignment = Alignment.Top) {
        StatusDot(when (c.verdict) { Verdict.GOOD -> Tone.GOOD; Verdict.BAD -> Tone.BAD; Verdict.UNKNOWN -> Tone.IDLE; else -> Tone.BUSY }, 10, Modifier.padding(top = 5.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(c.title, style = MaterialTheme.typography.bodyLarge)
            Text(c.text, style = MaterialTheme.typography.bodySmall, color = gb.text2)
            if (fix != null) Text(fix, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable { onFix(c.fix) }.padding(top = 14.dp, bottom = 14.dp, end = 24.dp))
        }
    }
}
