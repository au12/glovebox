package com.au12.glovebox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun headingsListsCheckboxesAndTables() {
        val b = Markdown.parse("# Tires\n\n- [x] rotated\n- [ ] balanced\n1. first\n\n| Axle | Size |\n|---|---|\n| Front | 225/40R19 |\n\n---\n> quoted")
        assertEquals(MdBlock.Heading(1, listOf(MdInline.Text("Tires"))), b[0])
        assertEquals(true, (b[1] as MdBlock.Item).checked)
        assertEquals(false, (b[2] as MdBlock.Item).checked)
        assertTrue((b[3] as MdBlock.Item).ordered)
        val t = b[4] as MdBlock.Table
        assertEquals(2, t.header.size)
        assertEquals(listOf(MdInline.Text("225/40R19")), t.rows[0][1])
        assertEquals(MdBlock.Rule, b[5])
        assertTrue(b[6] is MdBlock.Quote)
    }

    @Test fun inlineStyles() {
        val i = Markdown.inline("**bold** *it* ~~gone~~ `code` [web](https://example.com) a_b_c")
        assertEquals(MdInline.Bold(listOf(MdInline.Text("bold"))), i[0])
        assertEquals(MdInline.Italic(listOf(MdInline.Text("it"))), i[2])
        assertEquals(MdInline.Strike(listOf(MdInline.Text("gone"))), i[4])
        assertEquals(MdInline.Code("code"), i[6])
        assertEquals(MdInline.Link(listOf(MdInline.Text("web")), "https://example.com"), i[8])
        assertEquals(MdInline.Text(" a_b_c"), i[9])
    }

    @Test fun boldAndItalicTogether() {
        assertEquals(listOf(MdInline.Bold(listOf(MdInline.Italic(listOf(MdInline.Text("both")))))), Markdown.inline("***both***"))
        val nested = Markdown.inline("**bold *both***")
        assertEquals(1, nested.size)
        assertTrue(nested[0] is MdInline.Bold)
    }

    @Test fun lineBreaksAreKept() {
        val p = Markdown.parse("one\ntwo")[0] as MdBlock.Paragraph
        assertEquals(listOf(MdInline.Text("one"), MdInline.Break, MdInline.Text("two")), p.text)
    }

    @Test fun unsafeLinksStayText() {
        assertNull(Markdown.safeUrl("javascript:alert(1)"))
        assertNull(Markdown.safeUrl("//evil.example"))
        assertNull(Markdown.safeUrl("file:///etc/passwd"))
        assertEquals(listOf(MdInline.Text("[x](javascript:alert(1))")), Markdown.inline("[x](javascript:alert(1))"))
        assertEquals("/documents/a.pdf", Markdown.safeUrl("/documents/a.pdf"))
    }

    @Test fun bareAddressesBecomeLinks() {
        val i = Markdown.inline("see https://example.com/manual.pdf.")
        assertEquals(MdInline.Link(listOf(MdInline.Text("https://example.com/manual.pdf")), "https://example.com/manual.pdf"), i[1])
        assertEquals(MdInline.Text("."), i[2])
    }

    @Test fun plainText() {
        assertEquals("Tires rotated and balanced", Markdown.plain("# Tires\n- **rotated** and *balanced*"))
    }

    @Test fun unclosedMarksAreText() {
        assertEquals(listOf(MdInline.Text("**half and `open")), Markdown.inline("**half and `open"))
        val code = Markdown.parse("```\nno end")
        assertEquals(MdBlock.Code("no end", ""), code[0])
    }
}
