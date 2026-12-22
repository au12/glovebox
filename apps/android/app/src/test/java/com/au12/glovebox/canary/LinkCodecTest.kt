package com.au12.glovebox.canary

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCodecTest {
    @Test fun splitsLikeTheDevice() {
        // link.c: 5-byte head, pieces of (mtu - 1) bytes after the flags byte, bit 7 on the first only.
        val payload = "GET\n/api/status\n\n\n".toByteArray()
        val pieces = LinkCodec.pieces('A', payload, 10)
        assertEquals(0x80, pieces[0][0].toInt() and 0xFF)
        assertTrue(pieces.drop(1).all { it[0].toInt() == 0 })
        assertTrue(pieces.all { it.size <= 10 })
        assertArrayEquals(byteArrayOf(0x80.toByte(), 'A'.code.toByte(), 0, 0, 0, payload.size.toByte(), 'G'.code.toByte(), 'E'.code.toByte(), 'T'.code.toByte(), '\n'.code.toByte()), pieces[0])
        assertEquals(5 + payload.size, pieces.sumOf { it.size - 1 })
    }

    @Test fun findsThePathOnTheServer() {
        assertEquals("/api/canary/checkin?vehicleId=1", LinkCodec.pathOn("https://g.example/api/canary/checkin?vehicleId=1", "https://g.example"))
        assertEquals("/api/canary/profile", LinkCodec.pathOn("https://G.example:443/cars/api/canary/profile", "https://g.example/cars/"))
        assertEquals("/", LinkCodec.pathOn("https://g.example", "https://g.example/"))
        assertNull(LinkCodec.pathOn("https://other.example/api/canary/checkin", "https://g.example"))
    }

    @Test fun everyPhoneHasANameOfItsOwn() {
        assertEquals("Pixel 9 a0d", LinkCodec.phoneName("Pixel 9", "abcdefghijkmnopqrstuvwxyz2345678"))
        assertNotEquals(LinkCodec.phoneName("iPhone", "one key"), LinkCodec.phoneName("iPhone", "another"))
        assertTrue(LinkCodec.phoneName("moto g power 5G - 2024 Édition", "k").length <= 23) // what CANary has room for
        assertTrue(LinkCodec.phoneName("", "k").startsWith("Phone "))
    }

    @Test fun putsPiecesBackTogether() {
        val body = ByteArray(70_000 / 2) { (it % 251).toByte() }
        val a = LinkCodec.Assembler()
        var got: Pair<Char, ByteArray>? = null
        for (p in LinkCodec.pieces('H', body, 244)) got = a.feed(p) ?: got
        assertEquals('H', got!!.first)
        assertArrayEquals(body, got.second)
    }

    @Test fun emptyMessagesAndStrayPieces() {
        val a = LinkCodec.Assembler()
        assertNull(a.feed(byteArrayOf(0, 1, 2, 3)))  // a continuation with nothing before it
        val m = a.feed(LinkCodec.pieces('p', ByteArray(0), 20).single())!!
        assertEquals('p', m.first)
        assertEquals(0, m.second.size)
    }

    @Test fun aNewFirstPieceStartsOver() {
        val a = LinkCodec.Assembler()
        val long = LinkCodec.pieces('a', ByteArray(100) { 1 }, 20)
        a.feed(long[0]); a.feed(long[1])
        val short = LinkCodec.pieces('p', "ok d1\nCar".toByteArray(), 64)
        val m = a.feed(short.single())!!
        assertEquals("ok d1\nCar", String(m.second))
    }

    @Test fun refusesHugeLengths() {
        val a = LinkCodec.Assembler()
        assertNull(a.feed(byteArrayOf(0x80.toByte(), 'A'.code.toByte(), 0x7F, 0, 0, 0, 1, 2)))
    }

    @Test fun readsReplies() {
        val ok = LinkCodec.pairReply("ok wican-1a2b\nBMW 435i".toByteArray())
        assertTrue(ok.ok); assertEquals("wican-1a2b", ok.deviceId); assertEquals("BMW 435i", ok.name)
        val no = LinkCodec.pairReply("no wrong pairing code".toByteArray())
        assertFalse(no.ok); assertEquals("wrong pairing code", no.reason)

        val api = LinkCodec.apiReply("200\napplication/json\n\n{\"a\":\"x\\ny\"}".toByteArray())
        assertEquals(200, api.status); assertEquals("application/json", api.contentType); assertEquals("{\"a\":\"x\\ny\"}", String(api.body))

        val h = LinkCodec.httpRequest("POST\nhttps://cars.example.com/api/canary/upload\nKEY\napplication/octet-stream\n\n\u0000\n\u0001".toByteArray())
        assertEquals("POST", h.method); assertEquals("KEY", h.apiKey); assertArrayEquals(byteArrayOf(0, 10, 1), h.body)

        assertEquals("201\n1765000000\n/x\n\nok", String(LinkCodec.httpReply(201, 1765000000, "/x\n", "ok".toByteArray())))
        assertEquals("GET\n/api/live\nall=1\n\n", String(LinkCodec.apiRequest("GET", "/api/live", "all=1", null)))
    }

    @Test fun onlyRelaysToTheSignedInServer() {
        val base = "https://cars.example.com/glovebox"
        assertTrue(LinkCodec.sameServer("https://cars.example.com/glovebox/api/canary/checkin", base))
        assertTrue(LinkCodec.sameServer("https://CARS.example.com:443/glovebox/api/canary/upload?x=1", base))
        assertFalse(LinkCodec.sameServer("http://cars.example.com/glovebox/api/canary/checkin", base))
        assertFalse(LinkCodec.sameServer("https://cars.example.com.evil.net/glovebox/api", base))
        assertFalse(LinkCodec.sameServer("https://cars.example.com:8443/glovebox/api", base))
        assertFalse(LinkCodec.sameServer("https://cars.example.com/other/api", base))
        assertFalse(LinkCodec.sameServer("https://cars.example.com/glovebox/../admin", base))
        assertFalse(LinkCodec.sameServer("https://user@cars.example.com/glovebox/api", base))
        assertFalse(LinkCodec.sameServer("not a url", base))
    }
}
