package com.au12.glovebox.canary

import com.au12.glovebox.ble.TcpSerial
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import kotlin.system.exitProcess

/**
 * The app's own way to a dongle, end to end without a phone: the pipe, the native bridge and CANary's engine, talking
 * to CANary's simulated dongle over a socket (`canary-elm` in au12/CANary). Run by tools/dongle-rig.sh, not by CI's tests.
 */
object DongleRig {
    private var failed = 0
    private fun check(ok: Boolean, what: String) { println((if (ok) "ok   " else "FAIL ") + what); if (!ok) failed++ }

    private class Transport : CanaryTransport() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun http(method: String, url: String, apiKey: String?, contentType: String?, body: ByteArray?, timeoutMs: Int): HttpResult? { asked += "$method $url"; return null }
    }

    @JvmStatic fun main(args: Array<String>) {
        val port = args[0].toInt()
        val profiles = args[1]
        val expect = args[2] // the profile it should pick
        val known = File(args[3]).readText()
        val dir = File(args[4]).apply { deleteRecursively(); mkdirs() }
        check(CanaryNative.loaded, "the native library loads")
        val likely = String(CanaryNative.dongleLikely(known, "VEEPEAK", null))
        check(likely.startsWith("3\n"), "a Veepeak is recognised: ${likely.replace('\n', ' ')}")
        check(String(CanaryNative.donglePick(known, null, "[]")) == "[]", "nothing to talk through: nothing picked")

        // a drive: the engine on the phone
        val transport = Transport()
        val h = CanaryNative.create(dir.path, profiles, "phone-rig00001", transport)
        check(h != 0L, "the engine starts")
        val l = TcpSerial("127.0.0.1", port)
        runBlocking { l.connect(false, 3000) }
        transport.link = l
        CanaryNative.dongle(h, CanaryNative.CONNECTED)
        CanaryNative.dongle(h, CanaryNative.WAKE)
        fun now() = EngineNow.of(CanaryNative.now(h))
        fun until(s: Int, done: () -> Boolean): Boolean { val end = System.currentTimeMillis() + s * 1000L; while (System.currentTimeMillis() < end) { CanaryNative.vehicleStep(h); if (done()) return true }; return false }
        check(until(60) { now().awake }, "finds the car awake")
        check(until(60) { now().driving && (now().rpm ?: 0.0) > 300 }, "the drive starts, ${now().rpm?.toInt()} rpm")
        check(until(40) { now().odometerKm > 1000 }, "reads the odometer: ${now().odometerKm} km")
        until(25) { false }
        val st = JSONObject(String(CanaryNative.api(h, "GET", "/api/status", null, null)).substringAfter('\n'))
        check(st.getJSONObject("vehicle").getJSONObject("profile").getString("id") == expect, "profile ${st.getJSONObject("vehicle").getJSONObject("profile").getString("id")}")
        check(st.getJSONObject("dongle").getInt("combined") >= 0 && now().voltage != null, "dongle: ${st.getJSONObject("dongle")}, ${now().voltage} V")
        // the connection drops and comes back in the middle of the drive
        CanaryNative.dongle(h, CanaryNative.GONE)
        l.close()
        transport.link = null
        repeat(5) { CanaryNative.vehicleStep(h) }
        val l2 = TcpSerial("127.0.0.1", port)
        runBlocking { l2.connect(false, 3000) }
        transport.link = l2
        CanaryNative.dongle(h, CanaryNative.CONNECTED)
        CanaryNative.dongle(h, CanaryNative.WAKE)
        val before = JSONObject(String(CanaryNative.api(h, "GET", "/api/status", null, null)).substringAfter('\n')).getJSONObject("trip").optInt("samples")
        until(15) { false }
        val trip = JSONObject(String(CanaryNative.api(h, "GET", "/api/status", null, null)).substringAfter('\n')).getJSONObject("trip")
        check(trip.getBoolean("active") && trip.optInt("samples") > before + 10, "the same drive goes on after a dropped connection ($before, then ${trip.optInt("samples")} readings)")
        CanaryNative.dongle(h, CanaryNative.ODOMETER)
        CanaryNative.endDrive(h, "rig")
        check(File(dir, "logs").listFiles().orEmpty().any { it.name.endsWith(".cnl") && it.readText().contains("#hold fast=") }, "the drive is recorded, with its hold times")
        // and it goes to the server: up to 0.12 the engine on the phone was never told where the server was, or that it was online
        CanaryNative.api(h, "POST", "/api/config", null, JSONObject().put("glovebox", JSONObject().put("url", "http://glovebox.test").put("vehicle_id", 1).put("upload_logs", true)).toString())
        CanaryNative.api(h, "POST", "/api/sync", null, null)
        repeat(3) { CanaryNative.syncStep(h) }
        check(transport.asked.isNotEmpty(), "it asks the server: ${transport.asked.firstOrNull()}")
        CanaryNative.destroy(h)
        l2.close()

        // the dongle test, with the car still running
        val link = TcpSerial("127.0.0.1", port)
        check(runBlocking { link.connect(false, 3000) }, "connects")
        val pipe = DonglePipe().also { it.link = link }
        val t = CanaryNative.testNew(pipe, link.describe().toString(), "rig", true)
        var last = -1
        while (CanaryNative.testStep(t)) { last = String(CanaryNative.testStatus(t)).substringBefore('\n').toInt() }
        val report = JSONObject(String(CanaryNative.testReport(t)))
        CanaryNative.testFree(t)
        check(last > 80, "the test ran to the end ($last %)")
        check(report.getString("verdict") in setOf("full", "good", "basic"), "verdict ${report.getString("verdict")}: ${report.getString("summary")}")
        check(!report.isNull("car") && report.getJSONObject("connection").getString("kind") == "wifi", "with a car and the connection in it")
        link.close()
        println(if (failed == 0) "all well" else "$failed failed")
        exitProcess(if (failed == 0) 0 else 1)
    }
}
