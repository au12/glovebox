package com.au12.glovebox.canary

import com.au12.glovebox.data.GVehicle
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.PairedCanary
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.Status
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.debug.DeviceTrace
import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.CRC32
import kotlin.random.Random

private fun crc(b: ByteArray) = "%08x".format(CRC32().apply { update(b) }.value)

/** A CANary that never was: speaks the link as the device does, and misbehaves on request. */
private class FakeCanary(val drives: MutableMap<String, ByteArray>, val old: Boolean = false) {
    var hangUpAfterPieces = Int.MAX_VALUE
    var lateMs = 0L
    var swallow: (String) -> Boolean = { false }
    var damageOnce = false
    val held = HashMap<String, String>()
    val copying = HashMap<String, String>()
    val askedBy = LinkedHashSet<String>()
    val delivered = LinkedHashSet<String>()
    val asked = ArrayList<String>()
    var growing: String? = null
    var grown = 0
    var clock = 0L
    var firmware = "0.8.0"
    /** The car it is in, and for a CANary since 0.10 the car each drive was made in. */
    var vin = "3VV2B7AX5JM012345"
    var unsure = false
    val vins = HashMap<String, String>()
    /** One phone at a time (0.10): who has it, null for nobody; [onePhone] false for a CANary from before. */
    var onePhone = false
    var seat: String? = null
    val profile = """{"id":"fake","monitors":[]}""".toByteArray()
    private val scope = CoroutineScope(Dispatchers.IO)

    /** One connection to it. */
    inner class Line : LinkPipe {
        lateinit var session: LinkSession
        private val toDevice = Channel<ByteArray>(Channel.UNLIMITED)
        private val assembler = LinkCodec.Assembler()
        private var pieces = 0
        @Volatile var up = true
        override val pieceSize = 100
        init { scope.launch { for (p in toDevice) assembler.feed(p)?.let { (k, b) -> handle(k, b) } } }

        override suspend fun write(piece: ByteArray): Boolean { if (!up) return false; toDevice.send(piece); return true }

        private fun say(kind: Char, payload: ByteArray) {
            for (p in LinkCodec.pieces(kind, payload, 244)) {
                if (!up) return
                if (++pieces > hangUpAfterPieces) { hangUpAfterPieces = Int.MAX_VALUE; up = false; session.close(); return }
                session.feed(p)
            }
        }

        private suspend fun handle(kind: Char, b: ByteArray) {
            val text = String(b, Charsets.UTF_8)
            when (kind) {
                'P' -> say('p', if (text.startsWith("setup\n") || text.startsWith("code 123456")) "ok canary-fake01\nFake".toByteArray() else "no wrong pairing code".toByteArray())
                'A' -> { val (m, p, q, body) = parts(text); answer(m, p, q, body).let { (s, t, d) -> say('a', "$s\n$t\n\n".toByteArray() + d) } }
                'Q' -> {
                    val id = text.substringBefore('\n')
                    val (m, p, q, body) = parts(text.substringAfter('\n'))
                    if (swallow(p)) return
                    val r = answer(m, p, q, body)
                    if (lateMs > 0) { val ms = lateMs; lateMs = 0; scope.launch { delay(ms); say('q', "$id\n${r.first}\n${r.second}\n\n".toByteArray() + r.third) } }
                    else say('q', "$id\n${r.first}\n${r.second}\n\n".toByteArray() + r.third)
                }
            }
        }
    }

    private fun parts(s: String): List<String> { val l = s.split("\n", limit = 5); return listOf(l[0], l[1], l[2], l.getOrElse(4) { "" }) }
    private fun json(o: Any, status: Int = 200) = Triple(status, "application/json", o.toString().toByteArray())

    private fun answer(method: String, path: String, query: String, body: String): Triple<Int, String, ByteArray> {
        asked += "$method $path"
        val q = query.split('&').filter { it.contains('=') }.associate { it.substringBefore('=') to it.substringAfter('=') }
        if (old && (path.startsWith("/api/outbox") || path == "/api/link/hello" || path == "/api/checkin")) return json("""{"ok":false}""", 404)
        return when (path) {
            "/api/link/hello" -> {
                val who = JSONObject(body)
                if (seat == null || who.optBoolean("take")) seat = who.optString("phone")
                json(JSONObject().put("ok", true).put("v", 2).put("device", "canary-fake01").put("name", "Fake").put("fw", firmware).put("boot", 3).put("uptime_s", 40).put("debug", false).apply {
                    if (onePhone) put("seat", if (seat == who.optString("phone")) JSONObject().put("yours", true) else JSONObject().put("yours", false).put("phone", seat).put("here", true).put("wait_s", 120))
                })
            }
            "/api/link/leave" -> { seat = null; json("""{"ok":true}""") }
            "/api/outbox" -> {
                val list = JSONArray()
                drives.filterKeys { it !in delivered }.forEach { (id, bytes) ->
                    val now = id == growing
                    list.put(JSONObject().put("id", id).put("start", 1_797_800_000L).put("duration_s", 600).put("distance_km", 12.5).put("raw", bytes.size * 6L).put("state", if (now) "recording" else "ready")
                        .put("enc", "cnz").put("size", if (now) grown else bytes.size).put("final", !now).apply { if (!now) put("crc", crc(bytes)).put("rawcrc", "0badcafe"); vins[id]?.let { v -> if (v == "?") put("vin", "").put("unsure", true) else put("vin", v) }; held[id]?.let { put("held_by", it).put("held_at", 1_797_800_000L) }; copying[id]?.let { put("copying_by", it) } })
                }
                json(JSONObject().put("device", "canary-fake01").put("fw", firmware).put("time", clock).put("rev", 1).put("vin", if (unsure) "" else vin).put("unsure", unsure).put("car", "running").put("driving", growing != null)
                    .put("can_sleep", false).put("awake_because", "vehicle is awake").put("profile", fnv(profile)).put("share", true).put("drives", list).put("more", 0))
            }
            "/api/outbox/file" -> {
                val bytes = drives[q["id"]] ?: return json("""{"ok":false}""", 404)
                askedBy += q["by"].orEmpty()
                val from = q.getValue("from").toInt()
                val to = minOf(from + q.getValue("max").toInt(), if (q["id"] == growing) grown else bytes.size)
                var part = bytes.copyOfRange(from, to)
                if (damageOnce && from == 0) { damageOnce = false; part = part.copyOf().also { it[0] = (it[0] + 1).toByte() } }
                Triple(200, "application/octet-stream; enc=cnz", part)
            }
            "/api/outbox/ack" -> {
                val o = JSONObject(body)
                o.getJSONArray("drives").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.forEach { if (it.getString("state") == "delivered") delivered += it.getString("id") else held[it.getString("id")] = o.getString("by") }
                json("""{"ok":true}""")
            }
            "/api/checkin" -> json("""{"device":"canary-fake01","fw":"0.8.0","profile":{"hash":"${fnv(profile)}"}}""")
            "/api/profile" -> Triple(200, "application/json; total=${profile.size}", profile)
            "/api/time" -> { clock = JSONObject(body).getLong("unix"); json("""{"ok":true}""") }
            else -> json("""{"ok":true}""")
        }
    }

