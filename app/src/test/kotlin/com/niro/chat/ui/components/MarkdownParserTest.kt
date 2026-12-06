package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Block-level and inline markdown parsing, the part of message rendering that has real logic. */
class MarkdownParserTest {

    @Test
    fun `plain text becomes a single paragraph`() {
        val blocks = parseMarkdownBlocks("Hello there")
        assertEquals(listOf(MdBlock.Paragraph("Hello there")), blocks)
    }

    @Test
    fun `blank input produces no blocks`() {
        assertTrue(parseMarkdownBlocks("").isEmpty())
    }

    @Test
    fun `fenced code captures the language and the body`() {
        val blocks = parseMarkdownBlocks("text\n```kotlin\nval x = 1\n```\nmore")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Paragraph("text"), blocks[0])
        assertEquals(MdBlock.Code("val x = 1", "kotlin"), blocks[1])
        assertEquals(MdBlock.Paragraph("more"), blocks[2])
    }

    @Test
    fun `unterminated fence still renders as code during streaming`() {
        val blocks = parseMarkdownBlocks("```py\nprint(1)\nprint(2")
        assertEquals(1, blocks.size)
        val code = blocks[0] as MdBlock.Code
        assertEquals("py", code.language)
        assertEquals("print(1)\nprint(2", code.code)
    }

    @Test
    fun `headings record their level`() {
        val blocks = parseMarkdownBlocks("# One\n\n### Three")
        assertEquals(MdBlock.Heading(1, "One"), blocks[0])
        assertEquals(MdBlock.Heading(3, "Three"), blocks[1])
    }

    @Test
    fun `consecutive bullets group into one list`() {
        val blocks = parseMarkdownBlocks("- a\n- b\n* c")
        assertEquals(1, blocks.size)
        assertEquals(MdBlock.BulletList(listOf("a", "b", "c")), blocks[0])
    }

    @Test
    fun `ordered list keeps its start number`() {
        val blocks = parseMarkdownBlocks("3. third\n4. fourth")
        assertEquals(MdBlock.OrderedList(listOf("third", "fourth"), 3), blocks[0])
    }

    @Test
    fun `bullet after ordered starts a new list`() {
        val blocks = parseMarkdownBlocks("1. one\n- two")
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.OrderedList(listOf("one"), 1), blocks[0])
        assertEquals(MdBlock.BulletList(listOf("two")), blocks[1])
    }

    @Test
    fun `quote lines merge and rules are recognised`() {
        val blocks = parseMarkdownBlocks("> quoted\n> more\n\n---")
        assertEquals(MdBlock.Quote("quoted\nmore"), blocks[0])
        assertEquals(MdBlock.Rule, blocks[1])
    }

    @Test
    fun `paragraphs preserve internal line breaks`() {
        val blocks = parseMarkdownBlocks("line one\nline two")
        assertEquals(MdBlock.Paragraph("line one\nline two"), blocks[0])
    }

    @Test
    fun `bold italic and inline code are separated`() {
        val spans = inlineSpans("a **b** c `d` e")
        assertEquals(
            listOf(
                InlineSpan(InlineKind.PLAIN, "a "),
                InlineSpan(InlineKind.BOLD, "b"),
                InlineSpan(InlineKind.PLAIN, " c "),
                InlineSpan(InlineKind.CODE, "d"),
                InlineSpan(InlineKind.PLAIN, " e"),
            ),
            spans,
        )
    }

    @Test
    fun `unmatched markers stay literal`() {
        val spans = inlineSpans("2 * 3 and **open")
        assertEquals(listOf(InlineSpan(InlineKind.PLAIN, "2 * 3 and **open")), spans)
    }

    @Test
    fun `links and strikethrough are parsed`() {
        val spans = inlineSpans("[site](https://example.com) ~~old~~")
        assertEquals(InlineSpan(InlineKind.LINK, "site", "https://example.com"), spans.first())
        assertEquals(InlineSpan(InlineKind.STRIKE, "old"), spans.last())
    }

    @Test
    fun `plain text projection drops markers and keeps code`() {
        val plain = markdownToPlainText("# Title\n\n**bold** text\n\n```\ncode()\n```")
        assertTrue(plain.contains("Title"))
        assertTrue(plain.contains("bold text"))
        assertTrue(plain.contains("code()"))
    }

    @Test
    fun `pipe table with separator becomes a table block`() {
        val blocks = parseMarkdownBlocks("before\n\n| Field | Value |\n| --- | --- |\n| a | 1 |\n| b | 2 |\n\nafter")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Paragraph("before"), blocks[0])
        val table = blocks[1] as MdBlock.Table
        assertEquals(listOf("Field", "Value"), table.header)
        assertEquals(listOf(listOf("a", "1"), listOf("b", "2")), table.rows)
        assertEquals(MdBlock.Paragraph("after"), blocks[2])
    }

    @Test
    fun `a half-streamed table stays prose until its separator arrives`() {
        val blocks = parseMarkdownBlocks("| Field | Value |")
        assertEquals(listOf(MdBlock.Paragraph("| Field | Value |")), blocks)
    }

    @Test
    fun `citation markers are recognised as citations, not as broken links`() {
        val spans = inlineSpans("Done [1] and [12].")
        assertEquals(InlineSpan(InlineKind.CITATION, "1"), spans[1])
        assertEquals(InlineSpan(InlineKind.CITATION, "12"), spans[3])
    }

    @Test
    fun `bracketed text that is not a numeric citation stays plain`() {
        val spans = inlineSpans("[note] stays")
        assertEquals(InlineSpan(InlineKind.PLAIN, "[note] stays"), spans.single())
    }

    @Test
    fun `table plain-text projection joins cells`() {
        val plain = markdownToPlainText("| a | b |\n| --- | --- |\n| 1 | 2 |")
        assertEquals("a | b\n1 | 2", plain)
    }
}
