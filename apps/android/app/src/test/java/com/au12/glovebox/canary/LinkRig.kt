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
 *
 * The server works out the car from the VIN. `vehicle` counts for one that can't (`old-server`), and when the person
 * says which car it is (`pick`). `again`: seconds until it asks again while another phone has CANary; `take`: seconds
 * after which its person taps "Use this phone instead".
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
        }, me, news = { println("   news: $it") })
        val again = o["again"]?.toLong()
        var takeAt = 0L
        var taking = false
        /** For the check that CANary never has two phones: when this one had it. */
        fun seat(has: Boolean) = println((if (has) "   HAS " else "   LET ") + System.currentTimeMillis())
        val scope = CoroutineScope(Dispatchers.IO)
        val work = Channel<Unit>(Channel.CONFLATED)
        var courier: Courier? = null
        scope.launch {
            while (true) {
                withTimeoutOrNull(3_000) { work.receive() }
                val r = deliverer.run()
                // a car that gives no VIN: its person says which one it is, as Carrier.choose passes it on
                val c = store.all().firstOrNull()
                if (o["pick"] != null && c != null && c.checkinDelivered && c.vehicleId != vehicle) {
                    println("   the app asks which car (${c.how}); told it $vehicle")
                    store.belongsTo(c.device, vehicle, "the rig's car", true)
                    println("   the server: " + runCatching { server.canaryPut(c.device, vehicle) }.fold({ "took it" }, { it.message }))
                    work.trySend(Unit)
                }
                if (r.blocked != Blocked.NOTHING) { println("   deliver: ${r.blocked} ${r.detail}"); delay(1_000) } else courier?.poke()
            }
        }
        var goodbye = ""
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
                override fun event(event: JSONObject) {
                    if (event.optString("ev") == "bye") goodbye = event.optString("why")
                    if (goodbye == "taken") gone.complete() else courier?.poke()
                }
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
            var pause = 300L
            when (val r = session.signIn(o["key"] ?: "rigphonekey0123456789", o["code"], JSONObject().put("phone", me).put("app", "0.14.0").put("os", "rig").put("courier", true), take = taking)) {
                is SignIn.Taken -> {
                    println("   ${r.seat.by} has it; it said to ask again in ${r.seat.waitS} s")
                    if (takeAt == 0L && o["take"] != null) takeAt = System.currentTimeMillis() + o.getValue("take").toLong() * 1000
                    pause = if (takeAt > 0) maxOf(300, takeAt - System.currentTimeMillis()) else (again ?: r.seat.waitS.toLong()) * 1000
                    taking = takeAt > 0
                }
                is SignIn.Ok -> {
                    seat(true)
                    if (taking) { println("   took it"); taking = false; takeAt = 0 }
                    store.named(r.deviceId, r.name)
                    if (store.get(r.deviceId)!!.vehicleId == 0 && o["old-server"] != null) store.belongsTo(r.deviceId, vehicle, "the rig's car", false)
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
                    // CANary said another phone took it: this one keeps off, as the app does
                    if (goodbye == "taken") { println("   another phone took it"); pause = (again ?: 120) * 1000; goodbye = "" }
                    seat(false)
                }
                else -> println("   sign-in: $r")
            }
            session.close()
            part.cancel()
            runCatching { socket.close() }
            if (!finished()) delay(pause)
        }
        scope.cancel()
        Trace.flush()
        val drives = store.all().flatMap { it.drives }
        val good = drives.count { it.stage == Stage.DELIVERED && it.told }
        val ok = if (shared) finished() else good >= want
        println("%s: %d drives delivered and confirmed of %d wanted, %d connections, %d relays, %.1f s".format(
            if (ok) "OK" else "NOT DONE", good, want, connections, relays, (System.currentTimeMillis() - started) / 1000.0))
        drives.filter { it.stage != Stage.DELIVERED }.forEach { println("   ${it.id} ${it.stage} ${it.have}/${it.size} ${it.error}") }
        drives.filter { it.stage == Stage.DELIVERED }.groupingBy { it.wentTo }.eachCount().forEach { (car, n) -> println("   $n went to: ${car.ifBlank { "(not said)" }}") }
        store.all().forEach { println("   CANary is in: ${it.vehicleName.ifBlank { it.newCarName.ifBlank { "?" } }} (${it.how}${if (it.unsure) ", unsure" else ""})") }
        Runtime.getRuntime().halt(if (ok) 0 else 1) // open sockets and threads don't matter any more
    }
}
