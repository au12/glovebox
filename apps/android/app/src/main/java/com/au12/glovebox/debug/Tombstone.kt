package com.au12.glovebox.debug

/**
 * Reads what matters out of the record Android keeps of a crash in native code (its "tombstone", a protocol buffer):
 * the signal, what was said, and the stack of the thread that crashed. Everything else in it stays out of a report,
 * above all the memory around the registers, which can hold anything.
 *
 * Plain Kotlin. The numbers are the field numbers in Android's `tombstone.proto`.
 */
object Tombstone {
    private class Field(val number: Int, val value: Long, val bytes: ByteArray?)

    fun text(record: ByteArray): String = runCatching {
        val all = fields(record)
        val b = StringBuilder()
        val tid = all.number(6)
        b.append("process ${all.number(5)}, thread $tid, up ${all.number(20)} s\n")
        all.first(10)?.let { s ->
            b.append("signal ${s.number(1)} (${s.text(2)}), code ${s.number(3)} (${s.text(4)})")
            if (s.number(8) != 0L) b.append(", at address 0x${java.lang.Long.toHexString(s.number(9))}")
            b.append('\n')
        }
        all.text(14).takeIf { it.isNotBlank() }?.let { b.append("said: $it\n") }
        all.all(15).forEach { c -> c.text(1).takeIf { it.isNotBlank() }?.let { b.append("cause: $it\n") } }
        // a map: each entry is a message with the thread's number and the thread
        val crashed = all.all(16).firstOrNull { it.number(1) == tid }?.first(2)
        if (crashed == null) b.append("no stack was recorded\n") else {
            b.append("thread \"${crashed.text(2)}\"\n")
            crashed.all(4).take(64).forEachIndexed { i, f ->
                val name = f.text(4)
                b.append("  #${i.toString().padStart(2, '0')} pc ${java.lang.Long.toHexString(f.number(1)).padStart(8, '0')} ${f.text(6).substringAfterLast('/')}")
                if (name.isNotBlank()) b.append(" ($name+${f.number(5)})")
                f.text(8).takeIf { it.isNotBlank() }?.let { b.append(" build ${it.take(16)}") }
                b.append('\n')
            }
        }
        b.toString()
    }.getOrElse { "the record couldn't be read: ${it.message}\n" }

    private fun List<Field>.number(n: Int) = firstOrNull { it.number == n && it.bytes == null }?.value ?: 0L
    private fun List<Field>.text(n: Int) = firstOrNull { it.number == n }?.bytes?.let { String(it, Charsets.UTF_8) }.orEmpty()
    private fun List<Field>.first(n: Int) = firstOrNull { it.number == n }?.bytes?.let { fields(it) }
    private fun List<Field>.all(n: Int) = filter { it.number == n }.mapNotNull { it.bytes }.map { fields(it) }

    private fun fields(b: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        var at = 0
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (at < b.size && shift < 64) {
                val x = b[at++].toInt()
                v = v or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return v
                shift += 7
            }
            error("cut short")
        }
        while (at < b.size) {
            val key = varint()
            val number = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> out += Field(number, varint(), null)
                1 -> { require(at + 8 <= b.size) { "cut short" }; at += 8 }
                5 -> { require(at + 4 <= b.size) { "cut short" }; at += 4 }
                2 -> {
                    val n = varint()
                    require(n in 0..(b.size - at).toLong()) { "cut short" }
                    out += Field(number, 0, b.copyOfRange(at, at + n.toInt()))
                    at += n.toInt()
                }
                else -> error("not a protocol buffer")
            }
        }
        return out
    }
}
