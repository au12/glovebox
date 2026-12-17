package com.au12.glovebox.canary

/** The CANary engine (C, from au12/CANary) as the app sees it. See app/src/main/cpp/canary_jni.c. */
internal object CanaryNative {
    val loaded: Boolean = runCatching { System.loadLibrary("canary") }.isSuccess

    @JvmStatic external fun create(dataDir: String, profilesDir: String, deviceId: String, transport: CanaryTransport): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun vehicleStep(handle: Long)
    @JvmStatic external fun syncStep(handle: Long)
    @JvmStatic external fun endDrive(handle: Long, reason: String)
    /** The engine's HTTP API: "<status>\n<body>" as UTF-8. */
    @JvmStatic external fun api(handle: Long, method: String, path: String, query: String?, body: String?): ByteArray
}

/** What [CanaryTransport.http] hands back to the engine. Field names are read by the native side. */
class HttpResult(
    @JvmField val status: Int,
    @JvmField val body: ByteArray?,
    @JvmField val serverTime: Long,
    @JvmField val location: String?,
)

/**
 * Everything the engine needs from the phone. Called from the engine's own threads; each call may
 * block. Method names and signatures are looked up by the native side, so keep them as they are.
 */
abstract class CanaryTransport {
    /** The reply with the responder's id in the first four bytes (big endian); null when nothing answered. */
    abstract fun request(tx: Int, rx: Int, ext: Boolean, ea: Boolean, ta: Int, req: ByteArray, timeoutMs: Int): ByteArray?
    abstract fun requestMulti(tx: Int, rx: Int, ext: Boolean, ea: Boolean, ta: Int, req: ByteArray, timeoutMs: Int): Array<ByteArray>?
    abstract fun vbat(): Float
    abstract fun http(method: String, url: String, apiKey: String?, contentType: String?, body: ByteArray?, timeoutMs: Int): HttpResult?

    companion object {
        fun withId(id: Int, payload: IntArray): ByteArray {
            val out = ByteArray(4 + payload.size)
            out[0] = (id ushr 24).toByte(); out[1] = (id ushr 16).toByte(); out[2] = (id ushr 8).toByte(); out[3] = id.toByte()
            payload.forEachIndexed { i, v -> out[4 + i] = v.toByte() }
            return out
        }
    }
}
