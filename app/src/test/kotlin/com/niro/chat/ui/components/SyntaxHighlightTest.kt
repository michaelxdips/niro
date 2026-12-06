package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Highlighting is allowed to be approximate; it is not allowed to change the code. Every test that
 * asserts a token shape is therefore paired with the lossless invariant.
 */
class SyntaxHighlightTest {

    private fun assertLossless(code: String, language: String?) {
        val tokens = highlightCode(code, language)
        assertEquals(code, tokens.joinToString("") { it.text })
    }

    @Test
    fun `kotlin keywords strings comments and numbers are classified`() {
        val code = "// note\nval x = \"hi\" + 42"
        val kinds = highlightCode(code, "kotlin").groupBy { it.kind }.keys
        assertTrue(CodeTokenKind.COMMENT in kinds)
        assertTrue(CodeTokenKind.KEYWORD in kinds)
        assertTrue(CodeTokenKind.STRING in kinds)
        assertTrue(CodeTokenKind.NUMBER in kinds)
        assertLossless(code, "kotlin")
    }

    @Test
    fun `triple quoted strings consume their newlines`() {
        val code = "val q = \"\"\"a\nb\"\"\"\nval y = 1"
        val tokens = highlightCode(code, "kotlin")
        assertEquals("\"\"\"a\nb\"\"\"", tokens.first { it.kind == CodeTokenKind.STRING }.text)
        assertLossless(code, "kotlin")
    }

    @Test
    fun `python hashes are comments and def names are functions`() {
        val code = "def run(x):\n    # compute\n    return x + 1"
        val tokens = highlightCode(code, "python")
        assertTrue(tokens.any { it.kind == CodeTokenKind.COMMENT && it.text.startsWith("#") })
        assertTrue(tokens.any { it.kind == CodeTokenKind.FUNCTION && it.text == "run" })
        assertLossless(code, "python")
    }

    @Test
    fun `json strings and literals are classified`() {
        val code = "{\"a\": true, \"b\": null, \"n\": 3}"
        val tokens = highlightCode(code, "json")
        assertTrue(tokens.count { it.kind == CodeTokenKind.STRING } == 3)
        assertTrue(tokens.any { it.kind == CodeTokenKind.KEYWORD && it.text == "true" })
        assertLossless(code, "json")
    }

    @Test
    fun `sql keywords are case insensitive`() {
        val tokens = highlightCode("SELECT * FROM t -- all", "sql")
        assertTrue(tokens.any { it.kind == CodeTokenKind.KEYWORD && it.text == "SELECT" })
        assertTrue(tokens.any { it.kind == CodeTokenKind.COMMENT })
    }

    @Test
    fun `unknown languages stay one plain token`() {
        val code = "some ~~~ text"
        val tokens = highlightCode(code, "made-up-language")
        assertEquals(1, tokens.size)
        assertEquals(CodeTokenKind.PLAIN, tokens.single().kind)
        assertLossless(code, "made-up-language")
    }

    @Test
    fun `unterminated strings and comments never lose the tail`() {
        assertLossless("val s = \"unterminated", "kotlin")
        assertLossless("block /* comment to the end", "kotlin")
    }

    @Test
    fun `empty input has no tokens`() {
        assertTrue(highlightCode("", "kotlin").isEmpty())
    }

    @Test
    fun `language label never blanks the code header`() {
        assertEquals("CODE", languageLabel(null))
        assertEquals("CODE", languageLabel("  "))
        assertEquals("KOTLIN", languageLabel("kotlin"))
    }
}
