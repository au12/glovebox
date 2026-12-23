package com.au12.glovebox.canary

import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What carries the link's pieces: Bluetooth on a phone, a socket in the tests. */
interface LinkPipe {
    /** The most bytes one piece can have. */
    val pieceSize: Int
    /** Sends one piece and returns once the other side has it. False: the connection is gone. */
    suspend fun write(piece: ByteArray): Boolean
}

/** What a link needs from the app around it. */
interface LinkHost {
    /** Makes an upload for a CANary from before 0.8, which sends through the phone. The answer is a 'h' payload. */
    suspend fun relay(request: LinkCodec.HttpRequest): ByteArray
    /** Findings that just turned critical, a JSON array. */
    fun critical(json: String)
    /** Something changed on the device: a drive is ready, the car went off, it is about to sleep. */
    fun event(event: JSONObject)
    /** The device turned the phone away in the middle of things (it was told to forget its phones). */
    fun signedOut(reason: String)
    /** The two are out of step or the other side has gone quiet: this connection is no use any more. */
    fun broken(why: String)
}

/** What a CANary said about itself when the phone said hello (0.8 and later). */
data class Hello(val device: String, val name: String, val firmware: String, val boot: Int, val uptimeS: Long, val debug: Boolean,
    /** It lets one phone have it at a time (0.10) and this one is it; it wants to hear when the phone leaves on purpose. */
    val onePhone: Boolean = false)

/** The phone that has CANary, when this one doesn't: its name towards CANary, whether it is connected right now, and when to ask again. */
data class Seat(val by: String, val here: Boolean, val waitS: Int) {
    companion object {
        fun of(o: JSONObject?): Seat? = o?.takeIf { it.has("yours") && !it.optBoolean("yours") }?.let { Seat(it.optString("phone"), it.optBoolean("here"), it.optInt("wait_s", 120).coerceIn(5, 600)) }
    }
}

sealed interface SignIn {
    /** [hello] is null for a CANary from before 0.8: the old way of working. */
    data class Ok(val deviceId: String, val name: String, val hello: Hello?) : SignIn
    /** The device said no; its code is what helps. [reason] is in the device's words. */
    data class Refused(val reason: String) : SignIn
    /** The device knows this phone, but another one has it for this drive. The thing to do is hang up. */
    data class Taken(val deviceId: String, val name: String, val seat: Seat) : SignIn
    data object NoAnswer : SignIn
}

/**
 * One signed-in conversation with a CANary over any [LinkPipe] (au12/CANary `docs/phone-link.md`).
 *
 * With CANary 0.8 every request has a number and the answer carries it, so an answer that comes late is
 * recognised as late. Before 0.8 there is no number: one request at a time, and when an answer doesn't come the
 * connection is started over, because the next thing to arrive could be the answer to the wrong question.
 *
 * Waiting is measured in silence, not in total time: an answer that is still coming in, however slowly, is
 * never given up on.
 *
 * Plain Kotlin, no Android. The same in the iPhone app (`LinkSession.swift`); change both together.
 */
class LinkSession(private val pipe: LinkPipe, private val scope: CoroutineScope, private val host: LinkHost) {

    companion object {
        /** How long the device may be silent before a request is given up on. */
        const val QUIET_MS = 20_000L
        /** The first message also makes the phone and CANary pair, which the person may have to agree to. */
        const val FIRST_MS = 75_000L
        private const val IN_FLIGHT = 4
        private fun error(status: Int, text: String) = LinkCodec.ApiReply(status, "application/json", JSONObject().put("ok", false).put("error", text).toString().toByteArray())
    }

    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val assembler = LinkCodec.Assembler()
    private val sending = Mutex()
    private val oneAtATime = Mutex()
    private val places = Semaphore(IN_FLIGHT)
    private val numbers = AtomicInteger()
    private val asked = ConcurrentHashMap<Int, CompletableDeferred<LinkCodec.ApiReply>>()
    @Volatile private var askedOldWay: CompletableDeferred<LinkCodec.ApiReply>? = null
    @Volatile private var askedToPair: CompletableDeferred<LinkCodec.PairReply>? = null
    @Volatile private var heardAt = 0L
    @Volatile private var closed = false
    @Volatile private var silences = 0

