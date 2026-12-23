package com.au12.glovebox.canary

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.PowerManager
import com.au12.glovebox.BuildConfig
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.DeviceTrace
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.service.CarBtState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URL

/** Where the Bluetooth link to a car's CANary stands, for the screens. */
sealed class LinkState {
    data object Off : LinkState()
    /** Looking for it, or waiting for it to come into range. */
    data object Connecting : LinkState()
    data object Pairing : LinkState()
    /** Signed in: the device's pages work and drives are on their way. [collects]: CANary 0.8, whose drives the phone collects. */
    data class Ready(val deviceId: String, val name: String, val firmware: String = "", val collects: Boolean = false) : LinkState()
    /** Another phone has CANary for this drive; this one keeps off it and asks again after [waitS] seconds. [by] is that phone's name towards CANary. */
    data class Elsewhere(val deviceId: String, val name: String, val by: String, val waitS: Int = 120) : LinkState()
    /** The device turned the phone away; [needCode] when a pairing code would help. */
    data class Refused(val reason: String, val needCode: Boolean) : LinkState()
    /** Something only the person can put right, or a try that failed: [reason] says it in plain words. */
    data class Failed(val reason: String, val stuck: Boolean = false) : LinkState()
}

/**
 * The link to one CANary device: a Bluetooth connection ([BleConnection]), the conversation on it ([LinkSession])
 * and the courier that copies its drives ([Courier]). With a CANary from before 0.8 the phone makes the device's
 * own uploads for it instead, only to the Glovebox server this phone is signed in to.
 *
 * Next to Android Auto it is kept light: the radios talk often only while a drive is being copied.
 */
@SuppressLint("MissingPermission")
class CanaryLink(private val context: Context, private val device: BluetoothDevice) {

    private val _state = MutableStateFlow<LinkState>(LinkState.Off)
    val state: StateFlow<LinkState> = _state.asStateFlow()
    private val _collecting = MutableStateFlow<Collecting?>(null)
    /** What the courier is doing; null while it isn't connected, or for a CANary from before 0.8. */
    val collecting: StateFlow<Collecting?> = _collecting.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var connection: BleConnection? = null
    @Volatile private var session: LinkSession? = null
    @Volatile private var courier: Courier? = null
    private var jobs: Job? = null
    @Volatile private var busyUntil = 0L
    private val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glovebox:canary").apply { setReferenceCounted(false) }

    /** Why the last connection ended: "asleep" when CANary said goodbye, otherwise the radio's reason in words. */
    @Volatile var ended: String = ""
        private set
    @Volatile var slept = false
        private set
    /** It said it was about to restart: a connection that ends now is no surprise. */
    @Volatile private var restarting = false
    /** Another phone took CANary over: its name, until this phone asks again. */
    @Volatile private var takenBy: String? = null
    /** When an older CANary last sent something through the phone (ms). */
    @Volatile var lastRelayAt = 0L
        private set

    /**
     * Connects and signs in with this phone's key; with [code] (from Glovebox, or typed in) when the device doesn't
     * know the phone yet. Returns when it is ready or has failed. [waitForIt]: connect whenever it comes into range.
     * [take]: "Use this phone instead", although another one has CANary.
     */
    suspend fun open(code: String?, waitForIt: Boolean, timeoutMs: Long, take: Boolean = false): LinkState {
        close()
        slept = false
        restarting = false
        takenBy = null
        ended = ""
        _state.value = LinkState.Connecting
        var talk: LinkSession? = null
        val c = BleConnection(context, device, onPiece = { talk?.feed(it) }, onGone = { status -> lost(BleConnection.words(status)) })
        connection = c
        val jobs = SupervisorJob(scope.coroutineContext[Job])
        this.jobs = jobs
        val within = CoroutineScope(jobs + Dispatchers.IO)
        val s = LinkSession(c, within, Host())
        talk = s
        session = s
        when (val o = c.open(waitForIt, timeoutMs)) {
            BleConnection.Opened.Ready -> Unit
            is BleConnection.Opened.Failed -> return end(LinkState.Failed("CANary isn't in range, or it's asleep"), BleConnection.words(o.status))
            BleConnection.Opened.NotACanary -> return end(LinkState.Failed("This CANary's firmware is too old for the phone. Update it on its own page to 0.8 or later.", stuck = true), "no phone link")
            BleConnection.Opened.PairingRefused -> return end(LinkState.Failed("Android's request to pair wasn't accepted. Try again and tap Pair when it asks.", stuck = true), "pairing turned down")
            BleConnection.Opened.PairingStuck -> return end(LinkState.Failed("This phone remembers an old pairing that CANary has forgotten. In Android's Bluetooth settings, forget ${nameOf()}, then try again.", stuck = true), "stale pairing")
        }
        _state.value = LinkState.Pairing
        val result = when (val r = s.signIn(Settings.get(context).canaryKey(), code, JSONObject().put("phone", Settings.get(context).phoneName).put("app", BuildConfig.VERSION_NAME).put("os", "android").put("courier", true), take)) {
            SignIn.NoAnswer -> LinkState.Failed("CANary didn't answer")
            is SignIn.Taken -> {
                Settings.get(context).sawCanary(device.address, r.name, r.deviceId)
                LinkState.Elsewhere(r.deviceId, r.name, r.seat.by, r.seat.waitS)
            }
            is SignIn.Refused -> LinkState.Refused(friendly(r.reason), needCode = true)
            is SignIn.Ok -> LinkState.Ready(r.deviceId, r.name, r.hello?.firmware.orEmpty(), r.hello != null)
        }
        if (result is LinkState.Elsewhere) return end(result, "another phone has CANary")
        if (result !is LinkState.Ready) return end(result, "sign-in")
        c.sendAgainWhenFull = result.collects
        EventLog.log("CANary: connected to ${result.name.ifBlank { result.deviceId }}")
        _state.value = result
        start(within, result, s)
        return result
    }

