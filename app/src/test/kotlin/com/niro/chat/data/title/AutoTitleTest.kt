package com.niro.chat.data.title

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The auto-title contract: useful text, and never a user's own rename overwritten. */
class AutoTitleTest {

    @Test
    fun `title uses the first line of the user message`() {
        assertEquals("Fix the login bug", deriveAutoTitle("Fix the login bug\n\nIt fails on Android"))
    }

    @Test
    fun `title strips markdown noise and fenced code`() {
        val title = deriveAutoTitle("# Plan\n\n```kotlin\nval x = 1\n```\nShip **it**")
        assertEquals("Plan", title)
    }

    @Test
    fun `a message that starts with a code fence falls through to the first prose line`() {
        val title = deriveAutoTitle("```kotlin\nval x = 1\n```\nShip **it**")
        assertEquals("Ship it", title)
    }

    @Test
    fun `long text is cut at a word boundary with an ellipsis`() {
        val title = deriveAutoTitle("This is a fairly long request that should not become a paragraph", maxChars = 24)
        assertEquals("This is a fairly long...", title)
    }

    @Test
    fun `blank input produces no title`() {
        assertNull(deriveAutoTitle("   \n\t "))
        assertNull(deriveAutoTitle("```\ncode only\n```"))
    }

    @Test
    fun `automation may claim an empty title`() {
        assertTrue(shouldApplyAutoTitle(null, previousAutoTitle = null))
        assertTrue(shouldApplyAutoTitle("  ", previousAutoTitle = null))
    }

    @Test
    fun `automation may replace only its own previous title`() {
        assertTrue(shouldApplyAutoTitle("Old auto title", previousAutoTitle = "Old auto title"))
        assertFalse(shouldApplyAutoTitle("My own name", previousAutoTitle = "Old auto title"))
    }

    @Test
    fun `automation never overwrites a user title when it has no previous auto title`() {
        assertFalse(shouldApplyAutoTitle("My conversation", previousAutoTitle = null))
    }
}
