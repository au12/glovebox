package com.au12.glovebox.dongle

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.ble.BleSerial
import com.au12.glovebox.ble.SerialLink
import com.au12.glovebox.ble.SppSerial
import com.au12.glovebox.ble.TcpSerial
import com.au12.glovebox.canary.CanaryNative
import com.au12.glovebox.canary.DonglePipe
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.service.TripService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * "Test an OBD dongle": connects to one, whatever kind it is, lets the engine question it (canary_core/src/dongle.c)
 * and makes one file of what came out, for someone to send. Works without an account and without a car.
 */
object DongleTester {
    sealed interface State {
        data object Idle : State
        data class Running(val name: String, val percent: Int, val doing: String) : State
        data class Done(val name: String, val verdict: String, val summary: String, val file: File, val sawCar: Boolean) : State
        data class Failed(val name: String, val why: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun start(context: Context, what: Nearby, withCar: Boolean, scan: NearbyScan?) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        val network = scan?.wifiNetwork
        _state.value = State.Running(what.label, 0, "Connecting")
        job = scope.launch {
            _state.value = runCatching { run(app, what, withCar, network) }.getOrElse { State.Failed(what.label, it.message ?: it.javaClass.simpleName) }
        }
    }

    fun cancel() { job?.cancel(); _state.value = State.Idle }
    fun reset() { if (job?.isActive != true) _state.value = State.Idle }

    @SuppressLint("MissingPermission")
    private suspend fun run(context: Context, what: Nearby, withCar: Boolean, network: android.net.Network?): State {
        if (!CanaryNative.loaded) return State.Failed(what.label, "CANary's engine didn't load on this phone.")
        // One at a time: a drive's connection to the same dongle would keep this one out
        if (LiveStatus.current.serviceRunning) {
            TripService.send(context, TripService.ACTION_STOP)
            repeat(20) { if (LiveStatus.current.serviceRunning) delay(250) }
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val device: BluetoothDevice? = if (what.kind == Nearby.Kind.WIFI) null else adapter?.getRemoteDevice(what.address)
        if (what.kind == Nearby.Kind.CLASSIC && device != null && device.bondState != BluetoothDevice.BOND_BONDED) {
            _state.value = State.Running(what.label, 0, "Android asks to pair: the code is usually 1234 or 0000")
            device.createBond()
            repeat(90) { if (device.bondState != BluetoothDevice.BOND_BONDED) delay(500) }
            if (device.bondState != BluetoothDevice.BOND_BONDED) return State.Failed(what.label, "It wasn't paired. Try again and type the dongle's code, usually 1234 or 0000.")
        }
        val tried = JSONArray()
        var link: SerialLink? = null
        try {
            for (attempt in 1..8) {
                val l: SerialLink = when (what.kind) {
                    Nearby.Kind.WIFI -> TcpSerial(what.address.substringBefore(':'), what.address.substringAfter(':').toInt(), network)
                    Nearby.Kind.CLASSIC -> SppSerial(device!!)
                    else -> BleSerial(context, device!!, what.name)
                }
                link = l
                _state.value = State.Running(what.label, 0, if (attempt == 1) "Connecting" else "Trying another way in")
                if (!l.connect(autoConnect = false, timeoutMs = 20_000)) {
                    if (attempt < 2) { delay(1_500); continue }
                    return nothing(context, what, l.describe())
                }
                l.busy(true)
                val facts = l.describe().put("advertised", JSONArray(what.services)).put("maker", what.maker ?: JSONObject.NULL).put("rssi", what.rssi ?: JSONObject.NULL).put("tried", JSONArray(tried.toString()))
                val report = question(l, facts, what.label, withCar) ?: return State.Failed(what.label, "The test was stopped.")
                val o = JSONObject(report)
                if (o.optString("verdict") == "no_answer" && l.wrongChannel()) { // it may answer on other characteristics
                    tried.put(facts.opt("used"))
                    l.close()
                    delay(1_000)
                    continue
                }
                val file = write(context, what, report)
                Trace.log("dongle") { "tested ${what.label}: ${o.optString("verdict")}" }
                return State.Done(what.label, o.optString("verdict"), o.optString("summary"), file, !o.isNull("car"))
            }
            return State.Failed(what.label, "It connects but nothing in it answers.")
        } finally {
            link?.close()
        }
    }

    /** What there is to say about one that can't be talked to: how it presents itself is what's needed to find out how. */
    private fun nothing(context: Context, what: Nearby, seen: JSONObject): State {
        val empty = (seen.optJSONArray("services")?.length() ?: 0) == 0
        val summary = if (empty) "The phone couldn't connect to it. Is it lit, and not connected to another app or phone?"
            else "The phone connects to it, but found nothing in it that this app knows how to talk through. The file says what it has."
        val o = JSONObject().put("format", "canary-dongle").put("version", 1).put("summary", summary).put("verdict", if (empty) "no_connection" else "no_channel")
            .put("app", me()).put("connection", seen.put("advertised", JSONArray(what.services)).put("maker", what.maker ?: JSONObject.NULL).put("rssi", what.rssi ?: JSONObject.NULL))
            .put("dongle", JSONObject.NULL).put("car", JSONObject.NULL).put("limits", JSONArray()).put("talk", JSONArray())
        Trace.log("dongle") { "tested ${what.label}: ${o.optString("verdict")}" }
        return State.Done(what.label, o.optString("verdict"), summary, write(context, what, o.toString()), true)
    }

    private fun me() = "Glovebox ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"

    private suspend fun question(link: SerialLink, facts: JSONObject, name: String, withCar: Boolean): String? {
        val pipe = DonglePipe().also { it.link = link }
        val t = CanaryNative.testNew(pipe, facts.toString(), me(), withCar)
        if (t == 0L) return null
        try {
            while (coroutineContext.isActive && CanaryNative.testStep(t)) {
                val (pc, doing) = String(CanaryNative.testStatus(t), Charsets.UTF_8).split('\n', limit = 2)
                _state.value = State.Running(name, pc.toInt(), doing)
            }
            if (!coroutineContext.isActive) return null
            return String(CanaryNative.testReport(t), Charsets.UTF_8)
        } finally {
            CanaryNative.testFree(t)
        }
    }

    // ───────── the file ─────────

    private fun write(context: Context, what: Nearby, report: String): File {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        dir.listFiles { f -> f.name.startsWith("glovebox-dongle-") }?.forEach { it.delete() }
        val slug = what.name.ifBlank { what.label }.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifBlank { "unnamed" }
        return File(dir, "glovebox-dongle-$slug-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())}.json").apply { writeText(report) }
    }

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = android.content.ClipData.newRawUri(file.name, uri) }, "Send the dongle report")
    }

    fun save(context: Context, file: File): Boolean = runCatching {
        val r = context.contentResolver
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }) ?: return false
        r.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        true
    }.getOrDefault(false)

    /** A new issue at CANary with the title filled in; the file is attached there by hand. */
    fun issueIntent(name: String): Intent = Intent(Intent.ACTION_VIEW,
        ("https://github.com/au12/CANary/issues/new?template=dongle.yml&title=" + android.net.Uri.encode("Dongle: $name")).toUri())
}
