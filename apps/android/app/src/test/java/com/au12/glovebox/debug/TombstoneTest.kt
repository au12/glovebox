package com.au12.glovebox.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** The record Android keeps of a crash in native code, read into what a report may say. */
class TombstoneTest {
    /** A protocol buffer, written by hand. */
    private class Message {
        val out = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 0x7f.inv().toLong() != 0L) { out.write((x and 0x7f or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun number(n: Int, v: Long) = apply { varint((n shl 3).toLong()); varint(v) }
        fun bytes(n: Int, b: ByteArray) = apply { varint((n shl 3 or 2).toLong()); varint(b.size.toLong()); out.write(b) }
        fun text(n: Int, s: String) = bytes(n, s.toByteArray())
        fun message(n: Int, f: Message.() -> Unit) = bytes(n, Message().apply(f).out.toByteArray())
        fun fixed64(n: Int) = apply { varint((n shl 3 or 1).toLong()); out.write(ByteArray(8)) }
    }

    private fun record() = Message().apply {
        number(5, 4242).number(6, 4250).number(20, 77)
        message(10) { number(1, 11).text(2, "SIGSEGV").number(3, 1).text(4, "SEGV_MAPERR").number(8, 1).number(9, 0x18) }
        text(14, "drive list out of order")
        message(15) { text(1, "null pointer dereference") }
        message(16) { number(1, 4242).message(2) { number(1, 4242).text(2, "main").message(4) { number(1, 1).text(4, "nothing_to_do_with_it") } } }
        message(16) {
            number(1, 4250)
            message(2) {
                number(1, 4250).text(2, "canary")
                message(5) { bytes(5, "the key abcdefgh12345678".toByteArray()) } // the memory near a register
                message(4) { number(1, 0x1a2b3c).number(2, 0x7000000000L).text(4, "cn_trips_list").number(5, 84).text(6, "/data/app/x/lib/arm64/libcanary.so").text(8, "0123456789abcdef0123") }
                message(4) { number(1, 0xff).text(6, "/system/lib64/libc.so") }
            }
        }
        fixed64(99)
    }.out.toByteArray()

    @Test fun saysWhereItCrashed() {
        val text = Tombstone.text(record())
        assertEquals("""
            process 4242, thread 4250, up 77 s
            signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), at address 0x18
            said: drive list out of order
            cause: null pointer dereference
            thread "canary"
              #00 pc 001a2b3c libcanary.so (cn_trips_list+84) build 0123456789abcdef
              #01 pc 000000ff libc.so

        """.trimIndent(), text)
    }

    @Test fun nothingOfTheMemoryAroundIt() {
        assertFalse(Tombstone.text(record()).contains("abcdefgh12345678"))
        assertFalse(Tombstone.text(record()).contains("nothing_to_do_with_it"))
    }

    @Test fun aDamagedRecordIsSaidToBeOne() {
        val good = record()
        assertTrue(Tombstone.text(ByteArray(0)).contains("no stack"))
        for (n in 1 until good.size) Tombstone.text(good.copyOf(n))
        val r = Random(7)
        repeat(20_000) {
            val b = good.copyOf()
            repeat(1 + r.nextInt(4)) { b[r.nextInt(b.size)] = r.nextInt().toByte() }
            Tombstone.text(b)
        }
    }
}
