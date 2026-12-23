package com.au12.glovebox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the iPhone app's VinTests and the server's tools/cars-regression. */
class VinTest {
    @Test fun tidiesUpWhatWasTyped() {
        assertEquals("3VV2B7AX5JM012345", Vin.clean(" 3vv2b7ax5-jm01 2345\n"))
        assertEquals("the I of an import label", "WBA4B3C57GG000001", Vin.clean("IWBA4B3C57GG000001"))
        assertTrue(Vin.isFull("3VV2B7AX5JM012345"))
        assertFalse("too short", Vin.isFull("3VV2B7AX5JM01234"))
        assertFalse("an O", Vin.isFull("3VV2B7AX5JMO12345"))
        assertFalse("filler", Vin.isFull("11111111111111111"))
    }

    @Test fun theCheckDigitTellsASlip() {
        assertEquals(true, Vin.checkDigit("3VV2B7AX5JM012345"))
        assertEquals(true, Vin.checkDigit("1HGCM82633A004352"))
        assertEquals(false, Vin.checkDigit("1HGCM82633A004353"))
        assertNull("not used in Europe", Vin.checkDigit("WBA4B3C50GG000001"))
    }

    @Test fun saysWhatIsMissingWhileTyping() {
        assertNull(Vin.whileTyping(""))
        assertEquals(false, Vin.whileTyping("3VV2B7")!!.warn)
        assertTrue(Vin.whileTyping("3VV2B7")!!.text.startsWith("6 of 17"))
        assertTrue(Vin.whileTyping("3VV2O7")!!.warn)
        assertTrue(Vin.whileTyping("1HGCM82633A004353")!!.warn)
        assertNull(Vin.whileTyping("1HGCM82633A004352"))
    }

    @Test fun findsTheVinInACode() {
        assertEquals("1HGCM82633A004352", Vin.scanned("1HGCM82633A004352"))
        assertEquals("WBA4B3C57GG000001", Vin.scanned("IWBA4B3C57GG000001"))
        assertEquals("1HGCM82633A004352", Vin.scanned("https://example.com/v?vin=1HGCM82633A004352&x=1"))
        assertEquals("1HGCM82633A004352", Vin.scanned("VIN:1HGCM82633A004352;COLOR:NH-603P"))
        assertNull("the part number beside it", Vin.scanned("5N0 937 087 A"))
        assertNull("17 digits are a serial number", Vin.scanned("12345678901234567"))
        assertNull(Vin.scanned(""))
    }

    /** Reads the bars back the way a scanner does: nine elements at a time, three of them wide. */
    @Test fun theBarsSayTheVin() {
        val vin = "3VV2B7AX5JM012345"
        val e = Vin.elements(vin)
        assertEquals("19 characters and the gaps between them", 19 * 9 + 18, e.size)
        val each = (0 until 19).map { n -> (0 until 9).map { e[n * 10 + it] } }
        assertTrue(each.all { c -> c.count { it } == 3 })
        val known = mapOf('*' to "010010100", '3' to "101100000", 'V' to "011000001", 'J' to "000011100", '0' to "000110100")
        "*$vin*".forEachIndexed { n, c -> known[c]?.let { k -> assertEquals("$c", k, each[n].joinToString("") { if (it) "1" else "0" }) } }
        assertEquals("whole pixels", 3 to 8, Vin.widths(e, 912))
        assertEquals(2 to 5, Vin.widths(e, 700))
        assertEquals("never nothing", 1 to 3, Vin.widths(e, 10))
    }
}
