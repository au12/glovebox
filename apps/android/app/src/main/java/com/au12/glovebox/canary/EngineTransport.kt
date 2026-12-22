package com.au12.glovebox.canary

import java.net.HttpURLConnection
import java.net.URL

/**
 * The phone's side of the engine: bytes to the OBD dongle through whatever connection the trip service has
 * ([DonglePipe]), and uploads to Glovebox over the phone's own connection.
 */
class EngineTransport : CanaryTransport() {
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