    companion object {
        fun fnv(b: ByteArray): String { var h = 2166136261L.toInt(); for (x in b) { h = h xor (x.toInt() and 0xFF); h *= 16777619 }; return "%08x".format(h) }
    }
}

/** A server that keeps what it is sent, and says no on request. */
private class FakeServer : GloveboxServer {
    val got = HashMap<String, ByteArray>()
    val done = LinkedHashSet<String>()
    val log = ArrayList<String>()
    var offline = false
    var takesAtMost = Int.MAX_VALUE
    var refuse: ((String) -> GloveboxServer.Answer?) = { null }
    var profiles = 0
    /** A server since 0.14 works out the car from the VIN: what it says about a check-in, and where a drive with a VIN goes. */
    var byVin = false
    var checkin = ""
    val cars = HashMap<String, String>()
    override fun send(method: String, path: String, contentType: String?, body: ByteArray?): GloveboxServer.Answer {
        log += "$method $path"
        if (offline) return GloveboxServer.Answer(0, "no network")
        refuse(path)?.let { return it }
        if ((body?.size ?: 0) > takesAtMost) return GloveboxServer.Answer(413, "too big")
        val q = path.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val id = path.substringAfter("/trips/", "").substringBefore('/')
        val car = cars[q["vin"].orEmpty()]?.let { ",$it" }.orEmpty()
        return when {
            path == "/api/canary/hello" -> GloveboxServer.Answer(200, """{"canary_api":1,"server":"Glovebox"${if (byVin) ",\"routes_by_vin\":1" else ""}}""")
            path.startsWith("/api/canary/checkin") -> GloveboxServer.Answer(200, """{"ok":true,"have_profile":${profiles > 0}${if (checkin.isEmpty()) "" else ",$checkin"}}""")
            path.startsWith("/api/canary/profile") -> { profiles++; GloveboxServer.Answer(200, """{"ok":true}""") }
            path.contains("/status") -> GloveboxServer.Answer(200, """{"ok":true,"received":${got[id]?.size ?: 0},"complete":${id in done}$car}""")
            else -> {
                val have = got[id] ?: ByteArray(0)
                if (q.getValue("offset").toInt() == have.size) got[id] = have + body!!
                val complete = got.getValue(id).size.toString() == q["total"]
                if (complete) done += id
                GloveboxServer.Answer(200, """{"ok":true,"received":${got.getValue(id).size},"complete":$complete$car}""")
            }
        }
    }
}

private object Quiet : LinkHost {
    override suspend fun relay(request: LinkCodec.HttpRequest) = ByteArray(0)
    override fun critical(json: String) = Unit
    override fun event(event: JSONObject) = Unit
    override fun signedOut(reason: String) = Unit
    override fun broken(why: String) = Unit
}

class CourierTest {
    private val dir = File.createTempFile("courier", "").let { it.delete(); it.mkdirs(); it }
    private val rnd = Random(7)
    private fun drive(size: Int) = rnd.nextBytes(size)
    private val key = "phonekey0123456789"
    private val me = JSONObject().put("phone", "Test").put("courier", true)

    @After fun clean() { dir.deleteRecursively() }

    /** Connects again and again, as the service does, until [until] or it takes too long. */
    private fun carry(d: FakeCanary, store: CourierStore, until: () -> Boolean) = runBlocking {
        var connections = 0
        withTimeout(30_000) {
            while (!until()) {
                connections++
                val scope = CoroutineScope(Dispatchers.IO)
                val line = d.Line()
                val s = LinkSession(line, scope, Quiet)
                line.session = s
                val r = s.signIn(key, null, me)
                if (r is SignIn.Ok) {
                    val c = Courier(store, s, "Test")
                    val run = scope.launch { c.run() }
                    while (run.isActive && !until()) { delay(20); c.poke() }
                    c.close()
                }
                s.close()
                line.up = false
                scope.cancel()
            }
        }
        connections
    }

