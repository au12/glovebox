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
    /** Tells the engine about its dongle: one of [GONE], [CONNECTED], [SHARED], [RELEASE], [WAKE], [ODOMETER]. */
    @JvmStatic external fun dongle(handle: Long, what: Int)
    /** See [EngineNow]. */
    @JvmStatic external fun now(handle: Long): DoubleArray
    /** What this phone is called, on the drives and in the check-ins. */
    @JvmStatic external fun phoneName(handle: Long, name: String)
    /** The VIN of the car the dongle is in; "?" while it may be another car than before, "" when the car says none. */
    @JvmStatic external fun vin(handle: Long): ByteArray

    /** "<0 to 3>\n<what to call it>": how likely a Bluetooth device is an OBD dongle. */
    @JvmStatic external fun dongleLikely(known: String?, name: String?, services: String?): ByteArray
    /** JSON: which characteristics to talk to a dongle through, best first. */
    @JvmStatic external fun donglePick(known: String?, name: String?, services: String?): ByteArray
    @JvmStatic external fun testNew(pipe: DonglePipe, connection: String, app: String, car: Boolean): Long
    @JvmStatic external fun testStep(test: Long): Boolean
    @JvmStatic external fun testStatus(test: Long): ByteArray
    @JvmStatic external fun testReport(test: Long): ByteArray
    @JvmStatic external fun testFree(test: Long)

    const val GONE = 0
    const val CONNECTED = 1
    /** The app's own requests went through the dongle: its set-up is not what the engine left. */
    const val SHARED = 2
    /** The app is about to use the dongle itself. */
    const val RELEASE = 3
    const val WAKE = 4
    const val ODOMETER = 5
}

/** What the engine knows about the car right now. */
data class EngineNow(val state: Int, val driving: Boolean, val rpm: Double?, val odometerKm: Double, val odometerAt: Long, val readsOdometer: Boolean, val voltage: Double?, val distanceKm: Double, val msPerRequest: Double?) {
    /** The car answered and is awake: the ignition is on or the engine runs. */
    val awake: Boolean get() = state == RUNNING || state == IGNITION_ON
    val off: Boolean get() = state == OFF

    companion object {
        const val RUNNING = 3
        const val IGNITION_ON = 4
        const val OFF = 5
        fun of(v: DoubleArray) = EngineNow(v[0].toInt(), v[1] > 0, v[2].takeUnless(Double::isNaN), v[3], v[4].toLong(), v[5] > 0, v[6].takeUnless(Double::isNaN), v[7], v[8].takeUnless(Double::isNaN))
    }
}

/** What [CanaryTransport.http] hands back to the engine. Field names are read by the native side. */
class HttpResult(
    @JvmField val status: Int,
    @JvmField val body: ByteArray?,
    @JvmField val serverTime: Long,
    @JvmField val location: String?,
)

/**
 * The bytes to and from an OBD dongle, however it is connected. Called from the engine's own threads, and each call
 * may block. Method names and signatures are looked up by the native side, so keep them as they are.
 */
open class DonglePipe {
    @Volatile var link: com.au12.glovebox.ble.SerialLink? = null
        set(v) { field = v; rest = EMPTY }
    private var rest = EMPTY

    /** 0 when it went out, less when the connection is gone. */
    open fun write(data: ByteArray): Int {
        val l = link ?: return -1
        return if (kotlinx.coroutines.runBlocking { l.write(String(data, Charsets.US_ASCII)) }) 0 else -1
    }

    /** What has come, at most [cap] bytes; empty when nothing did in time; null when the connection is gone. */
    open fun read(cap: Int, timeoutMs: Int): ByteArray? {
        val l = link ?: return null
        if (rest.isEmpty()) {
            val got = l.incoming.tryReceive().getOrNull()
                ?: if (timeoutMs > 0) kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(timeoutMs.toLong()) { l.incoming.receive() } } else null
            if (got == null) return if (l.connected.value) EMPTY else null
            rest = got
        }
        val out = if (rest.size <= cap) rest else rest.copyOf(cap)
        rest = if (rest.size <= cap) EMPTY else rest.copyOfRange(cap, rest.size)
        return out
    }

    private companion object { val EMPTY = ByteArray(0) }
}

/** Everything the engine needs from the phone. */
abstract class CanaryTransport : DonglePipe() {
    abstract fun http(method: String, url: String, apiKey: String?, contentType: String?, body: ByteArray?, timeoutMs: Int): HttpResult?
}
