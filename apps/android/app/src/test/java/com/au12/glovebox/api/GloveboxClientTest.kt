package com.au12.glovebox.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GloveboxClientTest {
    @Test fun readsTheLinkCode() {
        val link = GloveboxClient.parseLink("glovebox://link?server=https%3A%2F%2Fcars.example.com%2F&token=0123456789abcdef0123456789abcdef")!!
        assertEquals("https://cars.example.com", link.server)
        assertEquals("0123456789abcdef0123456789abcdef", link.token)
    }

    @Test fun refusesOddLinkCodes() {
        assertNull(GloveboxClient.parseLink("https://cars.example.com"))
        assertNull(GloveboxClient.parseLink("glovebox://link?server=javascript%3Aalert(1)&token=0123456789abcdef0123"))
        assertNull(GloveboxClient.parseLink("glovebox://link?server=https%3A%2F%2Fa.example&token=short"))
        assertNull(GloveboxClient.parseLink("glovebox://link?server=https%3A%2F%2Fa.example&token=0123456789abcdef%27%3B--"))
    }

    @Test fun normalisesServerAddresses() {
        assertEquals("https://glovebox.example.com", GloveboxClient.normalise(" glovebox.example.com/ "))
        assertEquals("http://10.0.0.5:8080", GloveboxClient.normalise("http://10.0.0.5:8080/"))
    }

    @Test fun writesNumbersTheWayTheServerReadsThem() {
        assertEquals("12", GloveboxClient.num(12.0))
        assertEquals("12.345", GloveboxClient.num(12.3451))
        assertEquals("48.5", GloveboxClient.num(48.50))
    }
}
