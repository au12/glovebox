package com.au12.glovebox.canary

import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.net.Socket

/**
 * The app's own link, courier and deliverer against the real CANary engine and the real server, without a phone
 * or a radio: `canary-sim --link <port>` (au12/CANary) plays the device, a socket plays Bluetooth. Used by
 * tools/link-rig/run.sh, which starts all three and makes the connection bad on purpose.
 *
 *   LinkRig link=127.0.0.1:8199 server=http://127.0.0.1:8080 vehicle=1 dir=/tmp/phone want=12 seconds=120
 */
object LinkRig {
    private class SocketPipe(private val socket: Socket, override val pieceSize: Int) : LinkPipe {
        private val out = socket.getOutputStream()
        override suspend fun write(piece: ByteArray): Boolean = withContext(Dispatchers.IO) {
            runCatching {
                val framed = ByteArray(piece.size + 2)
                framed[0] = (piece.size shr 8).toByte()
                framed[1] = piece.size.toByte()
                piece.copyInto(framed, 2)
                out.write(framed)
                out.flush()
            }.isSuccess
        }
    }

    @JvmStatic
    fun main(args: Array<String>): Unit = runBlocking {
        val o = args.associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val (host, port) = o.getValue("link").split(':')
        val dir = File(o["dir"] ?: "/tmp/link-rig-phone")
        val vehicle = o["vehicle"]?.toInt() ?: 1
        val want = o["want"]?.toInt() ?: 1
        val until = System.currentTimeMillis() + (o["seconds"]?.toLong() ?: 120) * 1000
        val offlineUntil = System.currentTimeMillis() + (o["offline"]?.toLong() ?: 0) * 1000
        val me = o["phone"] ?: "RigPhone"
        if (o["trace"] != null) Trace.open(File(dir, "trace"), true)
        val store = CourierStore(File(dir, "courier"))
        val server = GloveboxClient(o["server"] ?: "http://127.0.0.1:8080", o["token"] ?: "")
        val deliverer = Deliverer(store, object : GloveboxServer {
            override fun send(method: String, path: String, contentType: String?, body: ByteArray?) =
                if (System.currentTimeMillis() < offlineUntil) GloveboxServer.Answer(0, "offline on purpose") else server.send(method, path, contentType, body)
        }, me)
        val scope = CoroutineScope(Dispatchers.IO)
        val work = Channel<Unit>(Channel.CONFLATED)
        var courier: Courier? = null
        scope.launch {
            while (true) {
                withTimeoutOrNull(3_000) { work.receive() }
                val r = deliverer.run()
                if (r.blocked != Blocked.NOTHING) { println("   deliver: ${r.blocked} ${r.detail}"); delay(1_000) } else courier?.poke()
            }
        }
        var connections = 0
        var relays = 0
        val started = System.currentTimeMillis()
        // with another phone at work too ("shared"), it is over when CANary has nothing left to hand to anyone
        val shared = o["shared"] != null
        fun finished(): Boolean {
            val all = store.all()
            if (shared) return all.any { it.seenAt > 0 && it.more == 0 } && all.all { c -> c.checkinDelivered && c.drives.all { it.stage == Stage.DELIVERED && it.told } }
            return all.flatMap { it.drives }.count { it.stage == Stage.DELIVERED && it.told } >= want && all.all { it.checkinDelivered }
        }
        while (System.currentTimeMillis() < until) {
            if (finished()) break
            val socket = runCatching { Socket(host, port.toInt()) }.getOrNull()
            if (socket == null) { delay(500); continue }
            connections++
            val gone = Job()
            val part = CoroutineScope(Dispatchers.IO)
            val session = LinkSession(SocketPipe(socket, o["mtu"]?.toInt() ?: 244), part, object : LinkHost {
                override suspend fun relay(request: LinkCodec.HttpRequest): ByteArray {
                    relays++
                    val a = server.send(request.method, request.url.substringAfter("//").substringAfter("/").let { "/$it" }, request.contentType, request.body)
                    return LinkCodec.httpReply(a.status, System.currentTimeMillis() / 1000, "", a.body.toByteArray())
                }
                override fun critical(json: String) = println("   critical: ${json.take(120)}")
                override fun event(event: JSONObject) { courier?.poke() }
                override fun signedOut(reason: String) { println("   signed out: $reason"); gone.complete() }
                override fun broken(why: String) { println("   broken: $why"); gone.complete() }
            })
            part.launch(Dispatchers.IO) {
                runCatching {
                    val input = DataInputStream(socket.getInputStream())
                    while (true) {
                        val piece = ByteArray(input.readUnsignedShort())
                        input.readFully(piece)
                        session.feed(piece)
                    }
                }
                session.close()
                gone.complete()
            }
            when (val r = session.signIn(o["key"] ?: "rigphonekey0123456789", o["code"], JSONObject().put("phone", me).put("app", "0.12.0").put("os", "rig").put("courier", true))) {
                is SignIn.Ok -> {
                    store.named(r.deviceId, r.name)
                    if (store.get(r.deviceId)!!.vehicleId == 0) store.belongsTo(r.deviceId, vehicle, "the rig's car", false)
                    if (r.hello != null) {
                        val c = Courier(store, session, me, arrived = { work.trySend(Unit) })
                        courier = c
                        val run = part.launch { c.run() }
                        while (run.isActive && System.currentTimeMillis() < until) {
                            if (finished()) break
                            delay(200)
                            if (gone.isCompleted) break
                        }
                        c.close()
                        courier = null
                    } else {
                        println("   before 0.8: waiting while it sends through the phone")
                        while (!gone.isCompleted && System.currentTimeMillis() < until) delay(500)
                    }
                }
                else -> println("   sign-in: $r")
            }
            session.close()
            part.cancel()
            runCatching { socket.close() }
            delay(300)
        }
        scope.cancel()
        Trace.flush()
        val drives = store.all().flatMap { it.drives }
        val good = drives.count { it.stage == Stage.DELIVERED && it.told }
        val ok = if (shared) finished() else good >= want
        println("%s: %d drives delivered and confirmed of %d wanted, %d connections, %d relays, %.1f s".format(
            if (ok) "OK" else "NOT DONE", good, want, connections, relays, (System.currentTimeMillis() - started) / 1000.0))
        drives.filter { it.stage != Stage.DELIVERED }.forEach { println("   ${it.id} ${it.stage} ${it.have}/${it.size} ${it.error}") }
        Runtime.getRuntime().halt(if (ok) 0 else 1) // open sockets and threads don't matter any more
    }
}
