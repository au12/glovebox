package com.au12.glovebox.canary

import java.io.ByteArrayOutputStream
import java.net.URL

/**
 * The CANary phone link's bytes (au12/CANary `docs/phone-link.md`, `link.c`):
 *
 *   piece:    [flags][bytes...]          flags bit 7: first piece of a message
 *   message:  [kind][length, 4 bytes, big endian][payload]
 *
 * Plain Kotlin, no Android, so it is tested on the JVM against the same layout the device uses.
 */
object LinkCodec {
    /** The largest message a CANary takes. */
    const val MAX_MESSAGE = 64 * 1024 + 512
    /**
     * The largest one the phone takes. CANary before 0.8 sends an upload through the phone as one message however
     * big it is, and a vehicle profile is 146 KB: thrown away here as "too big" with no answer, it stopped every
     * drive behind it from ever being sent.
     */
    const val MAX_INCOMING = 4 * 1024 * 1024

    /**
     * What CANary calls a phone (23 characters at most): its model and three characters of its own. Without those,
     * two phones of the same model in one car would pass for one, and an iPhone only ever says "iPhone".
     */
    fun phoneName(model: String, key: String): String =
        model.filter { it in ' '..'~' }.take(19).trim().ifEmpty { "Phone" } + " " + CourierStore.fnv(key.toByteArray()).takeLast(3)

    /** A phone's name towards CANary, for people: without the three characters that only tell two alike apart. */
    fun shownPhone(name: String): String = name.replace(Regex(" [0-9a-f]{3}$"), "").trim().ifEmpty { "another phone" }

    /** Splits one message into pieces of at most [pieceSize] bytes, flags byte included. */
    fun pieces(kind: Char, payload: ByteArray, pieceSize: Int): List<ByteArray> {
        val body = pieceSize.coerceIn(9, 510) - 1
        val msg = ByteArray(5 + payload.size)
        msg[0] = kind.code.toByte()
        msg[1] = (payload.size ushr 24).toByte()
        msg[2] = (payload.size ushr 16).toByte()
        msg[3] = (payload.size ushr 8).toByte()
        msg[4] = payload.size.toByte()
        payload.copyInto(msg, 5)
        val out = ArrayList<ByteArray>()
        var off = 0
        while (off < msg.size) {
            val n = minOf(body, msg.size - off)
            val piece = ByteArray(n + 1)
            piece[0] = if (off == 0) 0x80.toByte() else 0
            msg.copyInto(piece, 1, off, off + n)
            out += piece
            off += n
        }
        return out
    }

    /** Puts pieces back together. One message at a time, like the device. */
    class Assembler {
        private val head = ByteArray(5)
        private var headLen = 0
        private var want = -1
        private var body = ByteArrayOutputStream()

        /** Feeds one piece; returns the message it completed, if it did. */
        fun feed(piece: ByteArray): Pair<Char, ByteArray>? {
            if (piece.isEmpty()) return null
            if (piece[0].toInt() and 0x80 != 0) reset()
            else if (headLen == 0) return null // a stray piece
            for (i in 1 until piece.size) {
                if (headLen < 5) {
                    head[headLen++] = piece[i]
                    if (headLen == 5) {
                        want = ((head[1].toInt() and 0xFF) shl 24) or ((head[2].toInt() and 0xFF) shl 16) or
                            ((head[3].toInt() and 0xFF) shl 8) or (head[4].toInt() and 0xFF)
                        if (want < 0 || want > MAX_INCOMING) { reset(); return null }
                        if (want == 0) return done()
                    }
                    continue
                }
                body.write(piece[i].toInt())
                if (body.size() == want) return done()
            }
            return null
        }

        private fun done(): Pair<Char, ByteArray> {
            val m = (head[0].toInt() and 0xFF).toChar() to body.toByteArray()
            reset()
            return m
        }

        fun reset() {
            headLen = 0
            want = -1
            body = ByteArrayOutputStream()
        }
    }

    /** Is [url] on the Glovebox server at [base]? Same scheme, host and port, under its path. */
    fun sameServer(url: String, base: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        val b = runCatching { URL(base.trimEnd('/') + "/") }.getOrNull() ?: return false
        fun port(x: URL) = if (x.port >= 0) x.port else x.defaultPort
        // the address alone ("https://host", how a device keeps it) has an empty path: the same place as "/"
        return u.protocol.equals(b.protocol, true) && u.host.equals(b.host, true) && port(u) == port(b) &&
            (u.path.trimEnd('/') + "/").startsWith(b.path) && !u.path.contains("..") && u.userInfo == null
    }

