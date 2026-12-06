package com.niro.chat.data.artifact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SVG shell must take its colours from the caller: a theme-aware viewer cannot have a light
 * surface baked into the document, or dark and AMOLED modes flash white behind every drawing.
 */
class ArtifactDocumentTest {

    private val hex = Regex("#[0-9A-Fa-f]{6}")

    @Test
    fun `the document carries the passed background and text colour`() {
        val document = svgDocument(BODY, background = "#121212", onSurface = "#E6E6E6")

        assertTrue(document.contains("background:#121212"))
        assertTrue(document.contains("color:#E6E6E6"))
        assertTrue(document.contains(BODY))
    }

    @Test
    fun `a dark-mode document contains no hardcoded hex colour`() {
        val document = svgDocument(BODY, background = "#121212", onSurface = "#E6E6E6")

        assertFalse(document.contains("F6FAF4"))
        assertEquals(setOf("#121212", "#E6E6E6"), hex.findAll(document).map { it.value.uppercase() }.toSet())
    }

    private companion object {
        const val BODY = "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"10\" height=\"10\"/></svg>"
    }
}
