package com.au12.glovebox.ble

import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A Wi-Fi dongle, which is a network of its own with one port. For testing one ("Test an OBD dongle"), not for drives:
 * the phone would have to leave every other network for it, wireless Android Auto's included.
 */
class TcpSerial(private val host: String, private val port: Int, private val network: Network? = null) : SerialLink {
    @Volatile private var socket: Socket? = null
    private var reader: Job? = null
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    override suspend fun connect(autoConnect: Boolean, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        close()
        val s = Socket()
        runCatching {
            network?.bindSocket(s) // the phone would rather use mobile data: this network has no internet
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), timeoutMs.toInt().coerceIn(500, 20_000))
        }.onFailure { runCatching { s.close() }; return@withContext false }
        socket = s
        _connected.value = true
        reader = CoroutineScope(Dispatchers.IO).launch {
            val buf = ByteArray(1024)
            while (true) {
                val n = runCatching { s.getInputStream().read(buf) }.getOrDefault(-1)
                if (n < 0) break
                if (n > 0) incoming.trySend(buf.copyOf(n))
            }
            if (socket === s) _connected.value = false
        }
        true
    }

    override suspend fun write(text: String): Boolean = withContext(Dispatchers.IO) {
        val s = socket ?: return@withContext false
        runCatching { s.getOutputStream().write(text.toByteArray(Charsets.US_ASCII)); s.getOutputStream().flush() }.onFailure { close() }.isSuccess
    }

    override fun close() {
        val s = socket
        socket = null
        runCatching { s?.close() }
        reader?.cancel()
        reader = null
        _connected.value = false
    }

    override fun describe(): JSONObject = JSONObject().put("kind", "wifi").put("address", host).put("port", port)
}