    /** What [url] asks of the server at [base]: the path there and the query. Null when it is somewhere else. */
    fun pathOn(url: String, base: String): String? {
        if (!sameServer(url, base)) return null
        val p = URL(url).file.drop(URL(base.trimEnd('/') + "/").path.length - 1)
        return if (p.startsWith("/")) p else "/$p"
    }

    // ───────── payloads ─────────

    fun pairWithCode(code: String, key: String) = "code $code\n$key".toByteArray()
    fun signIn(key: String) = "key $key".toByteArray()
    /** First-time setup: a CANary with no phone yet takes the first one without a code (0.4 to 0.7: for 15 minutes after it starts). */
    fun pairSetup(key: String) = "setup\n$key".toByteArray()

    /** 'p': "ok <device id>\n<name>" or "no <reason>". */
    data class PairReply(val ok: Boolean, val deviceId: String, val name: String, val reason: String)

    fun pairReply(payload: ByteArray): PairReply {
        val s = String(payload, Charsets.UTF_8)
        return if (s.startsWith("ok ")) {
            val nl = s.indexOf('\n')
            PairReply(true, if (nl < 0) s.substring(3) else s.substring(3, nl), if (nl < 0) "" else s.substring(nl + 1), "")
        } else PairReply(false, "", "", s.removePrefix("no ").ifBlank { "refused" })
    }

    fun apiRequest(method: String, path: String, query: String?, body: String?): ByteArray =
        "$method\n$path\n${query.orEmpty()}\n\n${body.orEmpty()}".toByteArray()

    data class ApiReply(val status: Int, val contentType: String, val body: ByteArray)

    /** 'a': "<status>\n<content type>\n\n<body>". */
    fun apiReply(payload: ByteArray): ApiReply {
        val (lines, body) = split(payload, 3)
        return ApiReply(lines.getOrNull(0)?.toIntOrNull() ?: 500, lines.getOrNull(1).orEmpty(), body)
    }

    // ───────── protocol 2 (CANary 0.8): every request has a number, and its answer carries it back ─────────

    /** 'Q': "<number>\n<method>\n<path>\n<query>\n\n<body>". */
    fun numberedRequest(id: Int, method: String, path: String, query: String?, body: String?): ByteArray =
        "$id\n".toByteArray() + apiRequest(method, path, query, body)

    /** 'q': "<number>\n<status>\n<content type>\n\n<body>". The number is -1 for something that isn't an answer. */
    fun numberedReply(payload: ByteArray): Pair<Int, ApiReply> {
        val nl = payload.indexOf('\n'.code.toByte())
        val id = if (nl in 1..9) String(payload, 0, nl, Charsets.UTF_8).toIntOrNull() ?: -1 else -1
        return id to if (id < 0) ApiReply(500, "", ByteArray(0)) else apiReply(payload.copyOfRange(nl + 1, payload.size))
    }

    data class HttpRequest(val method: String, val url: String, val apiKey: String, val contentType: String, val body: ByteArray)

    /** 'H': "<method>\n<url>\n<api key>\n<content type>\n\n<body>". */
    fun httpRequest(payload: ByteArray): HttpRequest {
        val (lines, body) = split(payload, 5)
        return HttpRequest(lines.getOrNull(0).orEmpty(), lines.getOrNull(1).orEmpty(), lines.getOrNull(2).orEmpty(), lines.getOrNull(3).orEmpty(), body)
    }

    /** 'h': "<status>\n<server time, unix seconds>\n<location>\n\n<body>". Status 0 means it failed. */
    fun httpReply(status: Int, serverTime: Long, location: String, body: ByteArray): ByteArray {
        val head = "$status\n$serverTime\n${location.replace("\n", "")}\n\n".toByteArray()
        return head + body
    }

    /** The first [n] lines as text (the last of them is the blank line), then the rest as bytes. */
    private fun split(p: ByteArray, n: Int): Pair<List<String>, ByteArray> {
        val lines = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < p.size && lines.size < n) {
            if (p[i] == '\n'.code.toByte()) {
                lines += String(p, start, i - start, Charsets.UTF_8)
                start = i + 1
            }
            i++
        }
        if (lines.size < n) {
            lines += String(p, start, p.size - start, Charsets.UTF_8)
            return lines to ByteArray(0)
        }
        return lines to p.copyOfRange(start, p.size)
    }
}
