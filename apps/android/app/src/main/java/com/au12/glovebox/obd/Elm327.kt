package com.au12.glovebox.obd

import com.au12.glovebox.ble.SerialLink
import com.au12.glovebox.data.EventLog
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal ELM327 command layer for the odometer, from OdoSync; proven daily on a 435i. CANary's engine has a driver of
 * its own for everything else (canary_core/src/elm.c). Two addressing modes are used, and a plain one for other makes:
 *  - BMW: header 6F1, extended address = target ECU, custom flow control (needed because
 *    every odometer answer is a multi-frame ISO-TP message).
 *  - STD: plain OBD-II to the DME on 7E0/7E8 (engine RPM, PID A6 fallback).
 * ATRV (adapter voltage) never touches the CAN bus, so it is safe to call while the car sleeps.
 */
class Elm327(private val serial: SerialLink) {

    var version: String = ""
        private set

    private sealed interface Mode {
        data object Unknown : Mode
        data class Bmw(val ecu: Int) : Mode
        data object Std : Mode
        /** Set up for one address: header, receive filter, extended address. */
        data class Raw(val key: String) : Mode
    }

    private var mode: Mode = Mode.Unknown

    /**
     * false: BMW requests go out as standard ISO 15765-4 frames (ATSP6, DLC 8, padded).
     * true:  user protocol B with variable DLC (ATPB C1 01 / ATSP B), the variant used by the
     *        well-known Torque "BMW enhanced PID" init string. Auto-selected on first success.
     */
    var bmwVariableDlc: Boolean = false
        set(v) { if (field != v) { field = v; mode = Mode.Unknown } }

    /** Send one command and return everything up to the '>' prompt, or null on timeout/link loss. */
    suspend fun send(cmd: String, timeoutMs: Long = 3000): String? {
        serial.drain()
        if (!serial.write(cmd + "\r")) return null
        val sb = StringBuilder()
        val done = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val chunk = serial.incoming.receive()
                sb.append(String(chunk, Charsets.US_ASCII))
                if (sb.indexOf(">") >= 0) break
            }
            true
        }
        if (done == null) {
            EventLog.log("ELM: '$cmd' timed out (got '${sb.toString().clean()}')")
            return null
        }
        var text = sb.substring(0, sb.indexOf(">")).replace("\u0000", "")
        // Strip a command echo if ATE0 has not taken effect yet.
        if (text.trimStart().startsWith(cmd, ignoreCase = true)) text = text.trimStart().substring(cmd.length)
        return text.trim()
    }

    suspend fun init(): Boolean {
        mode = Mode.Unknown
        val z = send("ATZ", 5000) ?: send("ATWS", 4000)
        if (z == null) {
            EventLog.log("ELM: no reply to reset")
            return false
        }
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH1", "ATAT1", "ATST96", "ATPBC101", "ATSP6", "ATCAF1", "ATCFC1")) {
            val r = send(c) ?: return false
            if (!r.contains("OK")) EventLog.log("ELM: '$c' -> '${r.clean()}' (continuing)")
        }
        version = send("ATI")?.clean().orEmpty()
        EventLog.log("ELM: ready ($version)")
        return true
    }

    suspend fun voltage(): Float? = send("ATRV", 2000)?.let(Decoders::voltage)

    suspend fun ensureBmw(ecu: Int): Boolean {
        if (mode == Mode.Bmw(ecu)) return true
        val e = "%02X".format(ecu)
        val proto = if (bmwVariableDlc) "ATSPB" else "ATSP6"
        val cmds = listOf(proto, "ATSH6F1", "ATCRA6$e", "ATCEA$e", "ATFCSH6F1", "ATFCSD${e}300000", "ATFCSM1")
        for (c in cmds) {
            val r = send(c)
            if (r == null || !r.contains("OK")) {
                EventLog.log("ELM: '$c' rejected ('${r?.clean()}'); adapter may not support BMW extended addressing")
                mode = Mode.Unknown
                return false
            }
        }
        mode = Mode.Bmw(ecu)
        return true
    }

    suspend fun ensureStd(): Boolean {
        if (mode == Mode.Std) return true
        var r = send("ATCEA") // no argument = extended addressing off
        if (r == null || !r.contains("OK")) {
            // Some clones dislike the bare form; a reset clears it reliably.
            if (!init()) return false
        }
        for (c in listOf("ATSP6", "ATFCSM0", "ATSH7E0", "ATCRA7E8")) {
            r = send(c)
            if (r == null || !r.contains("OK")) {
                mode = Mode.Unknown
                return false
            }
        }
        mode = Mode.Std
        return true
    }

    /**
     * One request to any address: sets the adapter up for it (only when it
     * changed), sends the request and returns every complete reply as (responder id, payload). A
     * "response pending" (7F xx 78) is waited out once. Null when the adapter didn't answer at all.
     * 29-bit addressing isn't supported here.
     */
    suspend fun isotp(tx: Int, rx: Int, ext: Boolean, ea: Boolean, ta: Int, req: ByteArray, timeoutMs: Int): List<Pair<Int, IntArray>>? {
        if (ext || tx > 0x7FF) return emptyList()
        val functional = tx == 0x7DF
        val key = "%03X/%03X/%s/%02X/%s".format(tx, rx, ea, ta, bmwVariableDlc)
        if (mode != Mode.Raw(key)) {
            val cmds = mutableListOf(if (ea && bmwVariableDlc) "ATSPB" else "ATSP6", "ATSH%03X".format(tx))
            cmds += if (functional || rx == 0) "ATAR" else "ATCRA%03X".format(rx)
            if (ea) {
                val e = "%02X".format(ta)
                cmds += listOf("ATCEA$e", "ATFCSH%03X".format(tx), "ATFCSD${e}300000", "ATFCSM1")
            } else {
                cmds += listOf("ATCEA", "ATFCSM0")
            }
            for (c in cmds) {
                val r = send(c) ?: return null
                if (!r.contains("OK")) {
                    mode = Mode.Unknown
                    EventLog.log("ELM: '$c' rejected ('${r.clean()}') ")
                    return emptyList()
                }
            }
            mode = Mode.Raw(key)
        }
        val hex = req.joinToString("") { "%02X".format(it) }
        val wait = (timeoutMs + 1500L).coerceAtMost(6000L)
        repeat(2) { attempt ->
            val resp = send(hex, wait) ?: return null
            val frames = CanFrames.parse(resp)
            val ids = if (functional || rx == 0) frames.map { it.id }.filter { it in 0x7E8..0x7EF }.distinct() else listOf(rx)
            val out = ids.flatMap { id ->
                CanFrames.reassemble(frames, id, extendedAddressing = ea)
                    .filter { !(it.size >= 3 && it[0] == 0x7F && it[2] == 0x78) }
                    .map { id to it }
            }
            val pendingOnly = out.isEmpty() && frames.isNotEmpty() && ids.any { id ->
                CanFrames.reassemble(frames, id, ea).any { it.size >= 3 && it[0] == 0x7F && it[2] == 0x78 }
            }
            if (!pendingOnly || attempt == 1) return out
            kotlinx.coroutines.delay(300)
        }
        return emptyList()
    }

    /** The engine used the dongle meanwhile: set it up again. */
    fun forgetSetup() { mode = Mode.Unknown }

    private fun String.clean() = replace("\r", " ").replace("\n", " ").trim()
}
