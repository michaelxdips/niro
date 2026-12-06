package com.niro.chat.data.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Inline selection ask: the prompt quotes the text at the chosen offsets and nothing else, and every
 * state where Ask would be a no-op is refused with a sentence.
 */
class CanvasSelectionAskTest {

    private val body = "alpha beta gamma"

    @Test
    fun `the prompt quotes exactly the selected range`() {
        val result = buildSelectionAsk("notes", 2, body, 6, 10, "explain this") as CanvasAskResult.Ready

        assertEquals("beta", result.selectedText)
        assertTrue(result.prompt.contains("About this selection from notes v2 (characters 6 to 10):"))
        assertTrue(result.prompt.contains("\"\"\"\nbeta\n\"\"\""))
        assertTrue(result.prompt.contains("explain this"))
        assertFalse("text outside the range must not be quoted", result.prompt.contains("alpha"))
        assertFalse(result.prompt.contains("gamma"))
    }

    @Test
    fun `a range outside the version is refused`() {
        assertTrue(buildSelectionAsk("notes", 1, body, -1, 4, "q") is CanvasAskResult.Refused)
        assertTrue(buildSelectionAsk("notes", 1, body, 0, body.length + 1, "q") is CanvasAskResult.Refused)
        assertTrue(buildSelectionAsk("notes", 1, body, 5, 5, "q") is CanvasAskResult.Refused)
        assertTrue(buildSelectionAsk("notes", 1, body, 9, 3, "q") is CanvasAskResult.Refused)
        assertTrue(buildSelectionAsk("notes", 1, "", 0, 0, "q") is CanvasAskResult.Refused)
    }

    @Test
    fun `a blank question or a blank selection is refused`() {
        assertTrue(buildSelectionAsk("notes", 1, body, 0, 5, "   ") is CanvasAskResult.Refused)
        assertTrue(
            buildSelectionAsk("notes", 1, "a    b", 1, 5, "q") is CanvasAskResult.Refused,
        )
    }

    @Test
    fun `the stored version overload reads the same text`() {
        val version = CanvasVersion("notes", 3, body, savedAtEpochMs = 1L, byteSize = body.length.toLong())

        val result = buildSelectionAsk(version, 0, 5, "what is this") as CanvasAskResult.Ready

        assertEquals("alpha", result.selectedText)
        assertTrue(result.prompt.contains("notes v3"))
    }

    @Test
    fun `opening a document selects the newest version and compares it with the previous`() {
        val document = CanvasDocument(
            id = "notes",
            versions = listOf(
                CanvasVersion("notes", 1, "first", 1L, 5L),
                CanvasVersion("notes", 2, "second", 2L, 6L),
                CanvasVersion("notes", 3, "third", 3L, 5L),
            ),
        )

        val state = CanvasEditorState.of(document)

        assertEquals(3, state.selectedVersion)
        assertEquals("third", state.body)
        assertEquals(2, state.comparisonVersion)
        assertEquals(1, state.diff!!.added)
        assertEquals(1, state.diff!!.removed)
    }

    @Test
    fun `switching version clears a selection that belonged to the old text`() {
        val document = CanvasDocument(
            id = "notes",
            versions = listOf(
                CanvasVersion("notes", 1, "alpha beta", 1L, 10L),
                CanvasVersion("notes", 2, "gamma delta", 2L, 11L),
            ),
        )
        val state = CanvasEditorState.of(document).withSelection(0, 5)

        assertTrue(state.selection != null)

        val switched = state.selectVersion(1)

        assertNull(switched.selection)
        assertEquals(0, switched.selectionStart)
        assertEquals("alpha beta", switched.body)
    }

    @Test
    fun `ask is live only with a selection and a question`() {
        val document = CanvasDocument("notes", listOf(CanvasVersion("notes", 1, body, 1L, 16L)))
        val opened = CanvasEditorState.of(document)

        assertFalse("no selection yet", opened.canAsk)
        val selected = opened.withSelection(0, 5)
        assertFalse("no question yet", selected.canAsk)
        assertTrue(selected.withQuestion("what does this mean?").canAsk)
    }

    @Test
    fun `a selection is clamped to the current body and normalised`() {
        val document = CanvasDocument("notes", listOf(CanvasVersion("notes", 1, body, 1L, 16L)))

        val reversed = CanvasEditorState.of(document).withSelection(9, 3)
        assertEquals(3, reversed.selectionStart)
        assertEquals(9, reversed.selectionEnd)

        val beyond = CanvasEditorState.of(document).withSelection(0, 999)
        assertEquals(body.length, beyond.selectionEnd)
        assertTrue(beyond.selection != null)
    }

    @Test
    fun `an unknown version is ignored instead of blanking the screen`() {
        val document = CanvasDocument("notes", listOf(CanvasVersion("notes", 1, body, 1L, 16L)))
        val state = CanvasEditorState.of(document)

        assertEquals(1, state.selectVersion(7).selectedVersion)
        assertNull(state.compareWith(7).comparisonVersion)
        assertNull("there is no previous version to compare", state.diff)
    }

    @Test
    fun `a dirty draft blocks the inline ask until it is saved`() {
        val document = CanvasDocument(
            id = "notes",
            versions = listOf(
                CanvasVersion("notes", 1, "alpha beta", 1L, 10L),
                CanvasVersion("notes", 2, "gamma delta", 2L, 11L),
            ),
        )
        val selected = CanvasEditorState.of(document)
            .withQuestion("what changed?")
            .withSelection(0, 5)
        assertTrue(selected.canAsk)

        val dirty = selected.withDraft("gamma epsilon")

        assertTrue(dirty.isDirty)
        assertFalse(dirty.canAsk)
        val refusal = dirty.ask as CanvasAskResult.Refused
        assertTrue(refusal.reason.contains("Save this version"))
        assertEquals(3, dirty.nextVersion)
    }

    @Test
    fun `the diff follows the draft while typing`() {
        val document = CanvasDocument(
            id = "notes",
            versions = listOf(
                CanvasVersion("notes", 1, "alpha", 1L, 5L),
                CanvasVersion("notes", 2, "alpha beta", 2L, 10L),
            ),
        )
        val state = CanvasEditorState.of(document)

        assertEquals(1, state.diff!!.added)

        val typed = state.withDraft("alpha beta gamma")

        assertEquals(1, typed.diff!!.added)
        assertEquals(1, typed.diff!!.removed)
        assertEquals("alpha beta gamma", typed.diff!!.lines.single { it.kind == CanvasDiffKind.ADDED }.text)
    }
}
