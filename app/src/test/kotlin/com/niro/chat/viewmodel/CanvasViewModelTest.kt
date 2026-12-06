package com.niro.chat.viewmodel

import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.canvas.CanvasStore
import com.niro.chat.ui.canvas.CanvasDocumentState
import com.niro.chat.ui.canvas.CanvasReviser
import com.niro.chat.ui.canvas.CanvasRevisionState
import com.niro.chat.ui.canvas.CanvasView
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Canvas lifecycle through the view model: loading, appending a version, switching views, and the
 * revision that appends the model's answer or reports why it could not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CanvasViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var base: File
    private lateinit var store: CanvasStore

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        base = Files.createTempDirectory("canvas-viewmodel").toFile()
        store = CanvasStore(ArtifactSandbox(base))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        base.deleteRecursively()
    }

    private class RecordingReviser(private val answer: () -> String) : CanvasReviser {
        val prompts = mutableListOf<String>()
        override suspend fun revise(prompt: String): String {
            prompts += prompt
            return answer()
        }
    }

    private fun viewModel(
        documentId: String = "notes",
        reviser: CanvasReviser = RecordingReviser { "" },
        io: CoroutineDispatcher = dispatcher,
    ) = CanvasViewModel(store = store, documentId = documentId, reviser = reviser, io = io)

    private fun editorOf(viewModel: CanvasViewModel) =
        (viewModel.document.value as CanvasDocumentState.Ready).editor

    @Test
    fun `an unknown document id loads as missing, not as an error`() = runTest {
        val viewModel = viewModel(documentId = "absent")
        assertEquals(CanvasDocumentState.Missing("absent"), viewModel.document.value)
        assertEquals(CanvasRevisionState.Idle, viewModel.revision.value)
        assertEquals(CanvasView.DOCUMENT, viewModel.view.value)
    }

    @Test
    fun `an existing document opens at the newest version and compares with the previous one`() = runTest {
        store.save("notes", "one")
        store.save("notes", "two")

        val viewModel = viewModel()
        val editor = editorOf(viewModel)
        assertEquals(2, editor.selectedVersion)
        assertEquals(1, editor.comparisonVersion)
        assertEquals("two", editor.body)
        assertFalse(editor.isDirty)
    }

    @Test
    fun `a dirty version switch preserves editor state until explicitly discarded`() = runTest {
        store.save("notes", "one")
        store.save("notes", "two")
        val viewModel = viewModel()
        viewModel.changeDraft("unsaved")
        viewModel.changeSelection(0, 3)
        val draft = editorOf(viewModel)
        assertTrue(draft.isDirty)

        viewModel.selectVersion(2)
        viewModel.selectVersion(99)
        assertNull(viewModel.pendingTransition.value)
        assertEquals(draft, editorOf(viewModel))

        viewModel.selectVersion(1)
        assertEquals(CanvasDraftTransition.OpenVersion(1), viewModel.pendingTransition.value)
        viewModel.cancelTransition()
        assertNull(viewModel.pendingTransition.value)
        assertEquals(draft, editorOf(viewModel))

        viewModel.selectVersion(1)
        viewModel.discardAndContinue { error("No exit expected") }
        assertNull(viewModel.pendingTransition.value)
        assertEquals(1, editorOf(viewModel).selectedVersion)
        assertEquals("one", editorOf(viewModel).body)
        assertFalse(editorOf(viewModel).isDirty)
        assertEquals(0, editorOf(viewModel).selectionEnd)
        assertEquals(listOf(1, 2), store.versions("notes"))
    }

    @Test
    fun `save before switching reads the latest draft and waits for the append`() = runTest {
        store.save("notes", "one")
        store.save("notes", "two")
        val viewModel = viewModel(io = StandardTestDispatcher(dispatcher.scheduler))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.changeDraft("old unsaved value")
        viewModel.selectVersion(1)
        viewModel.changeDraft("actual current text")

        viewModel.saveAndContinue { error("No exit expected") }
        viewModel.saveAndContinue { error("No exit expected") }
        assertTrue(viewModel.saving.value)
        assertEquals(CanvasDraftTransition.OpenVersion(1), viewModel.pendingTransition.value)
        assertEquals(2, editorOf(viewModel).selectedVersion)
        assertEquals(listOf(1, 2), store.versions("notes"))

        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.saving.value)
        assertNull(viewModel.pendingTransition.value)
        assertEquals(1, editorOf(viewModel).selectedVersion)
        assertFalse(editorOf(viewModel).isDirty)
        assertEquals(listOf(1, 2, 3), store.versions("notes"))
        assertEquals("actual current text", store.read("notes", 3)!!.text)
    }

    @Test
    fun `dirty back can be cancelled, saved before leaving, or discarded`() = runTest {
        store.save("notes", "one")
        val viewModel = viewModel()
        var leaves = 0
        val leave: () -> Unit = { leaves++ }
        viewModel.changeDraft("keep this")

        viewModel.requestLeave(leave)
        assertEquals(CanvasDraftTransition.Leave, viewModel.pendingTransition.value)
        viewModel.cancelTransition()
        assertEquals(0, leaves)
        assertEquals("keep this", editorOf(viewModel).body)

        viewModel.requestLeave(leave)
        viewModel.saveAndContinue {
            assertEquals("keep this", store.read("notes", 2)!!.text)
            leave()
        }
        assertEquals(1, leaves)
        assertFalse(editorOf(viewModel).isDirty)

        viewModel.changeDraft("discard this")
        viewModel.requestLeave(leave)
        viewModel.discardAndContinue(leave)
        assertEquals(2, leaves)
        assertEquals("keep this", editorOf(viewModel).body)
        assertEquals(listOf(1, 2), store.versions("notes"))
    }

    @Test
    fun `saving appends a version instead of overwriting`() = runTest {
        store.save("notes", "one")
        val viewModel = viewModel()
        viewModel.changeDraft("one, revised")
        viewModel.saveVersion()

        assertEquals(listOf(1, 2), store.versions("notes"))
        assertEquals("one, revised", store.read("notes", 2)!!.text)
        assertEquals(2, editorOf(viewModel).selectedVersion)
        assertFalse(editorOf(viewModel).isDirty)
    }

    @Test
    fun `diff is only reachable once a second version exists`() = runTest {
        store.save("notes", "one")
        val viewModel = viewModel()
        viewModel.showView(CanvasView.DIFF)
        assertEquals("one version has nothing to compare", CanvasView.DOCUMENT, viewModel.view.value)

        viewModel.changeDraft("two")
        viewModel.saveVersion()
        viewModel.showView(CanvasView.DIFF)
        assertEquals(CanvasView.DIFF, viewModel.view.value)
        viewModel.toggleView()
        assertEquals(CanvasView.DOCUMENT, viewModel.view.value)
    }

    @Test
    fun `a revision sends the selection prompt and appends the answer as a version`() = runTest {
        store.save("notes", "Alpha beta gamma")
        val reviser = RecordingReviser { "Alpha delta gamma" }
        val viewModel = viewModel(reviser = reviser)
        viewModel.changeSelection(6, 10)
        viewModel.changeQuestion("Make this word stronger")

        viewModel.askToRevise()

        assertEquals(1, reviser.prompts.size)
        assertTrue(reviser.prompts.single().contains("Make this word stronger"))
        assertTrue(reviser.prompts.single().contains("Alpha beta gamma"))
        assertEquals(listOf(1, 2), store.versions("notes"))
        assertEquals("Alpha delta gamma", store.read("notes", 2)!!.text)
        assertEquals(CanvasRevisionState.Appended(2), viewModel.revision.value)
        assertEquals(2, editorOf(viewModel).selectedVersion)
    }

    @Test
    fun `a dirty draft cannot send a revision`() = runTest {
        store.save("notes", "Alpha beta gamma")
        val reviser = RecordingReviser { "changed" }
        val viewModel = viewModel(reviser = reviser)
        viewModel.changeSelection(6, 10)
        viewModel.changeQuestion("Shorten this")
        viewModel.changeDraft("Alpha beta gamma and more")

        viewModel.askToRevise()

        assertTrue(reviser.prompts.isEmpty())
        assertEquals(CanvasRevisionState.Idle, viewModel.revision.value)
        assertEquals(listOf(1), store.versions("notes"))
    }

    @Test
    fun `a failed model call leaves the stored versions untouched and says why`() = runTest {
        store.save("notes", "Alpha beta gamma")
        val viewModel = viewModel(reviser = RecordingReviser { throw IllegalStateException("no key") })
        viewModel.changeSelection(6, 10)
        viewModel.changeQuestion("Shorten this")

        viewModel.askToRevise()

        val revision = viewModel.revision.value
        assertTrue(revision is CanvasRevisionState.Failed)
        assertTrue((revision as CanvasRevisionState.Failed).reason.contains("no key"))
        assertEquals(listOf(1), store.versions("notes"))
        assertNull(viewModel.notice.value)
    }

    @Test
    fun `a blank answer is refused instead of appending an empty version`() = runTest {
        store.save("notes", "Alpha beta gamma")
        val viewModel = viewModel(reviser = RecordingReviser { "   " })
        viewModel.changeSelection(6, 10)
        viewModel.changeQuestion("Shorten this")

        viewModel.askToRevise()

        assertTrue(viewModel.revision.value is CanvasRevisionState.Failed)
        assertEquals(listOf(1), store.versions("notes"))
    }

    @Test
    fun `a second revision while one runs is ignored`() = runTest {
        store.save("notes", "Alpha beta gamma")
        val gate = CompletableDeferred<String>()
        var calls = 0
        val reviser = object : CanvasReviser {
            override suspend fun revise(prompt: String): String {
                calls++
                return gate.await()
            }
        }
        val viewModel = viewModel(reviser = reviser)
        viewModel.changeSelection(6, 10)
        viewModel.changeQuestion("Shorten this")

        viewModel.askToRevise()
        assertEquals(CanvasRevisionState.Running, viewModel.revision.value)
        viewModel.askToRevise()

        gate.complete("only once")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, calls)
        assertEquals(listOf(1, 2), store.versions("notes"))
    }

    @Test
    fun `a refused save reports the reason and keeps the draft without continuing`() = runTest {
        store.save("notes", "one")
        store.save("notes", "two")
        val viewModel = viewModel()
        val oversized = "x".repeat(CanvasStore.MAX_BYTES + 1)
        viewModel.changeDraft(oversized)
        viewModel.changeSelection(0, 5)
        val draft = editorOf(viewModel)

        viewModel.saveVersion()
        assertTrue(viewModel.notice.value.orEmpty().contains("kB"))
        assertEquals(draft, editorOf(viewModel))

        viewModel.selectVersion(1)
        viewModel.saveAndContinue { error("No exit expected") }
        assertTrue(viewModel.notice.value.orEmpty().contains("kB"))
        assertNull(viewModel.pendingTransition.value)
        assertEquals(draft, editorOf(viewModel))

        val leave: () -> Unit = { error("A refused save must not leave") }
        viewModel.requestLeave(leave)
        viewModel.saveAndContinue(leave)
        assertTrue(viewModel.notice.value.orEmpty().contains("kB"))
        assertNull(viewModel.pendingTransition.value)
        assertEquals(draft, editorOf(viewModel))
        assertEquals(listOf(1, 2), store.versions("notes"))
    }
}
