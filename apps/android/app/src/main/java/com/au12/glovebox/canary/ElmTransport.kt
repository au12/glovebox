package com.au12.glovebox.canary

import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.obd.Elm327
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL

/**
 * The phone's side of CANary: requests go to the car through the OBD dongle (OdoSync's ELM327
 * driver), uploads go to Glovebox over the phone's connection. The supply voltage is the one the
 * trip service last read, so the engine never adds ATRV traffic of its own.
 */
class ElmTransport : CanaryTransport() {
    /** The dongle's driver for the current connection; null while the phone isn't connected to it. */
    @Volatile var elm: Elm327? = null

    override fun request(tx: Int, rx: Int, ext: Boolean, ea: Boolean, ta: Int, req: ByteArray, timeoutMs: Int): ByteArray? {
        val e = elm ?: return null
        val replies = runBlocking { e.isotp(tx, rx, ext, ea, ta, req, timeoutMs) } ?: return null
        val first = replies.firstOrNull() ?: return null
        return withId(first.first, first.second)
    }

    override fun requestMulti(tx: Int, rx: Int, ext: Boolean, ea: Boolean, ta: Int, req: ByteArray, timeoutMs: Int): Array<ByteArray>? {
        val e = elm ?: return null
        val replies = runBlocking { e.isotp(tx, rx, ext, ea, ta, req, timeoutMs) } ?: return null
        return replies.map { withId(it.first, it.second) }.toTypedArray()
    }

    override fun vbat(): Float = LiveStatus.current.voltage ?: Float.NaN

    override fun http(method: String, url: String, apiKey: String?, contentType: String?, body: ByteArray?, timeoutMs: Int): HttpResult? =
        runCatching {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.instanceFollowRedirects = false
                conn.connectTimeout = timeoutMs.coerceIn(3000, 30000)
                conn.readTimeout = timeoutMs.coerceIn(5000, 60000)
                if (!apiKey.isNullOrBlank()) conn.setRequestProperty("x-api-key", apiKey)
                conn.setRequestProperty("culture-invariant", "true")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val status = conn.responseCode
                val bytes = (if (status in 200..399) conn.inputStream else conn.errorStream)?.use { it.readBytes() }
                HttpResult(status, bytes, (conn.date / 1000).coerceAtLeast(0), conn.getHeaderField("Location"))
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
}
