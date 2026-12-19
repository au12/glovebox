package com.au12.glovebox.canary

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Where the Bluetooth link to the car's CANary device stands, for the screens. */
sealed class LinkState {
    data object Off : LinkState()
    data object Connecting : LinkState()
    data object Pairing : LinkState()
    /** Signed in: the device's pages work, and its uploads can go through the phone. */
    data class Ready(val deviceId: String, val name: String) : LinkState()
    /** The device turned the phone away; [needCode] when a pairing code would help. */
    data class Refused(val reason: String, val needCode: Boolean) : LinkState()
    data class Failed(val reason: String) : LinkState()
}

/**
 * One Bluetooth LE connection to a CANary device (au12/CANary `docs/phone-link.md`). Carries the
 * device's API (its pages in the app) and, the other way, the device's own uploads to Glovebox when
 * it has no Wi-Fi: the phone makes those requests for it, only to the Glovebox server this phone is
 * signed in to.
 *
 * Like the odometer dongle's link, it is kept light next to Android Auto: one connection, the
 * lowest-duty connection interval except while something is being moved, and only while in the car.
 */
@SuppressLint("MissingPermission")
class CanaryLink(private val context: Context, private val device: BluetoothDevice) {

    companion object {
        val SERVICE: UUID = UUID.fromString("6e1c0001-a0b2-4d4e-9c1f-ca0a1e000000")
        val RX: UUID = UUID.fromString("6e1c0002-a0b2-4d4e-9c1f-ca0a1e000000")
        val TX: UUID = UUID.fromString("6e1c0003-a0b2-4d4e-9c1f-ca0a1e000000")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val WANT_MTU = 247
    }

    private val _state = MutableStateFlow<LinkState>(LinkState.Off)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    /** When the device last sent something to Glovebox through the phone (ms), so the service can wait for it. */
    @Volatile var lastRelayAt = 0L
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val assembler = LinkCodec.Assembler()

