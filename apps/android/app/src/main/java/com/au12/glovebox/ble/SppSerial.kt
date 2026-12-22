package com.au12.glovebox.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.au12.glovebox.data.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A dongle on classic Bluetooth (most ELM327 dongles that aren't Bluetooth LE). It has to be paired in Android's
 * Bluetooth settings first, usually with 1234 or 0000. It carries no audio, so it doesn't get in the car's way.
 */
@SuppressLint("MissingPermission")
class SppSerial(private val device: BluetoothDevice) : SerialLink {
    @Volatile private var socket: BluetoothSocket? = null
    private var reader: Job? = null
    private var insecure = false
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    override suspend fun connect(autoConnect: Boolean, timeoutMs: Long): Boolean {
        close()
        // Classic Bluetooth can't wait in the background: try, and leave the radio alone for a while in between
        val until = System.currentTimeMillis() + timeoutMs
        do {
            for (plain in listOf(false, true)) {
                if (open(plain, 15_000)) return true
            }
            if (!autoConnect) return false
            delay(20_000)
        } while (System.currentTimeMillis() < until)
        return false
    }

    private suspend fun open(plain: Boolean, timeoutMs: Long): Boolean {
        val s = runCatching { if (plain) device.createInsecureRfcommSocketToServiceRecord(SPP) else device.createRfcommSocketToServiceRecord(SPP) }.getOrNull() ?: return false
        val ok = withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.IO) { runCatching { s.connect() }.isSuccess } } ?: false
        if (!ok) { runCatching { s.close() }; return false }
        insecure = plain
        socket = s
        _connected.value = true
        EventLog.log("Bluetooth (classic): connected to the dongle")
        reader = CoroutineScope(Dispatchers.IO).launch {
            val buf = ByteArray(512)
            while (true) {
                val n = runCatching { s.inputStream.read(buf) }.getOrDefault(-1)
                if (n < 0) break
                if (n > 0) incoming.trySend(buf.copyOf(n))
            }
            if (socket === s) { _connected.value = false; EventLog.log("Bluetooth (classic): disconnected") }
        }
        return true
    }

    override suspend fun write(text: String): Boolean = withContext(Dispatchers.IO) {
        val s = socket ?: return@withContext false
        runCatching { s.outputStream.write(text.toByteArray(Charsets.US_ASCII)); s.outputStream.flush() }.onFailure { close() }.isSuccess
    }

    override fun close() {
        val s = socket
        socket = null
        runCatching { s?.close() }
        reader?.cancel()
        reader = null
        _connected.value = false
    }

    override fun describe(): JSONObject = JSONObject().put("kind", "classic").put("name", runCatching { device.name }.getOrNull().orEmpty()).put("insecure", insecure)
        .put("class", runCatching { device.bluetoothClass?.deviceClass }.getOrNull() ?: JSONObject.NULL)
        .put("services", JSONArray(runCatching { device.uuids?.map { it.uuid.toString() } }.getOrNull().orEmpty()))

    companion object { val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") }
}