    /** The device's answer to the phone's hello; null before that, and for a CANary from before 0.8. */
    @Volatile var hello: Hello? = null
        private set
    @Volatile var received = 0L
        private set
    @Volatile var sent = 0L
        private set

    init {
        scope.launch { read() }
    }

    /** A piece arrived. Safe to call from any thread. */
    fun feed(piece: ByteArray) {
        heardAt = System.currentTimeMillis()
        received += piece.size
        incoming.trySend(piece)
    }

    fun close() {
        if (closed) return
        closed = true
        incoming.close()
        askedToPair?.complete(LinkCodec.PairReply(false, "", "", ""))
        askedOldWay?.complete(error(503, "CANary disconnected"))
        asked.values.forEach { it.complete(error(503, "CANary disconnected")) }
        asked.clear()
    }

    // ───────── signing in ─────────

    /**
     * Signs in with this phone's [key]; a device that doesn't know it yet gets the [code], if there is one, and
     * then is asked whether it takes a first phone without one. Then says hello, which is how the two find out
     * what the other can do. [me] is what the device shows for this phone. [take]: its owner wants CANary on this
     * phone although another one has it.
     */
    suspend fun signIn(key: String, code: String?, me: JSONObject, take: Boolean = false): SignIn {
        var reply = pair("key", LinkCodec.signIn(key), FIRST_MS) ?: return SignIn.NoAnswer
        if (!reply.ok && code != null) reply = pair("code", LinkCodec.pairWithCode(code, key), QUIET_MS) ?: return SignIn.NoAnswer
        if (!reply.ok) {
            val first = pair("setup", LinkCodec.pairSetup(key), QUIET_MS) ?: return SignIn.NoAnswer
            if (first.ok || code == null) reply = first
        }
        if (!reply.ok) return SignIn.Refused(reply.reason)
        val r = api("POST", "/api/link/hello", null, (if (take) JSONObject(me.toString()).put("take", true) else me).toString())
        val o = if (r.status == 200) runCatching { JSONObject(String(r.body, Charsets.UTF_8)) }.getOrNull() else null
        if (o != null && o.optInt("v") >= 2) {
            Seat.of(o.optJSONObject("seat"))?.let { seat ->
                Trace.log("link") { "signed in to ${reply.deviceId}, but ${seat.by} has it (${if (seat.here) "here" else "gone a moment ago"}); again in ${seat.waitS} s" }
                return SignIn.Taken(reply.deviceId, reply.name, seat)
            }
            hello = Hello(o.optString("device"), o.optString("name"), o.optString("fw"), o.optInt("boot"), o.optLong("uptime_s"), o.optBoolean("debug"), o.has("seat"))
        } else if (r.status == 503 || r.status == 504) {
            return SignIn.NoAnswer
        }
        Trace.log("link") { "signed in to ${reply.deviceId} ${hello?.let { "CANary ${it.firmware}, protocol 2, up ${it.uptimeS} s, start ${it.boot}" } ?: "(before 0.8: uploads go through the phone)"}" }
        return SignIn.Ok(reply.deviceId, reply.name, hello)
    }

    /** Says goodbye, so that the next phone need not wait whether this one comes back. Only when the phone leaves on purpose. */
    suspend fun leave() { if (hello?.onePhone == true) api("POST", "/api/link/leave", quiet = 1_500) }

    private suspend fun pair(how: String, payload: ByteArray, quiet: Long): LinkCodec.PairReply? {
        val wait = CompletableDeferred<LinkCodec.PairReply>()
        askedToPair = wait
        val r = if (send('P', payload)) await(wait, quiet) else null
        askedToPair = null
        Trace.log("link") { "sign-in with $how: ${r?.let { if (it.ok) "ok" else it.reason.ifBlank { "disconnected" } } ?: "no answer"}" }
        return r?.takeUnless { closed }
    }

    // ───────── the device's API ─────────

