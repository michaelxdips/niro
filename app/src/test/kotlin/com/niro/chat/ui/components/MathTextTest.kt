package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** LaTeX flattening: the supported subset, and the rule that keeps prices out of the math renderer. */
class MathTextTest {

    @Test
    fun `fraction and square root become readable symbols`() {
        assertEquals("a/b", texToUnicode("\\frac{a}{b}"))
        assertEquals("√(x+1)", texToUnicode("\\sqrt{x+1}"))
    }

    @Test
    fun `greek letters and operators map to unicode`() {
        assertEquals("α ≤ β", texToUnicode("\\alpha \\le \\beta"))
        assertEquals("Σ x", texToUnicode("\\sum x"))
    }

    @Test
    fun `superscripts and subscripts use real unicode when every character maps`() {
        assertEquals("x²", texToUnicode("x^2"))
        assertEquals("H₂O", texToUnicode("H_2O"))
        // Unmappable script characters fall back to an explicit bracket form instead of vanishing.
        assertEquals("x^( q )", texToUnicode("x^{q}"))
    }

    @Test
    fun `unknown commands stay visible`() {
        assertEquals("\\notacommand", texToUnicode("\\notacommand"))
    }

    @Test
    fun `escaped punctuation loses the backslash`() {
        assertEquals("50%", texToUnicode("50\\%"))
    }

    @Test
    fun `inline math needs a hugging delimiter pair`() {
        val spans = inlineSpans("energy is \$E = mc^2\$ here")
        assertEquals(InlineSpan(InlineKind.MATH, "E = mc^2"), spans[1])
    }

    @Test
    fun `prices and bare dollar signs stay prose`() {
        assertTrue(inlineSpans("costs $5 and $10").all { it.kind == InlineKind.PLAIN })
    }

    @Test
    fun `display math on one line becomes a math block`() {
        val blocks = parseMarkdownBlocks("before\n\n\$\$E = mc^2\$\$\n\nafter")
        assertEquals(listOf(MdBlock.Paragraph("before"), MdBlock.Math("E = mc^2"), MdBlock.Paragraph("after")), blocks)
    }

    @Test
    fun `multi-line display math keeps its body together`() {
        val blocks = parseMarkdownBlocks("$$\na^2 + b^2 = c^2\n$$")
        assertEquals(listOf(MdBlock.Math("a^2 + b^2 = c^2")), blocks)
    }

    @Test
    fun `an unterminated display block still renders as math while streaming`() {
        val blocks = parseMarkdownBlocks("$$\n\\frac{1}{2}")
        assertEquals(listOf(MdBlock.Math("\\frac{1}{2}")), blocks)
    }

    @Test
    fun `a math fence is math, not code`() {
        val blocks = parseMarkdownBlocks("```math\nx^2\n```")
        assertEquals(listOf(MdBlock.Math("x^2")), blocks)
    }

    @Test
    fun `plain text projection renders math without delimiters`() {
        val plain = markdownToPlainText("result: \$a/b\$")
        assertEquals("result: a/b", plain)
    }
}
