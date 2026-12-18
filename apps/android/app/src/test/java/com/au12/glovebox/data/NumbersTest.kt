package com.au12.glovebox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumbersTest {
    @Test fun decimalsEitherWay() {
        assertEquals(41.07, Numbers.parse("41.07", decimalComma = false)!!, 0.0)
        assertEquals(41.07, Numbers.parse("41,07", decimalComma = false)!!, 0.0)
        assertEquals(41.07, Numbers.parse("41,07", decimalComma = true)!!, 0.0)
        assertEquals(1250.0, Numbers.parse("1,250", decimalComma = false)!!, 0.0)
        assertEquals(1.25, Numbers.parse("1,250", decimalComma = true)!!, 0.0)
        assertEquals(1234.5, Numbers.parse("1.234,5")!!, 0.0)
        assertEquals(1234.5, Numbers.parse("1,234.5")!!, 0.0)
        assertEquals(0.5, Numbers.parse("0,500", decimalComma = false)!!, 0.0)
        assertNull(Numbers.parse("12.3.4"))
        assertNull(Numbers.parse("4-2"))
        assertNull(Numbers.parse("abc"))
        assertNull(Numbers.parse("1e400"))
    }

    @Test fun wholeNumbers() {
        assertEquals(61207L, Numbers.whole("61,207"))
        assertEquals(61207L, Numbers.whole("61 207"))
        assertNull(Numbers.whole("61k"))
        assertNull(Numbers.whole("9999999999999"))
        assertEquals("12", Numbers.plain(12.0))
        assertEquals("12.5", Numbers.plain(12.5))
    }

    @Test fun money() {
        assertEquals("$1,234.50", Money.format(1234.5, "en-US", "$"))
        assertEquals("1.234,50 €", Money.format(1234.5, "de-DE", "€").replace('\u00A0', ' '))
        assertEquals("", Money.format(Double.NaN, "en-US", "$"))
    }
}