    private var setup: CompletableDeferred<Boolean>? = null
    private var pendingWrite: CompletableDeferred<Int>? = null
    private var pendingCccd: CompletableDeferred<Int>? = null
    private var pendingPair: CompletableDeferred<LinkCodec.PairReply>? = null
    private var pendingApi: CompletableDeferred<LinkCodec.ApiReply>? = null
    private val writeLock = Mutex()
    private val apiLock = Mutex()
    private var busyUntil = 0L
    private var reader: kotlinx.coroutines.Job? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (!g.requestMtu(WANT_MTU)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (_state.value is LinkState.Ready) EventLog.log("CANary link: disconnected (status $status)")
                gone(if (_state.value is LinkState.Refused) _state.value else LinkState.Off)
                runCatching { g.close() }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
            if (g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val svc = g.getService(SERVICE)
            val r = svc?.getCharacteristic(RX)
            val t = svc?.getCharacteristic(TX)
            if (status != BluetoothGatt.GATT_SUCCESS || r == null || t == null) {
                EventLog.log("CANary link: no CANary service on ${device.address} (is its firmware 0.3.0 or later?)")
                setup?.complete(false)
                return
            }
            rx = r
            g.setCharacteristicNotification(t, true)
            scope.launch { enableNotifications(g, t) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD) pendingCccd?.complete(status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pendingWrite?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == TX) incoming.trySend(value.copyOf())
        }

        @Deprecated("Pre-API 33 path")
        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid == TX) c.value?.let { incoming.trySend(it.copyOf()) }
        }
    }

    /**
     * Turns on notifications. The device only allows it over an encrypted link, so the first time
     * Android bonds with it (a system prompt may ask to pair "CANary-xxxx") and the write is retried.
     */
    private suspend fun enableNotifications(g: BluetoothGatt, t: BluetoothGattCharacteristic) {
        val cccd = t.getDescriptor(CCCD)
        if (cccd == null) { setup?.complete(false); return }
        repeat(3) { attempt ->
            val done = CompletableDeferred<Int>()
            pendingCccd = done
            val started = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION") run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) }
            }
            val status = if (started) withTimeoutOrNull(10_000) { done.await() } ?: -1 else -1
            if (status == BluetoothGatt.GATT_SUCCESS) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
                setup?.complete(true)
                return
            }
            if (status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION || status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION || status == 137) {
                if (attempt == 0) EventLog.log("CANary link: bonding with ${device.address}")
                if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond()
                val until = System.currentTimeMillis() + 30_000
                while (device.bondState != BluetoothDevice.BOND_BONDED && System.currentTimeMillis() < until) delay(250)
            } else {
                delay(500)
            }
        }
        EventLog.log("CANary link: notifications could not be turned on")
        setup?.complete(false)
    }

    /**
     * Connects, then signs in with this phone's key, or pairs with [code] (from Glovebox, or typed
     * in) when the device doesn't know the phone yet. Returns when it is ready or has failed.
     */
    suspend fun open(code: String?): LinkState {
        close()
        _state.value = LinkState.Connecting
        val ready = CompletableDeferred<Boolean>()
        setup = ready
        assembler.reset()
        while (incoming.tryReceive().isSuccess) { /* leftovers from the last connection */ }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        if (withTimeoutOrNull(45_000) { ready.await() } != true) {
            close()
            return LinkState.Failed("CANary didn't answer over Bluetooth. Is the car's ignition on?").also { _state.value = it }
        }
        reader = scope.launch { readLoop() }
        _state.value = LinkState.Pairing
        val key = Settings.get(context).canaryKey()
        var reply = ask(LinkCodec.signIn(key))
        if (reply?.ok != true && code != null) reply = ask(LinkCodec.pairWithCode(code, key))
        // No code at all: a CANary that has never had a phone takes the first one without it, for a while after it starts.
        if (reply?.ok != true && code == null && reply != null) reply = ask(LinkCodec.pairSetup(key))
        val result = when {
            reply == null -> LinkState.Failed("CANary didn't answer the sign-in")
            reply.ok -> LinkState.Ready(reply.deviceId, reply.name)
            else -> LinkState.Refused(reply.reason.replaceFirstChar { it.uppercase() }, needCode = code == null || reply.reason.contains("code"))
        }
        if (result is LinkState.Ready) EventLog.log("CANary link: signed in to ${result.name.ifBlank { result.deviceId }}")
        else EventLog.log("CANary link: ${(result as? LinkState.Refused)?.reason ?: (result as LinkState.Failed).reason}")
        _state.value = result
        if (result !is LinkState.Ready) close(keep = result)
        return result
    }

    private suspend fun ask(payload: ByteArray): LinkCodec.PairReply? {
        val wait = CompletableDeferred<LinkCodec.PairReply>()
        pendingPair = wait
        if (!send('P', payload)) return null
        return withTimeoutOrNull(10_000) { wait.await() }
    }

    /** The device's API, as its pages use it. */
    suspend fun api(method: String, path: String, query: String?, body: String?): LinkCodec.ApiReply {
        if (_state.value !is LinkState.Ready) return LinkCodec.ApiReply(503, "application/json", "{\"ok\":false,\"error\":\"CANary isn't connected\"}".toByteArray())
        return apiLock.withLock {
            val wait = CompletableDeferred<LinkCodec.ApiReply>()
            pendingApi = wait
            busy()
            val sent = send('A', LinkCodec.apiRequest(method, path, query, body))
            val r = if (sent) withTimeoutOrNull(20_000) { wait.await() } else null
            pendingApi = null
            r ?: LinkCodec.ApiReply(504, "application/json", "{\"ok\":false,\"error\":\"CANary didn't answer in time\"}".toByteArray())
        }
    }

    private suspend fun readLoop() {
        for (piece in incoming) {
            val (kind, payload) = assembler.feed(piece) ?: continue
            when (kind) {
                'p' -> {
                    val r = LinkCodec.pairReply(payload)
                    val w = pendingPair
                    if (w != null && !w.isCompleted) w.complete(r)
                    else if (!r.ok) { // signed out underneath us (for example the device made a new code)
                        _state.value = LinkState.Refused(r.reason, needCode = true)
                        close(keep = _state.value)
                    }
                }
                'a' -> pendingApi?.complete(LinkCodec.apiReply(payload))
                'H' -> scope.launch { relay(LinkCodec.httpRequest(payload)) }
                'N' -> CriticalAlerts.post(context, String(payload, Charsets.UTF_8))
            }
        }
    }

    /**
     * Makes one of the device's uploads for it. Only to the server this phone is signed in to;
     * anything else is answered as a failure, so the device keeps the drive and tries again later.
     */
    private suspend fun relay(r: LinkCodec.HttpRequest) {
        lastRelayAt = System.currentTimeMillis()
        busy()
        val base = Settings.get(context).current.baseUrl
        val reply = if (r.method !in setOf("GET", "POST", "PUT") || !LinkCodec.sameServer(r.url, base)) {
            EventLog.log("CANary link: refused to send to ${runCatching { URL(r.url).host }.getOrDefault("?")} (not this phone's Glovebox)")
            LinkCodec.httpReply(0, 0, "", ByteArray(0))
        } else try {
            val conn = URL(r.url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = r.method
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", "CANary via the Glovebox app")
                if (r.apiKey.isNotBlank()) conn.setRequestProperty("x-api-key", r.apiKey)
                if (r.method != "GET") {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", r.contentType.ifBlank { "application/octet-stream" })
                    conn.setFixedLengthStreamingMode(r.body.size)
                    conn.outputStream.use { it.write(r.body) }
                }
                val status = conn.responseCode
                val body = (if (status >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
                LinkCodec.httpReply(status, conn.date / 1000, conn.getHeaderField("Location").orEmpty(),
                    if (body.size > LinkCodec.MAX_MESSAGE - 512) body.copyOf(LinkCodec.MAX_MESSAGE - 512) else body)
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            LinkCodec.httpReply(0, 0, "", ByteArray(0))
        }
        send('h', reply)
        lastRelayAt = System.currentTimeMillis()
    }

    /** A faster connection interval while something is moving; back to the lowest after 20 s of quiet. */
    private fun busy() {
        val g = gatt ?: return
        val now = System.currentTimeMillis()
        if (now > busyUntil) {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            scope.launch {
                while (System.currentTimeMillis() < busyUntil) delay(2_000)
                gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
            }
        }
        busyUntil = now + 20_000
    }

    private suspend fun send(kind: Char, payload: ByteArray): Boolean = writeLock.withLock {
        val g = gatt ?: return false
        val c = rx ?: return false
        for (piece in LinkCodec.pieces(kind, payload, mtu - 3)) {
            val done = CompletableDeferred<Int>()
            pendingWrite = done
            val started = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, piece, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION") run {
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    c.value = piece
                    g.writeCharacteristic(c)
                }
            }
            if (!started || withTimeoutOrNull(5_000) { done.await() } != BluetoothGatt.GATT_SUCCESS) return false
        }
        true
    }

    private fun gone(next: LinkState) {
        _state.value = next
        gatt = null
        rx = null
        setup?.complete(false)
        pendingWrite?.complete(-1)
        pendingCccd?.complete(-1)
        pendingApi?.complete(LinkCodec.ApiReply(503, "application/json", "{\"ok\":false,\"error\":\"CANary disconnected\"}".toByteArray()))
    }

    fun close(keep: LinkState = LinkState.Off) {
        val g = gatt
        reader?.cancel()
        reader = null
        gone(keep)
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    /** Closes for good (the service is stopping). */
    fun shutdown() {
        close()
        scope.cancel()
    }

    /** The pairing code Glovebox has for this phone's car, if it has one. */
    fun codeFromGarage(): String? {
        val s = Settings.get(context).current
        return Garage.get(context).current.vehicle(s.vehicleId)?.canaryDevice?.linkCode
    }
}