    private fun nameOf() = Settings.get(context).current.canaries.firstOrNull { it.mac == device.address }?.name ?: "CANary"

    private fun start(within: CoroutineScope, r: LinkState.Ready, s: LinkSession) {
        Settings.get(context).sawCanary(device.address, r.name, r.deviceId)
        val store = Carrier.store(context)
        store.named(r.deviceId, r.name)
        s.hello?.let { store.started(r.deviceId, it.boot, it.uptimeS) }
        within.launch { Carrier.settle(context, r.deviceId) }
        if (r.collects) {
            val c = Courier(store, s, Settings.get(context).phoneName, room = { context.filesDir.usableSpace }, arrived = {
                Carrier.arrived(context)
                if ((store.get(r.deviceId)?.vehicleId ?: 0) <= 0) within.launch { Carrier.settle(context, r.deviceId) }
            })
            courier = c
            within.launch { c.state.collect { _collecting.value = it; if (it.drive.isNotEmpty() && it.have < it.size) busy() } }
            within.launch { c.run() }
            // what Glovebox got meanwhile (from here or another way), so CANary can let go of it
            within.launch { Carrier.delivered.collect { c.poke() } }
        }
        within.launch { DeviceTrace.follow(context, s, r.collects) }
        within.launch {
            while (isActive) {
                delay(10_000)
                if (Trace.on) connection?.strength()?.let { dbm -> Trace.log("ble") { "signal=$dbm dBm in=${s.received} out=${s.sent}" } }
            }
        }
    }

    /** What the device calls "no", in words that say what to do. */
    private fun friendly(reason: String): String = when {
        reason.contains("too many wrong codes") -> "Too many wrong codes. Wait a minute, then try again"
        reason.contains("wrong pairing code") -> "That isn't CANary's code"
        reason.contains("already paired") || reason.contains("isn't paired") -> "This CANary already belongs to a phone, so it wants its code"
        reason.contains("15 minutes") -> "This CANary wants its code, or a restart"
        reason.contains("just forgotten") -> "CANary was told to forget its phones, so it wants its code"
        else -> reason.replaceFirstChar { it.uppercase() }
    }

    /** The device's API, as its pages use it. */
    suspend fun api(method: String, path: String, query: String?, body: String?): LinkCodec.ApiReply {
        val s = session
        if (s == null || _state.value !is LinkState.Ready) return LinkCodec.ApiReply(503, "application/json", "{\"ok\":false,\"error\":\"CANary isn't connected\"}".toByteArray())
        busy()
        return s.api(method, path, query, body)
    }

    fun poke() { courier?.poke() }

