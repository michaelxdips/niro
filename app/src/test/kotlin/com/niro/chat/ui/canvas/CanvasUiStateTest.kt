package com.niro.chat.ui.canvas

import com.niro.chat.data.canvas.CanvasAskResult
import com.niro.chat.data.canvas.CanvasDocument
import com.niro.chat.data.canvas.CanvasEditorState
import com.niro.chat.data.canvas.CanvasVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The canvas screen state without a device: which view is offered, what the header says, and the
 * exact rule that decides whether "Ask Niro to revise" can act.
 */
class CanvasUiStateTest {

    private fun editor(vararg texts: String): CanvasEditorState {
        val versions = texts.mapIndexed { index, text ->
            CanvasVersion(
                documentId = "notes",
                version = index + 1,
                text = text,
                savedAtEpochMs = 1_000L + index,
                byteSize = text.length.toLong(),
            )
        }
        return CanvasEditorState.of(CanvasDocument("notes", versions))
    }

    @Test
    fun theTwoViewsHaveDistinctLabels() {
        assertEquals("Document", CanvasView.DOCUMENT.label)
        assertEquals("Diff", CanvasView.DIFF.label)
        assertEquals(2, CanvasView.entries.size)
    }

    @Test
    fun loadingAndMissingAreDistinctHonestStates() {
        assertEquals("Loading notes...", documentStatusLine(CanvasDocumentState.Loading("notes")))
        assertEquals(
            "No saved version of notes yet.",
            documentStatusLine(CanvasDocumentState.Missing("notes")),
        )
        val ready = CanvasDocumentState.Ready(editor("one", "two"))
        assertTrue(documentStatusLine(ready).startsWith("v2 of v2"))
        assertEquals("notes", ready.documentId)
    }

    @Test
    fun versionSelectionDoesNotResetAnActiveVersionOrSilentlyDiscardEdits() {
        val clean = editor("first", "second").withSelection(1, 3).withQuestion("Why?")
        assertSame(clean, clean.selectVersion(2))
        assertSame(clean, clean.selectVersion(99))
        val dirty = clean.withDraft("working draft")
        assertSame(dirty, dirty.selectVersion(2))
        assertSame(dirty, dirty.selectVersion(1))

        val switched = dirty.discardDraft().selectVersion(1)
        assertEquals("first", switched.body)
        assertEquals(0, switched.selectionEnd)
        assertEquals("Why?", switched.question)
        assertFalse(switched.isDirty)
    }

    @Test
    fun aDirtyDraftIsNamedInTheHeader() {
        val state = editor("first")
        assertEquals("v1 of v1", versionLabel(state))
        assertTrue(versionLabel(state.withDraft("first and more")).endsWith(", unsaved edits"))
    }

    @Test
    fun askIsRefusedUntilTheSelectionAndTheQuestionAgree() {
        val state = editor("The quick brown fox")
        assertFalse("no selection", canAskForRevision(CanvasDocumentState.Ready(state), CanvasRevisionState.Idle))

        val selected = state.withSelection(4, 9)
        assertFalse(
            "no question yet",
            canAskForRevision(CanvasDocumentState.Ready(selected), CanvasRevisionState.Idle),
        )

        val asked = selected.withQuestion("Shorten this")
        assertTrue(canAskForRevision(CanvasDocumentState.Ready(asked), CanvasRevisionState.Idle))
        assertFalse(
            "a run is a single flight",
            canAskForRevision(CanvasDocumentState.Ready(asked), CanvasRevisionState.Running),
        )
        assertFalse(
            "a missing document cannot ask",
            canAskForRevision(CanvasDocumentState.Missing("notes"), CanvasRevisionState.Idle),
        )
    }

    @Test
    fun aDirtyDraftCannotAskAboutASavedSelection() {
        val asked = editor("The quick brown fox")
            .withSelection(4, 9)
            .withQuestion("Shorten this")
        val dirty = asked.withDraft("The quick brown fox jumped")
        val ready = CanvasDocumentState.Ready(dirty)
        assertFalse(dirty.canAsk)
        assertFalse(canAskForRevision(ready, CanvasRevisionState.Idle))
        assertTrue(askHint(dirty, CanvasRevisionState.Idle).contains("Save this version"))
    }

    @Test
    fun diffIsOnlyOfferedWithASecondVersion() {
        assertFalse(canCompare(editor("only")))
        assertTrue(canCompare(editor("first", "second")))
    }

    @Test
    fun theRevisionPromptCarriesTheWholeDocumentAndTheExactSelection() {
        val asked = editor("Alpha beta gamma")
            .withSelection(6, 10)
            .withQuestion("Make this word stronger")
        val ready = asked.ask as CanvasAskResult.Ready
        val prompt = revisionPrompt(asked, ready)

        assertTrue(prompt.contains("notes v1"))
        assertTrue(prompt.contains("Alpha beta gamma"))
        assertTrue(prompt.contains("beta"))
        assertTrue(prompt.contains("Make this word stronger"))
        assertTrue(prompt.contains("Return the complete revised document"))
    }

    @Test
    fun hintsReportRunFailureAndSavedVersion() {
        val state = editor("one")
        assertEquals(
            "Niro is revising the selection...",
            askHint(state, CanvasRevisionState.Running),
        )
        assertEquals(
            "Saved as v7",
            askHint(state, CanvasRevisionState.Appended(7)),
        )
        assertEquals(
            "No key",
            askHint(state, CanvasRevisionState.Failed("No key")),
        )
        assertTrue(askHint(state, CanvasRevisionState.Idle).contains("Select text"))
    }

    @Test
    fun aBlankOrFailedRevisionExplainsItself() {
        assertTrue(revisionFailure(null).contains("no text"))
        assertTrue(revisionFailure(IllegalStateException("key missing")).contains("key missing"))
        assertTrue(revisionFailure(RuntimeException()).contains("RuntimeException"))
    }
}
