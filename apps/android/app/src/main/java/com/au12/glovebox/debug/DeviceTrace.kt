package com.au12.glovebox.debug

import android.content.Context
import com.au12.glovebox.canary.Checkup
import com.au12.glovebox.canary.LinkSession
import com.au12.glovebox.data.Settings
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject

/**
 * CANary's own detailed record, brought to the phone line by line while debug mode is on: its side of every
 * message, the radio, why it stays awake. Each line gets the phone's time, so both records fall into one order.
 * Switching the phone's debug mode on switches CANary's on with it, and off again the next time they meet.
 */
object DeviceTrace {
    private const val HISTORY = 64 * 1024L
    private const val PART = 12_000
    private class Position(val boot: String, val next: Long)
    private val positions = HashMap<String, Position>()
    private val header = Regex("^# from=(\\d+) next=(\\d+) total=(\\d+) boot=(\\d+) now=\\+(\\d+) .*on=(\\d)")
    private val line = Regex("^\\+(\\d+) (.*)$")

    /** The lines of one answer with the phone's time put in, and where to go on from. Null when it isn't one. */
    fun parse(text: String, phoneNow: Long): Triple<List<String>, Long, Long>? {
        val h = header.find(text.substringBefore('\n')) ?: return null
        val deviceNow = h.groupValues[5].toLong()
        val lines = text.lineSequence().drop(1).filter { it.isNotBlank() }.map { l ->
            line.find(l)?.let { "${Trace.time(phoneNow - (deviceNow - it.groupValues[1].toLong()))} ${it.groupValues[2]}" } ?: "${Trace.time(phoneNow)} $l"
        }.toList()
        return Triple(lines, h.groupValues[2].toLong(), h.groupValues[3].toLong())
    }

    suspend fun follow(context: Context, session: LinkSession, records: Boolean) {
        if (!records) return // before 0.8 it keeps no such record
        val device = session.hello?.device ?: return
        val settings = Settings.get(context)
        var on = false
        while (currentCoroutineContext().isActive) {
            if (Trace.on) {
                // Its record is on already, or asking for it would make it restart (0.8.0, on any request for its settings).
                if (!on && session.hello?.let { it.debug || it.firmware == Checkup.RESTARTS } == true) on = true
                if (!on) {
                    val until = System.currentTimeMillis() / 1000 + DebugMode.AUTO_OFF_DAYS * 86_400L
                    val r = session.api("POST", "/api/config", null, JSONObject().put("debug", JSONObject().put("on", true).put("until", until)).toString())
                    on = r.status == 200
                    if (on && session.hello?.debug == false) settings.update { putString("canaryDebugByUs", device) }
                }
                read(session, device)
            } else if (settings.current.canaryDebugByUs == device && session.hello?.firmware != Checkup.RESTARTS) {
                val r = session.api("POST", "/api/config", null, JSONObject().put("debug", JSONObject().put("on", false)).toString())
                if (r.status == 200) settings.update { remove("canaryDebugByUs") }
                on = false
            }
            delay(if (Trace.on) 5_000 else 15_000)
        }
    }

    private suspend fun read(session: LinkSession, device: String) = read(device, session.hello?.boot.toString()) { query -> String(session.api("GET", "/api/trace", query, null).body, Charsets.UTF_8) }

    /** The newest lines of an engine's record, wherever it runs: on a CANary device, or on this phone with a dongle. */
    suspend fun read(device: String, boot: String, ask: suspend (String) -> String) {
        var at = positions[device]?.takeIf { it.boot == boot }?.next ?: -1L
        repeat(6) {
            if (at < 0) {
                at = (parse(ask("from=${Long.MAX_VALUE}&max=1024"), 0)?.third ?: return) - HISTORY
                if (at < 0) at = 0
            }
            val (lines, next, total) = parse(ask("from=$at&max=$PART"), System.currentTimeMillis()) ?: return
            Trace.device(lines)
            if (next <= at) return
            at = next
            positions[device] = Position(boot, next)
            if (next >= total) return
        }
    }
}