    @Test fun drivesReachThePhoneWholeAndInOrder() {
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to drive(90_000), "20261220T170000Z-bbbb" to drive(30_000)))
        val store = CourierStore(File(dir, "a"))
        carry(d, store) { store.get("canary-fake01")?.here == 2 }
        val c = store.get("canary-fake01")!!
        assertEquals(listOf("20261221T170000Z-aaaa", "20261220T170000Z-bbbb"), c.drives.map { it.id })
        c.drives.forEach { assertArrayEquals(d.drives[it.id], store.file(c.device, it.id).readBytes()) }
        assertEquals("CANary knows who holds them", setOf("Test"), d.held.values.toSet())
        assertEquals("3VV2B7AX5JM012345", c.vin)
        assertTrue("the check-in and the profile came along", store.checkinText(c.device)!!.contains("0.8.0") && store.hasProfile(c.device, FakeCanary.fnv(d.profile)))
        assertTrue("a clock that was off is set", kotlin.math.abs(d.clock - System.currentTimeMillis() / 1000) < 5)
        // a new start of the app finds everything where it was
        val again = CourierStore(File(dir, "a"))
        assertEquals(c.drives.map { it.copy(told = false) }, again.get("canary-fake01")!!.drives.map { it.copy(told = false) })
    }

    @Test fun goesOnWhereItWasAfterEveryDrop() {
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to drive(120_000)))
        val store = CourierStore(File(dir, "b"))
        var drops = 0
        val n = carry(d, store) { if (d.hangUpAfterPieces == Int.MAX_VALUE && drops < 6) { drops++; d.hangUpAfterPieces = 40 + 45 * drops }; store.get("canary-fake01")?.here == 1 }
        assertTrue("it dropped a few times ($n connections)", n > 3)
        assertArrayEquals(d.drives.values.first(), store.file("canary-fake01", "20261221T170000Z-aaaa").readBytes())
    }

    @Test fun aDamagedCopyIsMadeAgain() {
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to drive(20_000))).apply { damageOnce = true }
        val store = CourierStore(File(dir, "c"))
        carry(d, store) { store.get("canary-fake01")?.here == 1 }
        assertArrayEquals(d.drives.values.first(), store.file("canary-fake01", "20261221T170000Z-aaaa").readBytes())
    }

    @Test fun aDriveIsCopiedWhileItIsRecorded() {
        val bytes = drive(60_000)
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to bytes)).apply { growing = "20261221T170000Z-aaaa"; grown = 25_000 }
        val store = CourierStore(File(dir, "d"))
        // all but the last few KB, which aren't worth a request of their own while it grows
        carry(d, store) { store.have("canary-fake01", "20261221T170000Z-aaaa") > 25_000L - 4096 }
        assertTrue(store.get("canary-fake01")!!.drives.single().recording)
        assertEquals("nothing to deliver before it is over", 0, store.get("canary-fake01")!!.here)
        d.growing = null
        val before = d.asked.count { it == "GET /api/outbox/file" }
        carry(d, store) { store.get("canary-fake01")?.here == 1 }
        assertArrayEquals(bytes, store.file("canary-fake01", "20261221T170000Z-aaaa").readBytes())
        assertTrue("only the rest was fetched", d.asked.count { it == "GET /api/outbox/file" } - before <= 6)
    }

    @Test fun whatAnotherPhoneHoldsIsLeftToIt() {
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to drive(9_000), "20261220T170000Z-bbbb" to drive(9_000))).apply { held["20261221T170000Z-aaaa"] = "Other"; clock = 1_797_800_000L + 3600 }
        val store = CourierStore(File(dir, "e"), clock = { (1_797_800_000L + 3600) * 1000 })
        val scope = CoroutineScope(Dispatchers.IO)
        runBlocking {
            val line = d.Line()
            val s = LinkSession(line, scope, Quiet).also { line.session = it }
            s.signIn(key, null, me)
            val c = Courier(store, s, "Test", clock = { (1_797_800_000L + 3600) * 1000 })
            val run = scope.launch { c.run() }
            withTimeout(10_000) { while (store.get("canary-fake01")?.here != 1) delay(20) }
            delay(200)
            run.cancel()
        }
        scope.cancel()
        assertEquals("20261220T170000Z-bbbb", store.get("canary-fake01")!!.drives.single { it.stage == Stage.HERE }.id)
    }

    @Test fun twoPhonesAtOnceTakeDifferentDrives() {
        val d = FakeCanary(linkedMapOf("20261221T170000Z-aaaa" to drive(9_000), "20261220T170000Z-bbbb" to drive(9_000))).apply { copying["20261221T170000Z-aaaa"] = "Other" }
        val store = CourierStore(File(dir, "e2"))
        carry(d, store) { store.get("canary-fake01")?.here == 1 }
        assertEquals("20261220T170000Z-bbbb", store.get("canary-fake01")!!.drives.single { it.stage == Stage.HERE }.id)
        assertTrue("it says who is asking", d.askedBy.all { it == "Test" })
        d.copying.clear() // the other one went away
        carry(d, store) { store.get("canary-fake01")?.here == 2 }
    }

    // ───────── the conversation ─────────

    @Test fun aLateAnswerIsNeverTakenForAnother() = runBlocking {
        val d = FakeCanary(linkedMapOf())
        val scope = CoroutineScope(Dispatchers.IO)
        val line = d.Line()
        val s = LinkSession(line, scope, Quiet).also { line.session = it }
        assertNotNull((s.signIn(key, null, me) as SignIn.Ok).hello)
        d.lateMs = 1_500
        assertEquals("given up on", 504, s.api("GET", "/api/checkin", quiet = 300).status)
        val next = s.api("GET", "/api/outbox")
        assertEquals(200, next.status)
        assertTrue("the answer is its own", String(next.body).contains("\"drives\""))
        delay(1_600)
        assertTrue(String(s.api("GET", "/api/outbox").body).contains("\"drives\""))
        scope.cancel()
    }

    @Test fun beforeProtocolTwoAMissedAnswerStartsOver() = runBlocking {
        val d = FakeCanary(linkedMapOf(), old = true)
        val scope = CoroutineScope(Dispatchers.IO)
        var broken = 0
        val line = d.Line()
        val s = LinkSession(line, scope, object : LinkHost by Quiet { override fun broken(why: String) { broken++ } }).also { line.session = it }
        assertNull("an older CANary has no protocol 2", (s.signIn(key, null, me) as SignIn.Ok).hello)
        assertEquals(200, s.api("GET", "/api/status").status)
        line.up = true
        val silent = object : LinkPipe { override val pieceSize = 100; override suspend fun write(piece: ByteArray) = true }
        val s2 = LinkSession(silent, scope, object : LinkHost by Quiet { override fun broken(why: String) { broken++ } })
        assertEquals(504, s2.api("GET", "/api/status", quiet = 200).status)
        assertEquals(1, broken)
        scope.cancel()
    }

    @Test fun signsInWithTheCodeWhenTheKeyIsUnknown() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO)
        val d = FakeCanary(linkedMapOf())
        val line = d.Line()
        val s = LinkSession(line, scope, Quiet).also { line.session = it }
        assertTrue(s.signIn(key, "123456", me) is SignIn.Ok)
        scope.cancel()
    }

    /** A CANary before 0.8 sends its 146 KB vehicle profile through the phone in one message. Thrown away as too big, it held up every drive. */
    @Test fun aBigUploadThroughThePhoneArrives() {
        val body = drive(200_000)
        val a = LinkCodec.Assembler()
        var got: Pair<Char, ByteArray>? = null
        LinkCodec.pieces('H', "PUT\nhttps://g.example/api/canary/profile\nkey\napplication/json\n\n".toByteArray() + body, 244).forEach { p -> a.feed(p)?.let { got = it } }
        assertEquals('H', got!!.first)
        assertArrayEquals(body, LinkCodec.httpRequest(got!!.second).body)
    }

    // ───────── to Glovebox ─────────

    private fun filled(name: String, vararg drives: Pair<String, ByteArray>): CourierStore {
        val store = CourierStore(File(dir, name))
        store.listed(Outbox("canary-fake01", "0.8.0", 0, 1, "", "off", false, true, "", false, "", false, true,
            drives.map { (id, b) -> Listed(id, 1_797_800_000, 600, 12.5, b.size * 6L, "ready", "cnz", b.size.toLong(), true, crc(b), "0badcafe", "", 0, false, 100) }))
        drives.forEach { (id, b) -> store.append("canary-fake01", id, 0, b); assertTrue(store.finish("canary-fake01", id)) }
        store.checkin("canary-fake01", "{}", 1_797_800_000)
        store.belongsTo("canary-fake01", 3, "Tiguan", false)
        return store
    }

    @Test fun drivesArriveAndResumeWhereTheServerStopped() = runBlocking {
        val a = drive(2_000_000)
        val b = drive(5_000)
        val store = filled("f", "20261221T170000Z-aaaa" to a, "20261220T170000Z-bbbb" to b)
        val server = FakeServer().apply { got["20261221T170000Z-aaaa"] = a.copyOf(1_000_000) }
        val r = Deliverer(store, server, "Test").run()
        assertEquals(Blocked.NOTHING, r.blocked)
        assertArrayEquals(a, server.got["20261221T170000Z-aaaa"])
        assertArrayEquals(b, server.got["20261220T170000Z-bbbb"])
        assertEquals("the check-in first, then the newest drive", listOf("20261221T170000Z-aaaa", "20261220T170000Z-bbbb"), server.done.toList())
        assertTrue(server.log.first().startsWith("POST /api/canary/checkin?vehicleId=3&via=phone&at=1797800000"))
        assertFalse("no copy stays behind", store.file("canary-fake01", "20261221T170000Z-aaaa").exists())
        assertFalse(Deliverer(store, server, "Test").hasWork(store.get("canary-fake01")!!))
    }

    @Test fun aServerThatTakesLittleAtOnceGetsSmallerPieces() = runBlocking {
        val a = drive(900_000)
        val store = filled("g", "20261221T170000Z-aaaa" to a)
        val server = FakeServer().apply { takesAtMost = 200_000 }
        assertEquals(Blocked.NOTHING, Deliverer(store, server, "Test").run().blocked)
        assertArrayEquals(a, server.got["20261221T170000Z-aaaa"])
    }

    @Test fun nothingIsLostWhileTheServerIsAway() = runBlocking {
        val a = drive(50_000)
        val store = filled("h", "20261221T170000Z-aaaa" to a)
        val server = FakeServer().apply { offline = true }
        assertEquals(Blocked.OFFLINE, Deliverer(store, server, "Test").run().blocked)
        assertEquals(1, store.get("canary-fake01")!!.here)
        server.offline = false
        assertEquals(Blocked.NOTHING, Deliverer(store, server, "Test").run().blocked)
        assertArrayEquals(a, server.got["20261221T170000Z-aaaa"])
    }

    @Test fun saysWhyItIsStuck() = runBlocking {
        fun why(answer: GloveboxServer.Answer, name: String) = runBlocking { Deliverer(filled(name, "20261221T170000Z-aaaa" to drive(900)), FakeServer().apply { refuse = { answer } }, "Test").run().blocked }
        assertEquals(Blocked.SIGNED_OUT, why(GloveboxServer.Answer(401, ""), "i1"))
        assertEquals(Blocked.NOT_ALLOWED, why(GloveboxServer.Answer(403, """{"success":false,"message":"Access Denied"}"""), "i2"))
        assertEquals(Blocked.CANARY_OFF, why(GloveboxServer.Answer(404, """{"ok":false,"error":"CANary is switched off on this server"}"""), "i3"))
        assertEquals(Blocked.NO_CAR, why(GloveboxServer.Answer(404, """{"ok":false,"error":"no such vehicle"}"""), "i4"))
        assertEquals(Blocked.OFFLINE, why(GloveboxServer.Answer(502, "<html>"), "i5"))
        assertEquals("a firewall's no is not the account's", Blocked.OFFLINE, why(GloveboxServer.Answer(403, "<html>Blocked</html>"), "i7"))
        assertEquals("a hotel's Wi-Fi is not Glovebox", Blocked.OFFLINE, why(GloveboxServer.Answer(200, "<html>Welcome</html>"), "i9"))
        assertEquals(Blocked.OFFLINE, why(GloveboxServer.Answer(302, ""), "i10"))
        assertEquals("nor is a proxy that has lost it", Blocked.OFFLINE, why(GloveboxServer.Answer(404, "<html>nginx</html>"), "i11"))
        filled("i8", "20261221T170000Z-aaaa" to drive(900)).let { s ->
            Deliverer(s, FakeServer().apply { refuse = { GloveboxServer.Answer(200, "OK") } }, "Test").run()
            assertFalse("only Glovebox's own answer counts as delivered", s.get("canary-fake01")!!.checkinDelivered)
            assertEquals(1, s.get("canary-fake01")!!.here)
        }
        val noCar = filled("i6").also { it.belongsTo("canary-fake01", 0, "", false) }
        assertEquals(Blocked.NO_CAR, Deliverer(noCar, FakeServer(), "Test").run().blocked)
    }

    @Test fun oneThatDoesNotUnpackIsCollectedAgain() = runBlocking {
        val store = filled("j", "20261221T170000Z-aaaa" to drive(5_000))
        val server = FakeServer().apply { refuse = { if (it.contains("/chunk")) GloveboxServer.Answer(422, """{"ok":false}""") else null } }
        Deliverer(store, server, "Test").run()
        store.get("canary-fake01")!!.drives.single().let { assertEquals(Stage.COLLECTING, it.stage); assertEquals(0L, it.have) }
    }

    @Test fun whatTheServerHasAlreadyIsNotCollected() {
        val store = CourierStore(File(dir, "k"))
        store.listed(Outbox("canary-fake01", "0.8.0", 0, 1, "", "off", false, true, "", false, "", false, true,
            listOf("20261221T170000Z-aaaa", "20261220T170000Z-bbbb").map { Listed(it, 1, 1, 1.0, 10, "ready", "cnz", 10, true, "00000000", "", "", 0, false, 100) }))
        store.serverHas("canary-fake01", setOf("20261220T170000Z-bbbb"))
        assertEquals(listOf(Stage.COLLECTING, Stage.DELIVERED), store.get("canary-fake01")!!.drives.map { it.stage })
    }

    // ───────── one phone at a time ─────────

    @Test fun anotherPhoneHasItUntilThisOneTakesOver() = runBlocking {
        val d = FakeCanary(linkedMapOf()).apply { firmware = "0.10.0"; onePhone = true; seat = "iPhone 3c4d" }
        val scope = CoroutineScope(Dispatchers.IO)
        fun line() = d.Line().let { l -> LinkSession(l, scope, Quiet).also { l.session = it } }
        val r = line().signIn(key, null, me)
        assertEquals(SignIn.Taken("canary-fake01", "Fake", Seat("iPhone 3c4d", true, 120)), r)
        assertEquals("nothing was asked of it", 0, d.asked.count { it.contains("outbox") })
        val s = line()
        val taken = s.signIn(key, null, me, take = true)
        assertTrue("its owner wants it here", (taken as SignIn.Ok).hello!!.onePhone)
        assertEquals("Test", d.seat)
        s.leave()
        assertNull("the next one need not wait", d.seat)
        scope.cancel()
    }

    @Test fun aPhoneIsCalledWhatItIs() {
        assertEquals("Pixel 9", LinkCodec.shownPhone(LinkCodec.phoneName("Pixel 9", key)))
        assertEquals("iPhone", LinkCodec.shownPhone("iPhone 3c4"))
        assertEquals("another phone", LinkCodec.shownPhone(""))
    }

    // ───────── to the car it was made in ─────────

    private val tiguan = "3VV2B7AX5JM012345"
    private val bmw = "WBA4B3C57GG000001"

    /** Two drives on the phone from a CANary since 0.10 that was moved in between: each says its car. */
    private fun moved(name: String, vararg vins: String): CourierStore {
        val store = CourierStore(File(dir, name))
        val drives = vins.mapIndexed { i, v -> Triple("2026122${9 - i}T170000Z-aaa$i", drive(5_000), v) }
        store.listed(Outbox("canary-fake01", "0.10.0", 0, 1, vins.first().takeIf { it.length == 17 }.orEmpty(), "off", false, true, "", false, "", false, true,
            drives.map { (id, b, v) -> Listed(id, 1_797_800_000, 600, 12.5, b.size * 6L, "ready", "cnz", b.size.toLong(), true, crc(b), "0badcafe", "", 0, false, 100, "", if (v == "?") "" else v, v == "?") }))
        drives.forEach { (id, b, _) -> store.append("canary-fake01", id, 0, b); assertTrue(store.finish("canary-fake01", id)) }
        store.checkin("canary-fake01", "{}", 1_797_800_000)
        return store
    }

    @Test fun theServerSaysWhichCar() = runBlocking {
        val store = moved("m1", bmw, tiguan, "", "?")
        val news = ArrayList<CarNews>()
        val server = FakeServer().apply {
            byVin = true
            checkin = """"how":"vin","vehicle_id":2,"vehicle":"2016 BMW 435i","moved_from":{"vehicle_id":1,"vehicle":"2018 VW Tiguan"}"""
            cars[bmw] = """"vehicle_id":2,"vehicle":"2016 BMW 435i""""
            cars[tiguan] = """"vehicle_id":1,"vehicle":"2018 VW Tiguan""""
        }
        val r = Deliverer(store, server, "Pixel 9 a1b", news = { news += it }).run()
        assertEquals("no car is needed before it goes", Blocked.NOTHING, r.blocked)
        assertTrue(server.log.contains("GET /api/canary/hello"))
        assertTrue("the phone says which one it is", server.log.filter { it.contains("checkin") || it.contains("trips") }.all { it.contains("phone=Pixel+9+a1b") })
        val asked = server.log.filter { it.contains("/status") }.map { it.substringAfter("vin=").substringBefore('&') }
        assertEquals("each drive with its own car, or that it isn't known", listOf(bmw, tiguan, "-", "%3F"), asked)
        val c = store.get("canary-fake01")!!
        assertEquals(2, c.vehicleId)
        assertEquals("2016 BMW 435i", c.vehicleName)
        assertEquals(listOf("2016 BMW 435i", "2018 VW Tiguan"), c.drives.take(2).map { it.wentTo })
        assertEquals("its person hears of the move, once", listOf<CarNews>(CarNews.Moved("canary-fake01", "2018 VW Tiguan", "2016 BMW 435i")), news)
        assertEquals("and it is still so after a restart", "2018 VW Tiguan", CourierStore(File(dir, "m1")).get("canary-fake01")!!.drives[1].wentTo)
    }

    @Test fun aCarThatIsNotInTheGarageIsAskedAbout() = runBlocking {
        val store = moved("m2", bmw)
        val news = ArrayList<CarNews>()
        val server = FakeServer().apply { byVin = true; checkin = """"how":"new","new_car":{"id":4,"vin":"$bmw","name":"2016 BMW 435i"}"""; cars[bmw] = """"new_car":{"id":4,"name":"2016 BMW 435i"}""" }
        fun round() = runBlocking { Deliverer(store, server, "Test", news = { news += it }).run().blocked }
        assertEquals(Blocked.NOTHING, round())
        val c = store.get("canary-fake01")!!
        assertEquals(0 to 4, c.vehicleId to c.newCar)
        assertEquals("its drive is kept there", Stage.DELIVERED, c.drives.single().stage)
        assertEquals(listOf<CarNews>(CarNews.NewCar("canary-fake01", 4, "2016 BMW 435i")), news)
        store.checkin("canary-fake01", "{}", 1_797_800_100)
        assertEquals(Blocked.NOTHING, round())
        assertEquals("said once, not with every check-in", 1, news.size)
    }

    @Test fun oneThatAnotherPhoneIsSendingWaitsAlone() = runBlocking {
        var now = 1_797_900_000_000L
        val store = moved("m3", tiguan, tiguan).also { it.belongsTo("canary-fake01", 1, "Tiguan", false) }
        val (first, second) = store.get("canary-fake01")!!.drives.map { it.id }
        val server = FakeServer().apply { refuse = { if (it.contains(first)) GloveboxServer.Answer(409, """{"ok":false,"code":"busy","by":"iPhone 3c4","retry_s":74,"received":2048}""") else null } }
        fun round() = runBlocking { Deliverer(store, server, "Test", clock = { now }).run().blocked }
        now = System.currentTimeMillis()
        assertEquals(Blocked.NOTHING, round())
        assertEquals("the other one arrived", setOf(second), server.done.toSet())
        store.get("canary-fake01")!!.drives.first { it.id == first }.let {
            assertEquals(Stage.HERE, it.stage)
            assertEquals("Being sent by iPhone", it.error)
            assertEquals("no failed try", 0, it.tries)
            assertTrue("again in 74 s", it.retryAt - System.currentTimeMillis() in 70_000L..75_000L)
        }
        assertFalse("nothing to do until then", Deliverer(store, server, "Test", clock = { now }).hasWork(store.get("canary-fake01")!!))
        now += 80_000
        server.refuse = { if (it.contains("$first/status")) GloveboxServer.Answer(200, """{"ok":true,"received":5000,"complete":true}""") else null }
        assertEquals(Blocked.NOTHING, round())
        assertEquals("the other phone brought it", 0, store.get("canary-fake01")!!.here)
    }

    @Test fun aDriveInSomeoneElsesCarHoldsNothingUp() = runBlocking {
        val store = moved("m4", bmw, tiguan)
        val server = FakeServer().apply {
            byVin = true
            refuse = { if (it.contains(bmw) || it.contains("checkin")) GloveboxServer.Answer(403, """{"ok":false,"code":"not_yours","vehicle":"2016 BMW 435i"}""") else null }
            cars[tiguan] = """"vehicle_id":1,"vehicle":"2018 VW Tiguan""""
        }
        assertEquals(Blocked.NOTHING, Deliverer(store, server, "Test").run().blocked)
        val c = store.get("canary-fake01")!!
        assertEquals("not_yours", c.how)
        assertTrue("the check-in isn't tried for ever", c.checkinDelivered)
        assertEquals(listOf(Stage.HERE, Stage.DELIVERED), c.drives.map { it.stage })
        assertTrue(c.drives[0].error.contains("2016 BMW 435i") && c.drives[0].error.contains("isn't shared with you"))
    }

    @Test fun anotherVinForgetsWhatWasPicked() {
        val store = moved("m5", tiguan).also { it.belongsTo("canary-fake01", 1, "Tiguan", picked = true) }
        fun box(vin: String, unsure: Boolean) = Outbox("canary-fake01", "0.10.0", 0, 1, vin, "off", false, true, "", false, "", false, true, emptyList(), unsure = unsure)
        store.listed(box("", true)).let { assertTrue(it.unsure); assertEquals("until it has read one, the last car stays", 1, it.vehicleId); assertEquals(tiguan, it.vin) }
        store.listed(box(tiguan, false)).let { assertFalse(it.unsure); assertTrue("the same car: what was picked stands", it.picked) }
        store.listed(box(bmw, false)).let { assertEquals(0, it.vehicleId); assertFalse(it.picked); assertEquals(bmw, it.vin) }
    }

    @Test fun anOlderServerStillGetsTheCarFromThePhone() = runBlocking {
        val store = moved("m6", bmw)
        assertEquals("it has to know", Blocked.NO_CAR, Deliverer(store, FakeServer(), "Test").run().blocked)
        store.belongsTo("canary-fake01", 2, "BMW", picked = false)
        val server = FakeServer()
        assertEquals(Blocked.NOTHING, Deliverer(store, server, "Test").run().blocked)
        assertTrue(server.log.filter { it.contains("canary/") && !it.contains("profile") }.all { it.contains("vehicleId=2") })
        assertEquals("nothing is claimed about the server's mind", "", store.get("canary-fake01")!!.how)
    }

    // ───────── which car, and the record ─────────

    @Test fun aVinFindsItsCarOnlyWhenItIsCertain() {
        val tiguan = VinGuess.Car(1, 2018, "Volkswagen")
        val bmw = VinGuess.Car(2, 2016, "BMW")
        assertEquals(tiguan, VinGuess.match("3VV2B7AX5JM012345", listOf(tiguan, bmw)))
        assertEquals(bmw, VinGuess.match("WBA4B3C50GG012345", listOf(tiguan, bmw)))
        assertNull("another make", VinGuess.match("1HGCM82633A004352", listOf(tiguan, bmw)))
        assertNull("two of the same", VinGuess.match("3VV2B7AX5JM012345", listOf(tiguan, tiguan.copy(id = 3))))
        assertEquals("the right year of two", 4, VinGuess.match("3VV2B7AX5JM012345", listOf(tiguan.copy(id = 4), VinGuess.Car(5, 2021, "VW")))!!.id)
        assertNull("the wrong year", VinGuess.match("3VV2B7AX5JM012345", listOf(VinGuess.Car(5, 2021, "VW"))))
        assertNull(VinGuess.match("", listOf(tiguan)))
    }

    @Test fun canarysRecordGetsThePhonesTime() {
        val now = 1_797_800_000_000L
        val (lines, next, total) = DeviceTrace.parse("# from=0 next=138 total=400 boot=1 now=+90000 wall=0 on=1\n+80000 ble slot=0 mtu=247\n+89999 link rx 4 GET\n", now)!!
        assertEquals(listOf("2026-12-20T17:19:50.000Z ble slot=0 mtu=247".substring(24), "x link rx 4 GET".substring(1)), lines.map { it.substring(24) })
        assertEquals(now - 10_000, java.time.Instant.parse(lines[0].take(24)).toEpochMilli())
        assertEquals(138L, next)
        assertEquals(400L, total)
        assertNull(DeviceTrace.parse("{\"ok\":false}", now))
    }

    @Test fun nothingSecretIsWrittenDown() {
        Trace.secrets = listOf("glovebox.example.com", "s3cr3tt0k3n")
        val s = Trace.clean("POST https://glovebox.example.com/x?apiKey=abc123&vin=3VV2B7AX5JM012345 \"api_key\":\"zzz\" s3cr3tt0k3n sam@example.org\n34:85:18:AB:CD:EF")
        listOf("glovebox.example.com", "abc123", "JM012345", "zzz", "s3cr3tt0k3n", "sam@", "34:85:18", "\n").forEach { assertFalse("$it in $s", s.contains(it)) }
        assertTrue(s.contains("3VV2B7AX5JM……".dropLast(2).take(11)))
        Trace.names = listOf("max", "home")
        assertEquals("<account> took a maximum of 5 home drives; signed in as <account>.", Trace.clean("Max took a maximum of 5 home drives; signed in as max."))
        Trace.secrets = emptyList()
        Trace.names = emptyList()
    }

    // ───────── what the checks say ─────────

    @Test fun theChecksNameTheOneThingInTheWay() {
        val good = Facts(link = LinkState.Ready("d", "CANary", "0.8.1", true), firmware = "0.8.1", seenAgoS = 0, carName = "2018 VW Tiguan", serverMs = 40, canaryOn = true, inGlovebox = 14, heardAgoS = 60)
        assertNull(Checkup.problem(good))
        assertTrue(Checkup.run(good).all { it.verdict == Verdict.GOOD })
        fun fix(f: Facts) = Checkup.problem(f)?.fix
        assertEquals(Fix.PERMISSION, fix(good.copy(permission = false)))
        assertEquals(Fix.BLUETOOTH, fix(good.copy(bluetooth = false)))
        assertEquals(Fix.PAIR, fix(good.copy(paired = false)))
        assertEquals(Fix.CODE, fix(good.copy(link = LinkState.Refused("It wants its code", true))))
        assertEquals(Fix.CHOOSE_CAR, fix(good.copy(carName = "")))
        assertEquals(Fix.ENABLE, fix(good.copy(canaryOn = false, canEnable = true)))
        assertEquals(Fix.SIGN_IN, fix(good.copy(signedIn = false)))
        assertEquals(Fix.UPDATE, fix(good.copy(firmware = "0.7.0")))
        assertEquals("parked is not a problem", null, fix(good.copy(link = LinkState.Off, ended = "asleep", seenAgoS = 7200)))
        assertEquals("nor is a copy under way", null, fix(good.copy(copying = Collecting("x", 10, 100), onCanary = 3)))
        assertEquals("offline with drives on the phone", Verdict.WARN, Checkup.problem(good.copy(online = false, onPhone = 2, delivery = Delivery(blocked = Blocked.OFFLINE)))!!.verdict)
        val loop = good.copy(link = LinkState.Connecting, restarts = 3, ended = "CANary restarted", seenAgoS = 240, onCanary = 18)
        assertEquals("four starts in a minute are not \"looking for it\"", Verdict.BAD, Checkup.problem(loop)!!.verdict)
        assertEquals(Fix.UPDATE, fix(good.copy(restarts = 3)))
        assertEquals("the firmware known to do it", Fix.UPDATE, fix(good.copy(firmware = "0.8.0")))
        assertEquals("All is well, from the car to Glovebox.", Checkup.allWell(good))
        val looking = loop.copy(restarts = 0, ended = "")
        assertNull(Checkup.problem(looking))
        assertFalse("18 drives waiting and nothing moving isn't \"on its way\"", Checkup.allWell(looking).contains("All is well"))
        assertTrue(Checkup.allWell(good.copy(copying = Collecting("x", 10, 100), onCanary = 3)).contains("on its way"))
    }

    @Test fun theChecksKnowWhereCanaryIs() {
        val good = Facts(link = LinkState.Ready("d", "CANary", "0.10.0", true), firmware = "0.10.0", seenAgoS = 0, carName = "2018 VW Tiguan", byVin = true, carHow = "vin", serverMs = 40, canaryOn = true, inGlovebox = 14, heardAgoS = 60)
        assertNull(Checkup.problem(good))
        fun problem(f: Facts) = Checkup.problem(f)
        // another phone has it: nothing is wrong, and nothing is this phone's to do
        val else_ = good.copy(link = LinkState.Elsewhere("d", "CANary", "iPhone 3c4", 120), elsewhere = "Sarah", onCanary = 2, seenAgoS = 600)
        assertNull(problem(else_))
        assertEquals("All is well. Sarah has CANary for this drive.", Checkup.allWell(else_))
        assertEquals(Fix.TAKE, Checkup.run(else_).first { it.title == "CANary" }.fix)
        assertTrue(Checkup.run(else_).none { it.text.contains("Copied the next time") })
        // which car
        assertEquals(Fix.ADD_CAR, problem(good.copy(carName = "", newCar = "2016 BMW 435i", carHow = "new"))?.fix)
        assertTrue(problem(good.copy(carName = "", newCar = "2016 BMW 435i", carHow = "new"))!!.text.contains("2016 BMW 435i"))
        assertNull("the server hasn't heard yet: it will say", problem(good.copy(carName = "", carHow = "", heard = false)))
        assertEquals(Fix.CHOOSE_CAR, problem(good.copy(carName = "", carHow = "unknown"))?.fix)
        assertEquals("moved, and this car says no VIN", Fix.CHOOSE_CAR, problem(good.copy(unsure = true, carHow = "unsure"))?.fix)
        assertTrue(problem(good.copy(carName = "", carHow = "not_yours"))!!.text.contains("someone else"))
        assertTrue(problem(good.copy(carName = "", carHow = "not_mine"))!!.text.contains("not yours"))
    }

    @Test fun thePhoneGoesWithTheCarItIsIn() {
        fun car(id: Int, name: String, vin: String) = GVehicle(id = id, year = 0, make = name, model = "", plate = "", image = null, odometer = 0, odometerUnit = "mi", usesHours = false, canEdit = true, canary = true, due = emptyList(), notes = emptyList(), documents = emptyList(), vin = vin)
        val garage = GarageData(vehicles = listOf(car(1, "Tiguan", tiguan), car(2, "BMW", bmw)), canaryPhones = mapOf("iPhone 3c4" to "Sarah"))
        val s = SettingsSnapshot(canaries = listOf(PairedCanary("AA", "CANary", "canary-1"), PairedCanary("BB", "CANary", "canary-2")), canaryMac = "BB")
        val carried = listOf(Carried("canary-1", vehicleId = 1), Carried("canary-2", vehicleId = 2), Carried("canary-3", newCar = 5, newCarName = "2020 Kia Soul"))
        fun now(link: LinkState, s2: SettingsSnapshot = s, live: Status = Status()) = CarNow.of(s2, garage, carried, link, live)
        assertEquals(CarNow(1, "Tiguan", true), now(LinkState.Ready("canary-1", "CANary")))
        assertEquals("riding along while her phone has it", CarNow(1, "Tiguan", true), now(LinkState.Elsewhere("canary-1", "CANary", "iPhone 3c4")))
        assertEquals("parked: the one it was with last", CarNow(2, "BMW", false), now(LinkState.Off))
        assertEquals(CarNow(0, "2020 Kia Soul", true), now(LinkState.Ready("canary-3", "CANary")))
        val dongle = SettingsSnapshot(vehicleId = 2, vehicleName = "BMW", dongleMac = "CC")
        assertEquals(CarNow(2, "BMW", true), now(LinkState.Off, dongle, Status(phase = TripPhase.ACTIVE)))
        assertEquals("a dongle in one car, CANary in the other", CarNow(2, "BMW", true), now(LinkState.Off, dongle.copy(canaries = s.canaries, canaryMac = "AA"), Status(phase = TripPhase.ACTIVE)))
        assertEquals(CarNow(1, "Tiguan", true), now(LinkState.Ready("canary-1", "CANary"), dongle.copy(canaries = s.canaries, canaryMac = "AA")))
        // whose odometer a dongle reads
        assertEquals(2, garage.carOf("", 2))
        assertEquals(1, garage.carOf(tiguan, 2))
        assertEquals("a car nobody has", -1, garage.carOf("1HGCM82633A004352", 2))
        assertEquals("away since, and it says nothing", -1, garage.carOf("?", 2))
        assertEquals("a server that knows no VINs", 2, GarageData(vehicles = listOf(car(2, "BMW", ""))).carOf(bmw, 2))
        assertEquals("Sarah", garage.phoneWithCanary("iPhone 3c4"))
        assertEquals("Another phone (Pixel 9)", garage.phoneWithCanary("Pixel 9 a1b"))
    }

    @Test fun startsInARowAreCounted() {
        fun c(vararg s: Pair<Int, Long>) = Carried("canary-1", starts = s.toList())
        // Adam's Tiguan with 0.8.0, 2026-12-22: starts 33 to 36 within a minute
        val loop = c(33 to 1_000_000L, 34 to 1_010_000L, 35 to 1_018_000L, 36 to 1_054_000L)
        assertEquals(3, loop.restarts(1_060_000, 1_800_000))
        assertEquals("long ago", 0, loop.restarts(1_054_000 + 1_800_001, 1_800_000))
        assertEquals("one the phone never met counts too", 4, c(33 to 1_000_000L, 37 to 1_100_000L).restarts(1_100_000, 1_800_000))
        assertEquals("a start for every drive is no row", 0, c(10 to 0L, 11 to 1_200_000L, 12 to 2_400_000L, 13 to 3_600_000L).restarts(3_600_000, 1_800_000))
        assertEquals(1, c(10 to 0L, 11 to 1_200_000L, 12 to 1_210_000L).restarts(1_210_000, 1_800_000))
        assertEquals(0, c().restarts(1, 1_800_000))
        val root = java.nio.file.Files.createTempDirectory("starts").toFile()
        var now = 1_000_000L
        val store = CourierStore(root) { now }
        for ((boot, up) in listOf(33 to 6L, 34 to 5L, 34 to 7L, 35 to 6L, 36 to 5L)) { store.started("canary-1", boot, up); now += 10_000 }
        assertEquals(listOf(33, 34, 35, 36), CourierStore(root) { now }.get("canary-1")!!.starts.map { it.first })
        assertEquals(3, CourierStore(root) { now }.get("canary-1")!!.restarts(now, 1_800_000))
        store.started("canary-1", 2, 1)
        assertEquals("another count: it was reset", 0, store.get("canary-1")!!.restarts(now, 1_800_000))
        root.deleteRecursively()
    }

    @Test fun aDongleIsCheckedStepByStepToo() {
        val d = DongleFacts("Veepeak", "connected", driving = true, seenAgoS = 0, ms = 70, checks = true)
        val f = Facts(paired = false, dongle = d, carName = "2016 BMW 435i", serverMs = 40, canaryOn = true, seenAgoS = null)
        assertNull(Checkup.problem(f))
        assertTrue(Checkup.run(f).all { it.verdict == Verdict.GOOD })
        assertEquals("All is well, from the dongle to Glovebox.", Checkup.allWell(f))
        fun problem(x: DongleFacts, g: Facts = f) = Checkup.problem(g.copy(dongle = x))
        assertEquals(Fix.CONNECT, problem(d.copy(state = "error", said = "No answer"))?.fix)
        assertEquals("nothing read yet", Fix.CONNECT, problem(d.copy(state = "off", seenAgoS = null))?.fix)
        assertNull("parked is fine", problem(d.copy(state = "off", driving = false, seenAgoS = 40_000)))
        assertEquals("Its speed", problem(d.copy(ms = 400))?.title)
        assertEquals(Fix.RETRY, problem(d.copy(waiting = 2, sendError = "The server can't be reached."))?.fix)
        assertEquals(Fix.CHOOSE_CAR, problem(d, f.copy(carName = ""))?.fix)
        assertEquals("the iPhone without its automation", Fix.AUTOMATE, Checkup.run(f.copy(dongle = d.copy(automated = false))).last().fix)
        assertEquals("a CANary device goes first", "CANary", Checkup.run(f.copy(paired = true))[1].title)
        assertEquals("nothing at all", Fix.PAIR, Checkup.problem(Facts(paired = false))?.fix)
    }
}
