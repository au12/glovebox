package com.au12.glovebox.ble

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** A "serial port" to an OBD dongle, whichever way it is connected. */
interface SerialLink {
    val connected: StateFlow<Boolean>
    /** What the dongle sent, as it came. */
    val incoming: Channel<ByteArray>
    /** [autoConnect]: wait for it in the background instead of trying once. */
    suspend fun connect(autoConnect: Boolean, timeoutMs: Long): Boolean
    suspend fun write(text: String): Boolean
    fun drain() { while (incoming.tryReceive().isSuccess) { /* discard */ } }
    fun close()
    /** Readings are coming one after the other, or it only waits: how quick the radio has to be. */
    fun busy(on: Boolean) {}
    /** The way it is connected, for a dongle report. No address: that would say whose it is. */
    fun describe(): JSONObject
    /** Nothing sensible came through this one: another pair of characteristics next time, if there is one. */
    fun wrongChannel(): Boolean = false
}
