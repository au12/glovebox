package com.au12.glovebox.canary

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.companion.CompanionDeviceManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.Keep
import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * One Bluetooth LE connection to a CANary: finds it, pairs with it the first time, turns its notifications on and
 * moves the link's pieces. What the pieces say is [LinkSession]'s business.
 *
 * Android allows one operation on a connection at a time and has a habit of failing without saying so, so every
 * step here waits for its answer, has a limit, and ends in a plain result rather than a hang.
 */
@SuppressLint("MissingPermission")
class BleConnection(
    private val context: Context,
    private val device: BluetoothDevice,
    private val onPiece: (ByteArray) -> Unit,
    /** The connection ended, with the radio's reason. Once, and only after it was open. */
    private val onGone: (Int) -> Unit,
) : LinkPipe {

    companion object {
        val SERVICE: UUID = UUID.fromString("6e1c0001-a0b2-4d4e-9c1f-ca0a1e000000")
        val RX: UUID = UUID.fromString("6e1c0002-a0b2-4d4e-9c1f-ca0a1e000000")
        val TX: UUID = UUID.fromString("6e1c0003-a0b2-4d4e-9c1f-ca0a1e000000")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val WANT_MTU = 247
        private const val TIMED_OUT = -2
        private const val GONE = -1
        /** All of Android's answers come on one thread, in order. */
        private val radio: Handler by lazy { Handler(HandlerThread("canary-ble").apply { start() }.looper) }

        /** What a status or a reason for a lost connection means, for the record and the screens. */
        fun words(status: Int): String = when (status) {
            0 -> "ended"
            5, 6, 15, 137, 0x3D -> "the pairing between the phone and CANary no longer matches"
            8 -> "out of range, or CANary lost power"
            19 -> "CANary hung up"
            21 -> "CANary switched off: asleep, or restarting"
            22 -> "the phone hung up"
            34 -> "CANary stopped answering the radio"
            62, 133, 147 -> "CANary isn't in range"
            257 -> "Android's Bluetooth is stuck"
            TIMED_OUT -> "no answer in time"
            else -> "reason $status"
        }

        private fun notPaired(status: Int) = status == 5 || status == 15 || status == 137
    }

    sealed interface Opened {
        data object Ready : Opened
        /** It wasn't there, or the connection failed on the way: worth another try. */
        data class Failed(val status: Int, val step: String) : Opened
        /** Connected, but it isn't a CANary with a phone link (firmware before 0.3). */
        data object NotACanary : Opened
        /** The person turned Android's request down, or it wasn't answered. */
        data object PairingRefused : Opened
        /** The phone holds a pairing CANary doesn't know any more, and only the person can remove it. */
        data object PairingStuck : Opened
    }

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var rx: BluetoothGattCharacteristic? = null
    @Volatile private var open = false
    @Volatile private var mtu = 23
    /** The phone and CANary have shown they can talk in private: later writes get less patience. */
    @Volatile private var proven = false
    /** CANary 0.8 never has a piece already when it says "no room": sending it again is right. Before 0.8 it may have. */
    @Volatile var sendAgainWhenFull = false
    @Volatile var lastStatus = 0
        private set

    private val oneAtATime = Mutex()
    @Volatile private var connected: CompletableDeferred<Int>? = null
    @Volatile private var sized: CompletableDeferred<Int>? = null
    @Volatile private var discovered: CompletableDeferred<Int>? = null
    @Volatile private var described: CompletableDeferred<Int>? = null
    @Volatile private var written: CompletableDeferred<Int>? = null
    @Volatile private var strength: CompletableDeferred<Int>? = null

    override val pieceSize: Int get() = mtu - 3

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Trace.log("ble") { "state=$newState status=$status (${words(status)})" }
            if (g !== gatt) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected?.complete(0)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) gone(g, if (status == 0) 19 else status)
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
            Trace.log("ble") { "mtu=$value status=$status" }
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value
            sized?.complete(status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { discovered?.complete(status) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { described?.complete(status) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { written?.complete(status) }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) { strength?.complete(if (status == 0) rssi else 0) }
        override fun onPhyUpdate(g: BluetoothGatt, tx: Int, rx: Int, status: Int) = Trace.log("ble") { "phy tx=$tx rx=$rx status=$status" }

        override fun onServiceChanged(g: BluetoothGatt) {
            // its firmware was updated under us: what Android remembers about it is wrong now
            Trace.log("ble") { "CANary's services changed" }
            if (g === gatt) { forgetServices(g); drop("its services changed") }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (g === gatt && c.uuid == TX) onPiece(value.copyOf())
        }

        @Deprecated("Before Android 13")
        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (g === gatt && c.uuid == TX) c.value?.let { onPiece(it.copyOf()) }
        }

        /** Android calls this though it doesn't document it: how often the two radios talk. */
        @Keep
        @Suppress("unused")
        fun onConnectionUpdated(g: BluetoothGatt, interval: Int, latency: Int, timeout: Int, status: Int) =
            Trace.log("ble") { "interval=${interval * 1.25} ms latency=$latency timeout=${timeout * 10} ms status=$status" }
    }

    /**
     * Connects and gets everything ready. [waitForIt] leaves it to the phone's radio to connect whenever CANary comes
     * into range, which takes little power and can wait as long as it likes; otherwise it looks now, for a few seconds.
     */
    suspend fun open(waitForIt: Boolean, timeoutMs: Long): Opened {
        val began = System.currentTimeMillis()
        Trace.log("ble") { "connecting to ${device.address} ${if (waitForIt) "when it is in range" else "now"} bond=${device.bondState}" }
        connected = CompletableDeferred()
        val g = device.connectGatt(context, waitForIt, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, radio)
            ?: return Opened.Failed(257, "connect")
        gatt = g
        val status = withTimeoutOrNull(timeoutMs) { connected!!.await() } ?: TIMED_OUT
        if (status != 0) return fail(status, "connect")
        Trace.log("ble") { "connected after ${System.currentTimeMillis() - began} ms" }

        sized = CompletableDeferred()
        if (g.requestMtu(WANT_MTU)) withTimeoutOrNull(6_000) { sized!!.await() }

        var t = characteristics(g)
        if (t == null && gatt != null) {
            // Android keeps what it once found; after a firmware update that can be wrong
            forgetServices(g)
            delay(600)
            t = characteristics(g)
        }
        if (t == null) return if (gatt == null) fail(lastStatus, "services") else { close(); Opened.NotACanary }
        return notifications(g, t) ?: run {
            open = true
            Trace.log("ble") { "ready after ${System.currentTimeMillis() - began} ms, pieces of $pieceSize B" }
            Opened.Ready
        }
    }

    private suspend fun characteristics(g: BluetoothGatt): BluetoothGattCharacteristic? {
        discovered = CompletableDeferred()
        if (!g.discoverServices()) return null
        val status = withTimeoutOrNull(20_000) { discovered!!.await() } ?: TIMED_OUT
        val s = if (status == 0) g.getService(SERVICE) else null
        Trace.log("ble") { "services status=$status ${if (s == null) "no CANary among ${g.services.size}" else "found"}" }
        rx = s?.getCharacteristic(RX)
        return s?.getCharacteristic(TX)?.takeIf { rx != null }
    }

    /** Null when they are on. The first time this is also when the phone and CANary pair. */
    private suspend fun notifications(g: BluetoothGatt, t: BluetoothGattCharacteristic): Opened? {
        g.setCharacteristicNotification(t, true)
        val cccd = t.getDescriptor(CCCD) ?: return Opened.NotACanary.also { close() }
        repeat(4) {
            described = CompletableDeferred()
            val started = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) }
            val status = if (!started) TIMED_OUT else withTimeoutOrNull(if (device.bondState == BluetoothDevice.BOND_BONDED) 15_000 else 60_000) { described!!.await() } ?: TIMED_OUT
            Trace.log("ble") { "notifications on: status=$status bond=${device.bondState}" }
            when {
                status == 0 -> return null
                gatt == null -> return fail(lastStatus, "notifications")
                notPaired(status) -> pair()?.let { return it }
                else -> delay(400)
            }
        }
        return fail(TIMED_OUT, "notifications")
    }

    // ───────── pairing ─────────

    /** Pairs, or pairs anew. Null when that worked and the last step can be tried again. */
    private suspend fun pair(): Opened? {
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            // the phone believes in a pairing CANary has forgotten (it was reset): remove it and start over
            Trace.log("ble") { "the phone's pairing is of no use to CANary: removing it" }
            val removed = forgetPairing()
            close()
            return if (removed) Opened.Failed(5, "pairing again") else Opened.PairingStuck
        }
        if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond()
        var asked = false
        val until = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < until && gatt != null) {
            when (device.bondState) {
                BluetoothDevice.BOND_BONDED -> { Trace.log("ble") { "paired" }; return null }
                BluetoothDevice.BOND_BONDING -> asked = true
                else -> if (asked) break
            }
            delay(200)
        }
        if (gatt == null) return fail(lastStatus, "pairing")
        Trace.log("ble") { "not paired: ${if (asked) "turned down" else "never asked"}" }
        close()
        return Opened.PairingRefused
    }

    private fun forgetPairing(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 36) {
            val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            cdm.myAssociations.firstOrNull { it.deviceMacAddress?.toString().equals(device.address, true) }?.let { if (cdm.removeBond(it.id)) return true }
        }
        device.javaClass.getMethod("removeBond").invoke(device) == true
    }.getOrDefault(false)

    private fun forgetServices(g: BluetoothGatt) { runCatching { g.javaClass.getMethod("refresh").invoke(g) } }

    // ───────── moving pieces ─────────

    override suspend fun write(piece: ByteArray): Boolean = oneAtATime.withLock {
        var refused = 0
        var full = 0
        var odd = 0
        while (true) {
            val g = gatt ?: return false
            val c = rx ?: return false
            val done = CompletableDeferred<Int>()
            written = done
            val started = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, piece, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = piece; g.writeCharacteristic(c) }
            if (!started) { // Android is busy with something else on this connection
                if (++refused > 100) return drop("Android refused to write")
                delay(25)
                continue
            }
            // the first write can be the moment Android asks the person to pair
            when (val status = withTimeoutOrNull(if (proven) 15_000L else 65_000L) { done.await() } ?: TIMED_OUT) {
                0 -> { proven = true; return true }
                GONE -> return false
                TIMED_OUT -> return drop("a write was never answered")
                17, 128, 143 -> { // no room on the other side just now
                    if (!sendAgainWhenFull) return true // before 0.8 it says this after it has taken the piece
                    if (++full > 200) return drop("CANary never made room")
                    delay(if (full < 20) 25 else 100)
                }
                5, 15, 137 -> {
                    Trace.log("ble") { "a write needs pairing (status $status, bond ${device.bondState})" }
                    if (pair() != null) return false
                }
                else -> {
                    Trace.log("ble") { "a write failed: $status" }
                    if (++odd > 2) return drop("writes fail with $status")
                    delay(100)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") false
    }

    enum class Pace { FAST, NORMAL, SLOW }

    /** How often the radios talk: fast to copy a drive, slow when nothing is going on. */
    fun pace(p: Pace) {
        val g = gatt ?: return
        val ok = g.requestConnectionPriority(when (p) {
            Pace.FAST -> BluetoothGatt.CONNECTION_PRIORITY_HIGH
            Pace.NORMAL -> BluetoothGatt.CONNECTION_PRIORITY_BALANCED
            Pace.SLOW -> BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER
        })
        Trace.log("ble") { "asked for a ${p.name.lowercase()} pace: $ok" }
    }

    /** Signal strength in dBm, or null. */
    suspend fun strength(): Int? {
        val g = gatt ?: return null
        strength = CompletableDeferred()
        return if (g.readRemoteRssi()) withTimeoutOrNull(2_000) { strength!!.await() }?.takeIf { it != 0 } else null
    }

    // ───────── endings ─────────

    private fun fail(status: Int, step: String): Opened {
        lastStatus = status
        Trace.log("ble") { "$step failed: $status (${words(status)})" }
        close()
        return Opened.Failed(status, step)
    }

    /** Gives up on this connection: it is there in name only. */
    private fun drop(why: String): Boolean {
        Trace.log("ble") { "dropping the connection: $why" }
        val g = gatt
        if (g != null) { runCatching { g.disconnect() }; gone(g, TIMED_OUT) }
        return false
    }

    private fun gone(g: BluetoothGatt, status: Int) {
        val was = open
        lastStatus = status
        open = false
        gatt = null
        rx = null
        connected?.complete(if (status == 0) 19 else status)
        listOf(sized, discovered, described, written, strength).forEach { it?.complete(GONE) }
        runCatching { g.close() }
        if (was) onGone(status)
    }

    /** Hangs up. [onGone] isn't called for this. */
    fun close() {
        open = false
        val g = gatt ?: return
        runCatching { g.disconnect() }
        gone(g, 22)
    }
}
