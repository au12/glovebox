package com.au12.glovebox.data

/**
 * Vehicle identification numbers, as far as a phone has to know them: tidying up what someone typed or the camera
 * read, telling a slip from a VIN, and the Code 39 bars on the label. What a VIN says about the car is the server's to
 * look up.
 *
 * Plain Kotlin. The same in the iPhone app (`Vin.swift`) and on the server (`Helper/Vin.cs`); change them together.
 */
object Vin {
    const val LENGTH = 17
    private val WEIGHTS = intArrayOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)

    /** Capitals and digits only. An import label's barcode starts with an I that isn't part of the VIN. */
    fun clean(text: String): String {
        val kept = text.uppercase(java.util.Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }
        return if (kept.length == LENGTH + 1 && kept[0] == 'I') kept.drop(1) else kept
    }

    private fun allowed(c: Char) = c in '0'..'9' || c in 'A'..'Z' && c != 'I' && c != 'O' && c != 'Q'

    /** 17 characters that a VIN can have, and not the same few over and over. */
    fun isFull(vin: String): Boolean = vin.length == LENGTH && vin.all(::allowed) && vin.toSet().size >= 5

    /** Whether the ninth character is right. North America (first character 1 to 5) and China (L) require it; elsewhere it says nothing: null. */
    fun checkDigit(vin: String): Boolean? {
        if (!isFull(vin) || !(vin[0] in '1'..'5' || vin[0] == 'L')) return null
        val sum = vin.withIndex().sumOf { (i, c) -> value(c) * WEIGHTS[i] }
        val right = (sum % 11).let { if (it == 10) 'X' else '0' + it }
        return vin[8] == right
    }

    private fun value(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'H' -> c - 'A' + 1
        in 'J'..'R' -> c - 'J' + 1
        else -> c - 'S' + 2
    }

    /** What to say while someone types: null when there is nothing to say. [warn]: something is wrong, not just unfinished. */
    data class Said(val text: String, val warn: Boolean)

    fun whileTyping(vin: String): Said? = when {
        vin.isEmpty() -> null
        vin.any { !allowed(it) } -> Said("A VIN has no I, O or Q: look for a 1 or a 0.", true)
        vin.length < LENGTH -> Said("${vin.length} of 17 characters. Cars from before 1981 have shorter ones.", false)
        vin.length > LENGTH -> Said("That's ${vin.length} characters; a VIN has 17.", true)
        checkDigit(vin) == false -> Said("Something is off: the VIN's own check digit doesn't fit. Compare it with the car once more.", true)
        else -> null
    }

    /** The VIN in what a barcode or QR code says; null when there is none. Such a code may hold more than the VIN. */
    fun scanned(text: String): String? {
        clean(text).let { if (isFull(it) && it.any(Char::isLetter) && text.none { c -> c.isWhitespace() || c == '/' || c == ':' }) return it }
        return Regex("(?:^|[^A-Z0-9])I?([A-HJ-NPR-Z0-9]{17})(?![A-Z0-9])").findAll(text.uppercase(java.util.Locale.ROOT)).map { it.groupValues[1] }
            .firstOrNull { isFull(it) && it.any(Char::isDigit) && it.any(Char::isLetter) }
    }

    // ───────── the label ─────────

    /** Code 39: nine elements a character, bar and gap in turn, 1 for a wide one. The server's table. */
    private const val CHARACTERS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ*"
    private val PATTERNS = ("000110100 100100001 001100001 101100000 000110001 100110000 001110000 000100101 100100100 001100100 " +
        "100001001 001001001 101001000 000011001 100011000 001011000 000001101 100001100 001001100 000011100 " +
        "100000011 001000011 101000010 000010011 100010010 001010010 000000111 100000110 001000110 000010110 " +
        "110000001 011000001 111000000 010010001 110010000 011010000 010010100").split(' ')

    /** The barcode that says [text]: bars and gaps in turn, beginning and ending with a bar; true for the wide ones. */
    fun elements(text: String): List<Boolean> {
        val out = ArrayList<Boolean>()
        "*$text*".forEachIndexed { n, c ->
            if (n > 0) out += false // the gap between two characters
            PATTERNS.getOrNull(CHARACTERS.indexOf(c)).orEmpty().forEach { out += it == '1' }
        }
        return out
    }

    /** How many pixels a narrow and a wide element get on [room] pixels: whole ones, so every bar has sharp edges. */
    fun widths(elements: List<Boolean>, room: Int): Pair<Int, Int> {
        val wide = elements.count { it }
        var narrow = 1
        while (total(elements.size, wide, narrow + 1) <= room) narrow++
        return narrow to wide(narrow)
    }

    private fun wide(narrow: Int) = (narrow * 5 + 1) / 2
    private fun total(all: Int, wide: Int, narrow: Int) = (all - wide) * narrow + wide * wide(narrow)
}
