package com.niro.chat.data.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Version diff. The assertions check counts, line numbers and kinds, which is what the UI renders:
 * a wrong line number here would point the user at the wrong line.
 */
class CanvasDiffTest {

    @Test
    fun `an inserted line is one addition with only a new line number`() {
        val diff = diffCanvasText("a\nb\nc", "a\nb\nX\nc")

        assertEquals(1, diff.added)
        assertEquals(0, diff.removed)
        assertFalse(diff.truncated)
        assertEquals("+1 -0", diff.summary)
        val inserted = diff.lines.single { it.kind == CanvasDiffKind.ADDED }
        assertEquals("X", inserted.text)
        assertEquals(3, inserted.newLine)
        assertNull("an added line has no old position", inserted.oldLine)
        assertEquals(
            listOf(1, 2, 4),
            diff.lines.filter { it.kind == CanvasDiffKind.UNCHANGED }.map { it.newLine },
        )
    }

    @Test
    fun `a deleted line is one removal with only an old line number`() {
        val diff = diffCanvasText("a\nb\nc", "a\nc")

        assertEquals(0, diff.added)
        assertEquals(1, diff.removed)
        val removed = diff.lines.single { it.kind == CanvasDiffKind.REMOVED }
        assertEquals("b", removed.text)
        assertEquals(2, removed.oldLine)
        assertNull(removed.newLine)
    }

    @Test
    fun `a rewritten line is a removal plus an addition at the same position`() {
        val diff = diffCanvasText("title\nold body", "title\nnew body")

        assertEquals(1, diff.added)
        assertEquals(1, diff.removed)
        assertEquals(
            listOf(CanvasDiffKind.UNCHANGED, CanvasDiffKind.REMOVED, CanvasDiffKind.ADDED),
            diff.lines.map { it.kind },
        )
        assertEquals(2, diff.lines[1].oldLine)
        assertEquals(2, diff.lines[2].newLine)
    }

    @Test
    fun `identical text reports no change`() {
        val diff = diffCanvasText("same\nlines", "same\nlines")

        assertEquals(0, diff.added)
        assertEquals(0, diff.removed)
        assertFalse(diff.hasChanges)
        assertTrue(diff.lines.all { it.kind == CanvasDiffKind.UNCHANGED })
    }

    @Test
    fun `an empty original is all additions`() {
        val diff = diffCanvasText("", "one\ntwo")

        assertEquals(2, diff.added)
        assertEquals(0, diff.removed)
        assertEquals(listOf(1, 2), diff.lines.map { it.newLine })
    }

    @Test
    fun `both sides above the alignment cap produce a labelled coarse diff`() {
        val diff = diffCanvasText("old\n".repeat(MAX_DIFF_LINES + 1), "new\n".repeat(MAX_DIFF_LINES + 1))

        assertTrue(diff.truncated)
        assertTrue(diff.summary.startsWith("too large to align"))
        assertTrue(diff.lines.all { it.kind != CanvasDiffKind.UNCHANGED })
    }

    @Test
    fun `line numbers start at one`() {
        val diff = diffCanvasText("first", "first\nsecond")

        assertEquals(1, diff.lines.first { it.kind == CanvasDiffKind.UNCHANGED }.oldLine)
        assertEquals(1, diff.lines.first { it.kind == CanvasDiffKind.UNCHANGED }.newLine)
        assertEquals(2, diff.lines.first { it.kind == CanvasDiffKind.ADDED }.newLine)
    }
}
