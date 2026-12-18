package com.au12.glovebox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentNamesTest {
    @Test fun aRenamedAttachmentKeepsItsRealEnding() {
        assertEquals("Insurance card.pdf", DocumentNames.displayName("Insurance card", "/documents/3f1e_card.pdf"))
        assertEquals("Insurance card.pdf", DocumentNames.displayName("Insurance card.pdf", "/documents/3f1e_card.PDF"))
        assertEquals("a_b.jpg", DocumentNames.displayName("a/b", "/documents/x.jpg"))
        assertEquals("Document.pdf", DocumentNames.displayName("...", "/documents/x.pdf"))
        assertEquals("notes", DocumentNames.displayName("notes", "/documents/noext"))
    }

    @Test fun kinds() {
        assertEquals("pdf", DocumentNames.kindOf("/documents/a.PDF?x=1"))
        assertEquals("image", DocumentNames.kindOf("/documents/a.heic"))
        assertEquals("other", DocumentNames.kindOf("/documents/a.docx"))
        assertEquals("other", DocumentNames.kindOf("/documents/pdf"))
    }

    @Test fun cacheNamesAreSafeAndDistinct() {
        assertEquals("abc_tires.jpg", DocumentNames.cacheName("/documents/abc_tires.jpg"))
        val a = DocumentNames.cacheName("/documents/réçu 1.pdf")
        val b = DocumentNames.cacheName("/documents/réçu 2.pdf")
        assertNotEquals(a, b)
        assertTrue(a.all { it.isLetterOrDigit() || it in "._-" })
        assertTrue(a.endsWith(".pdf"))
        assertFalse(DocumentNames.cacheName("/documents/../../x").contains(".."))
        assertTrue(DocumentNames.cacheName("/documents/").isNotEmpty())
    }

    @Test fun aSignInPageIsNotADocument() {
        assertFalse(DocumentNames.plausible("<!DOCTYPE html><html>".toByteArray(), 22, "/documents/a.pdf"))
        assertFalse(DocumentNames.plausible("\n  <html lang=en>".toByteArray(), 17, "/documents/a.jpg"))
        assertTrue(DocumentNames.plausible("%PDF-1.7".toByteArray(), 8, "/documents/a.pdf"))
        assertTrue(DocumentNames.plausible("<html>".toByteArray(), 6, "/documents/page.html"))
        assertFalse(DocumentNames.plausible(ByteArray(0), 0, "/documents/a.pdf"))
    }

    @Test fun sniffsWhatAFileIs() {
        assertEquals("pdf", DocumentNames.sniff("junk%PDF-1.4".toByteArray()))
        assertEquals("image", DocumentNames.sniff(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertEquals(null, DocumentNames.sniff("hello".toByteArray()))
        assertEquals(null, DocumentNames.sniff(ByteArray(0)))
    }
}
