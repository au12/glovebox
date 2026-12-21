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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The CANary week for one car, from the server, with the last copy kept for offline. */
@Composable
fun CanaryPanel(v: GVehicle) {
    val ctx = LocalContext.current
    val cache = File(ctx.filesDir, "canary-${v.id}.json")
    var report by remember(v.id) { mutableStateOf(runCatching { JSONObject(cache.readText()) }.getOrNull()) }
    var loading by remember(v.id) { mutableStateOf(true) }
    var offline by remember(v.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(v.id) {
        val r = withContext(Dispatchers.IO) { runCatching { GloveboxClient(Settings.get(ctx).current).canary(v.id) } }
        r.onSuccess { text -> cache.writeText(text); report = JSONObject(text); offline = null }
            .onFailure { offline = it.message }
        loading = false
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (loading && report == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (offline != null && report != null) item { Hint("Offline copy. $offline") }
        val r = report ?: run { if (!loading) item { Hint(offline ?: "No report yet. The first one appears once a drive from CANary reaches Glovebox.") }; return@LazyColumn }
        item { Headline(r) }
        val findings = r.optJSONArray("findings").objects()
        if (findings.isNotEmpty()) {
            item { GroupTitle("Needs attention") }
            findings.forEach { f -> item { FindingCard(f) } }
        }
        val codes = r.optJSONArray("codes").objects()
        if (codes.isNotEmpty()) {
            item { GroupTitle("Trouble codes") }
            codes.forEach { c -> item { CodeCard(c) } }
        }
        val device = r.optJSONObject("device")
        val service = device?.optJSONArray("service").objects()
        if (service.isNotEmpty()) {
            item { GroupTitle("Service, as the car counts it") }
            item {
                Section("Service") {
                    service.forEach { s ->
                        val km = if (s.isNull("km")) null else s.optDouble("km")
                        val days = if (s.isNull("days")) null else s.optDouble("days")
                        val words = listOfNotNull(
                            s.optString("distance").takeIf { it.isNotBlank() && km != null }?.let { if (km!! < 0) "${it.trimStart('-')} overdue" else "due in $it" },
                            days?.let { if (it < 0) "${(-it).toInt()} days overdue" else "due in ${it.toInt()} days" }).joinToString(", ")
                        StatusRow(Icons.Outlined.Build, s.optString("name"), words,
                            if ((km ?: 1.0) < 0 || (days ?: 1.0) < 0) Tone.BAD else if ((km ?: 9e9) < 1600 || (days ?: 9e9) < 30) Tone.BUSY else Tone.GOOD)
                    }
                }
            }
        }
        val tests = r.optJSONArray("selfTests").objects()
        if (tests.isNotEmpty()) {
            item { GroupTitle("The car's own tests") }
            item {
                Section("Self-tests", subtitle = "Close to a limit is often the first sign of wear") {
                    tests.sortedBy { if (!it.optBoolean("passed")) 0 else if (it.optBoolean("close")) 1 else 2 }.forEach { t ->
                        val tone = if (!t.optBoolean("passed")) Tone.BAD else if (t.optBoolean("close")) Tone.BUSY else Tone.GOOD
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(tone)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.optString("name"), style = MaterialTheme.typography.bodyMedium)
                                val u = unit(t.optString("unit"))
                                /* a limit at the end of what the result can hold ("allowed 0 to 65535") limits nothing */
                                val allowed = when (t.optString("limits", "both")) {
                                    "none" -> "no limit set"
                                    "min" -> "at least ${sig3(t.optDouble("min"))}$u"
                                    "max" -> "at most ${sig3(t.optDouble("max"))}$u"
                                    else -> "allowed ${sig3(t.optDouble("min"))} to ${sig3(t.optDouble("max"))}"
                                }
                                Hint("${sig3(t.optDouble("value"))}$u, $allowed")
                            }
                        }
                    }
                }
            }
        }
        val passed = r.optJSONArray("passed").objects()
        if (passed.isNotEmpty()) {
            item { GroupTitle("Passed") }
            item { Section(if (passed.size == 1) "1 check passed" else "${passed.size} checks passed") { passed.forEach { p -> Row { StatusDot(Tone.GOOD); Spacer(Modifier.width(10.dp)); Text(p.optString("title"), style = MaterialTheme.typography.bodyMedium) } } } }
        }
        val watched = r.optJSONArray("watched").objects()
        if (watched.isNotEmpty()) {
            item { GroupTitle("Watched") }
            item {
                Section("Followed week by week, without a verdict") {
                    watched.forEach { w ->
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(w.optString("title"), style = MaterialTheme.typography.bodyMedium)
                            Text(w.optString("sentence"), style = MaterialTheme.typography.bodySmall, color = gb.text2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Headline(r: JSONObject) {
    val worst = r.optString("worst")
    val tone = when (worst) { "critical", "warning" -> Tone.BAD; "advisory" -> Tone.BUSY; "ok" -> Tone.GOOD; else -> Tone.IDLE }
    val stats = r.optJSONObject("stats") ?: JSONObject()
    val words = when (worst) { "critical" -> "Needs attention now"; "warning" -> "Needs attention"; "advisory" -> "Worth a look"; "ok" -> "All checks passed"; else -> "Waiting for drives" }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { StatusDot(tone, 12); Spacer(Modifier.width(10.dp)); Text(words, style = MaterialTheme.typography.titleMedium) }
            Hint("Week of ${r.optString("week")} · ${stats.optInt("drives")} drives · ${stats.optString("distance")}" +
                (stats.optString("economy").takeIf { it.isNotBlank() && it != "null" }?.let { " · $it" } ?: ""))
            if (r.optBoolean("tuned")) Hint("Judged as a tuned engine.")
            r.optJSONObject("device")?.let { d -> Hint("${d.optString("name").ifBlank { "CANary" }} last checked in ${d.optString("seen").replace('T', ' ').take(16)}") }
        }
    }
}

@Composable
private fun GroupTitle(t: String) = Text(t, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun FindingCard(f: JSONObject) {
    var open by remember { mutableStateOf(false) }
    val tone = when (f.optString("severity")) { "critical", "warning" -> Tone.BAD; "advisory" -> Tone.BUSY; else -> Tone.IDLE }
    Card(Modifier.clickable { open = !open }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone, 10)
                Spacer(Modifier.width(10.dp))
                Text(f.optString("headline").ifBlank { f.optString("title") }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                f.optString("value").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
            Text(f.optString("sentence"), style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("What does this mean?", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
            if (open) {
                f.optString("detail").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Bullets("Common causes", f.optJSONArray("causes").strings())
                Bullets("What to check first", f.optJSONArray("first").strings(), numbered = true)
                f.optString("urgencyText").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun CodeCard(c: JSONObject) {
    var open by remember { mutableStateOf(false) }
    Card(Modifier.clickable { open = !open }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (c.optString("kind") == "pending") Tone.BUSY else Tone.BAD, 10)
                Spacer(Modifier.width(10.dp))
                Text(c.optString("code"), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.width(10.dp))
                Hint("${c.optString("kind")} · ${c.optString("module")}")
            }
            Text(c.optString("meaning"), style = MaterialTheme.typography.bodyMedium)
            if (open) {
                Bullets("Common causes", c.optJSONArray("causes").strings())
                Bullets("What to check first", c.optJSONArray("first").strings(), numbered = true)
                c.optJSONObject("frame")?.let { fr ->
                    Text("Conditions when it was stored", style = MaterialTheme.typography.labelLarge)
                    fr.keys().forEach { k -> Hint("${k.replace('_', ' ')}: ${sig3(fr.optDouble(k))}") }
                }
            }
        }
    }
}

@Composable
private fun Bullets(title: String, items: List<String>, numbered: Boolean = false) {
    if (items.isEmpty()) return
    Text(title, style = MaterialTheme.typography.labelLarge)
    items.forEachIndexed { i, s -> Text("${if (numbered) "${i + 1}." else "•"} $s", style = MaterialTheme.typography.bodyMedium) }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
private fun unit(u: String) = when { u.isBlank() -> ""; u == "°" -> "°"; else -> " $u" }
fun sig3(v: Double): String = if (v.isNaN()) "–" else if (kotlin.math.abs(v) >= 1000) v.toLong().toString()
    else java.math.BigDecimal(v).round(java.math.MathContext(3)).stripTrailingZeros().toPlainString()