    private inner class Host : LinkHost {
        /**
         * Makes one of an older device's uploads for it. Only to the server this phone is signed in to; anything else
         * is answered as a failure, so the device keeps the drive. A moment without a network isn't one: it tries for
         * a while before it says so, since the device then waits for minutes.
         */
        override suspend fun relay(request: LinkCodec.HttpRequest): ByteArray = withContext(Dispatchers.IO) {
            lastRelayAt = System.currentTimeMillis()
            busy()
            val settings = Settings.get(context).current
            val path = LinkCodec.pathOn(request.url, settings.baseUrl)
            if (request.method !in setOf("GET", "POST", "PUT") || path == null) {
                EventLog.log("CANary: refused to send to ${runCatching { URL(request.url).host }.getOrDefault("?")} (not this phone's Glovebox)")
                return@withContext LinkCodec.httpReply(0, 0, "", ByteArray(0))
            }
            val client = GloveboxClient(settings.baseUrl, request.apiKey)
            var answer = client.send(request.method, path, request.contentType, request.body)
            val until = lastRelayAt + 15_000
            while (answer.status == 0 && System.currentTimeMillis() < until) {
                delay(1_500)
                answer = client.send(request.method, path, request.contentType, request.body)
            }
            lastRelayAt = System.currentTimeMillis()
            val text = answer.body.toByteArray()
            LinkCodec.httpReply(answer.status, System.currentTimeMillis() / 1000, "", if (text.size > LinkCodec.MAX_MESSAGE - 512) text.copyOf(LinkCodec.MAX_MESSAGE - 512) else text)
        }

        override fun critical(json: String) = CriticalAlerts.post(context, json)

        override fun event(event: JSONObject) {
            if (event.optString("ev") == "bye") when (event.optString("why")) {
                "restart" -> restarting = true
                "taken" -> {
                    val r = _state.value as? LinkState.Ready
                    takenBy = event.optString("by")
                    EventLog.log("CANary: ${LinkCodec.shownPhone(takenBy.orEmpty())} has it now")
                    end(LinkState.Elsewhere(r?.deviceId.orEmpty(), r?.name.orEmpty(), takenBy.orEmpty()), "another phone has CANary")
                    return
                }
                else -> slept = true
            }
            courier?.poke()
        }

        override fun signedOut(reason: String) { end(LinkState.Refused(friendly(reason), needCode = true), "signed out") }
        override fun broken(why: String) { Trace.log("link") { "starting over: $why" }; lost(why) }
    }

    /** The radios talk often while something moves, and seldom again after twenty quiet seconds. */
    private fun busy() {
        val c = connection ?: return
        val now = System.currentTimeMillis()
        // with the screen off the phone would doze between one piece and the next
        awake.acquire(30_000)
        val idle = now > busyUntil
        busyUntil = now + 20_000
        if (!idle) return
        // with the car's own Bluetooth busy (music, Android Auto) the middle pace is fast enough and leaves room for it
        c.pace(if (CarBtState.anyConnected()) BleConnection.Pace.NORMAL else BleConnection.Pace.FAST)
        scope.launch {
            while (System.currentTimeMillis() < busyUntil) delay(2_000)
            if (connection === c) c.pace(BleConnection.Pace.SLOW)
        }
    }

    private fun lost(why: String) {
        if (_state.value is LinkState.Ready) EventLog.log("CANary: ${if (slept) "asleep" else if (restarting) "it restarted" else "connection lost ($why)"}")
        end(LinkState.Off, if (slept) "asleep" else if (restarting) "CANary restarted" else why)
    }

    private fun end(next: LinkState, why: String): LinkState {
        ended = why
        val c = connection
        connection = null
        session?.close()
        session = null
        courier?.close()
        courier = null
        _collecting.value = null
        busyUntil = 0
        if (awake.isHeld) runCatching { awake.release() }
        c?.close()
        jobs?.cancel()
        jobs = null
        _state.value = next
        return next
    }

    fun close() { if (connection != null || session != null) end(LinkState.Off, "closed") }

    /** Closes for good. On purpose, so CANary is told: the next phone need not wait whether this one comes back. */
    fun shutdown() {
        val s = session?.takeIf { _state.value is LinkState.Ready }
        if (s == null) { close(); scope.cancel(); return }
        CoroutineScope(Dispatchers.IO).launch {
            withTimeoutOrNull(2_000) { s.leave() }
            close()
            scope.cancel()
        }
    }

    companion object {
        /** The pairing code Glovebox has for the CANary at this address, if any ([GarageData.codeFor]). */
        fun codeFromGarage(context: Context, mac: String): String? {
            val s = Settings.get(context).current
            val c = s.canaries.firstOrNull { it.mac == mac }
            return Garage.get(context).current.codeFor(c?.device.orEmpty(), c?.name.orEmpty(), s.vehicleId)
        }
    }
}
