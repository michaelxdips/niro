package com.niro.chat.ui.canvas

import com.niro.chat.data.canvas.CanvasAskResult
import com.niro.chat.data.canvas.CanvasEditorState

/** Which half of the canvas is on screen. Diff is only offered when a second version exists. */
enum class CanvasView(val label: String) {
    DOCUMENT("Document"),
    DIFF("Diff"),
}

/** Load state of the document behind "canvas/{documentId}". */
sealed interface CanvasDocumentState {
    val documentId: String

    data class Loading(override val documentId: String) : CanvasDocumentState

    /** The id parsed but no version is stored: a real answer, not an error. */
    data class Missing(override val documentId: String) : CanvasDocumentState

    data class Ready(val editor: CanvasEditorState) : CanvasDocumentState {
        override val documentId: String get() = editor.document.id
    }
}

/**
 * One revision call: a finished prompt in, the complete revised document out.
 *
 * The interface exists so the view model owns the store and the lifecycle while the composition
 * root owns the provider, credential and request shape. A missing provider is a refusal from the
 * caller, which surfaces as a failed revision, never as a silent no-op.
 */
fun interface CanvasReviser {
    suspend fun revise(prompt: String): String
}

/** What the last "Ask Niro to revise" did. */
sealed interface CanvasRevisionState {
    data object Idle : CanvasRevisionState
    data object Running : CanvasRevisionState
    data class Appended(val version: Int) : CanvasRevisionState
    data class Failed(val reason: String) : CanvasRevisionState
}

fun canvasEditor(state: CanvasDocumentState): CanvasEditorState? =
    (state as? CanvasDocumentState.Ready)?.editor

fun isRevising(revision: CanvasRevisionState): Boolean = revision is CanvasRevisionState.Running

/**
 * Ask is live only when the selection, the question and the saved version all agree and no revision
 * is already running. The screen uses this for the enabled flag, so the button is never a dead click.
 */
fun canAskForRevision(
    state: CanvasDocumentState,
    revision: CanvasRevisionState,
): Boolean {
    val editor = canvasEditor(state) ?: return false
    return editor.canAsk && !isRevising(revision)
}

/** Header line for the document under the title. */
fun documentStatusLine(state: CanvasDocumentState): String = when (state) {
    is CanvasDocumentState.Loading -> "Loading ${state.documentId}..."
    is CanvasDocumentState.Missing -> "No saved version of ${state.documentId} yet."
    is CanvasDocumentState.Ready -> versionLabel(state.editor)
}

fun versionLabel(editor: CanvasEditorState): String {
    val latest = editor.document.latestVersion
    val suffix = if (editor.isDirty) ", unsaved edits" else ""
    return "v${editor.selectedVersion} of v$latest$suffix"
}

/** The hint next to Ask: the selection size, the refusal, or the last revision outcome. */
fun askHint(editor: CanvasEditorState, revision: CanvasRevisionState): String = when (revision) {
    is CanvasRevisionState.Running -> "Niro is revising the selection..."
    is CanvasRevisionState.Failed -> revision.reason
    is CanvasRevisionState.Appended -> "Saved as v${revision.version}"
    is CanvasRevisionState.Idle -> {
        val selection = editor.selection
        when {
            selection == null -> "Select text in the canvas to revise it."
            editor.isDirty -> "Save this version before asking about a selection."
            editor.ask is CanvasAskResult.Refused -> (editor.ask as CanvasAskResult.Refused).reason
            else -> "${selection.length} characters selected"
        }
    }
}

/**
 * The revision prompt: the whole saved document plus the targeted request built from the selection.
 *
 * The model is asked for the full document because the answer is appended as a new version; a
 * partial reply would silently drop the rest of the text.
 */
fun revisionPrompt(editor: CanvasEditorState, ask: CanvasAskResult.Ready): String {
    val version = editor.current
    val number = version?.version ?: editor.selectedVersion
    val body = version?.text.orEmpty()
    return buildString {
        append("You are revising one saved document. Return the complete revised document and nothing else: ")
        append("no preamble, no explanation, no code fences, no commentary.\n\n")
        append("Document ")
        append(editor.document.id)
        append(" v")
        append(number)
        append(":\n<<<\n")
        append(body)
        append("\n>>>\n\nRequested change:\n")
        append(ask.prompt)
    }
}

/** Sentence for a revision that produced nothing usable. */
fun revisionFailure(error: Throwable?): String = when {
    error == null -> "The model returned no text, so no version was saved."
    else -> "The revision could not be generated: ${error.message ?: error::class.simpleName ?: "error"}"
}

/** Diff tab is reachable only when the document actually has another version to compare with. */
fun canCompare(editor: CanvasEditorState): Boolean = editor.document.versions.size > 1