    /** Asks the device for something. Always answers: 503 when it isn't connected, 504 when it stayed silent. */
    suspend fun api(method: String, path: String, query: String? = null, body: String? = null, quiet: Long = QUIET_MS): LinkCodec.ApiReply {
        if (closed) return error(503, "CANary isn't connected")
        val started = System.currentTimeMillis()
        val reply = if (hello != null) places.withPermit { numbered(method, path, query, body, quiet) } else oneAtATime.withLock { oldWay(method, path, query, body, quiet) }
        if (path != "/api/trace") Trace.log("link") {
            "$method $path${query?.let { "?$it" }.orEmpty()} -> ${reply.status} ${reply.body.size} B in ${System.currentTimeMillis() - started} ms"
        }
        return reply
    }

    private suspend fun numbered(method: String, path: String, query: String?, body: String?, quiet: Long): LinkCodec.ApiReply {
        val id = numbers.incrementAndGet()
        val wait = CompletableDeferred<LinkCodec.ApiReply>()
        asked[id] = wait
        try {
            if (closed || !send('Q', LinkCodec.numberedRequest(id, method, path, query, body))) return error(503, "CANary disconnected")
            await(wait, quiet)?.let { silences = 0; return it }
            Trace.log("link") { "no answer to $id $method $path for ${quiet / 1000} s" }
            // twice in a row with nothing at all coming in: the connection is there in name only
            if (++silences >= 2) host.broken("CANary stopped answering")
            return error(504, "CANary didn't answer in time")
        } finally {
            asked.remove(id)
        }
    }

    private suspend fun oldWay(method: String, path: String, query: String?, body: String?, quiet: Long): LinkCodec.ApiReply {
        if (closed) return error(503, "CANary disconnected")
        val wait = CompletableDeferred<LinkCodec.ApiReply>()
        askedOldWay = wait
        try {
            if (!send('A', LinkCodec.apiRequest(method, path, query, body))) return error(503, "CANary disconnected")
            await(wait, quiet)?.let { return it }
            host.broken("no answer to $path")
            return error(504, "CANary didn't answer in time")
        } finally {
            askedOldWay = null
        }
    }

    /** Waits while the other side keeps sending; null after [quiet] ms of silence. */
    private suspend fun <T> await(wait: CompletableDeferred<T>, quiet: Long): T? {
        val started = System.currentTimeMillis()
        while (true) {
            val left = maxOf(started, heardAt) + quiet - System.currentTimeMillis()
            if (left > 0) {
                withTimeoutOrNull(left) { wait.await() }?.let { return it }
                if (wait.isCompleted) return wait.await()
                continue
            }
            // The phone may have been asleep, with the answer about to be handed over now that it is awake again.
            val before = heardAt
            withTimeoutOrNull(700) { wait.await() }?.let { return it }
            if (wait.isCompleted) return wait.await()
            if (heardAt == before) return null
        }
    }

    // ───────── the bytes ─────────

    private suspend fun send(kind: Char, payload: ByteArray): Boolean = sending.withLock {
        for (piece in LinkCodec.pieces(kind, payload, pipe.pieceSize)) {
            if (closed || !pipe.write(piece)) return false
            sent += piece.size
        }
        true
    }

    private suspend fun read() {
        for (piece in incoming) {
            val (kind, payload) = assembler.feed(piece) ?: continue
            when (kind) {
                'p' -> {
                    val r = LinkCodec.pairReply(payload)
                    val w = askedToPair
                    if (w != null) w.complete(r) else if (!r.ok) host.signedOut(r.reason)
                }
                'q' -> {
                    val (id, r) = LinkCodec.numberedReply(payload)
                    asked[id]?.complete(r) ?: Trace.log("link") { "a late answer to $id was let go (${r.status}, ${r.body.size} B)" }
                }
                'a' -> askedOldWay?.complete(LinkCodec.apiReply(payload)) ?: Trace.log("link") { "an answer nobody asked for was let go" }
                'H' -> scope.launch {
                    val answer = host.relay(LinkCodec.httpRequest(payload))
                    if (!closed) send('h', answer)
                }
                'N' -> host.critical(String(payload, Charsets.UTF_8))
                'E' -> runCatching { JSONObject(String(payload, Charsets.UTF_8)) }.getOrNull()?.let { e ->
                    Trace.log("link") { "event $e" }
                    host.event(e)
                }
                else -> Trace.log("link") { "a message of an unknown kind was let go (${kind.code}, ${payload.size} B)" }
            }
        }
    }
}
