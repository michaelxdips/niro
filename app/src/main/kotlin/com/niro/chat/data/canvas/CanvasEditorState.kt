package com.niro.chat.data.canvas

/**
 * Everything the canvas screen holds, as pure data with pure transitions.
 *
 * A document is loaded from [CanvasStore] and opened at its newest version. [draft] holds unsaved
 * edits: `null` means the editor shows the stored version verbatim, any string means the user changed
 * it and the next save will append a version instead of overwriting one.
 *
 * [selectionStart] and [selectionEnd] belong to the text currently on screen. Selecting another version
 * resets them, because the same offsets point at different text there and a quoted selection that
 * silently changed is exactly the lie this screen must not tell. Asking about a selection is refused
 * while the draft is dirty: the inline question quotes a stored version, and a question about
 * unsaved text has no version to quote.
 */
data class CanvasEditorState(
    val document: CanvasDocument,
    val selectedVersion: Int,
    val comparisonVersion: Int? = null,
    val selectionStart: Int = 0,
    val selectionEnd: Int = 0,
    val question: String = "",
    val draft: String? = null,
) {

    val current: CanvasVersion? get() = document.versions.firstOrNull { it.version == selectedVersion } ?: document.latest

    /** What the editor shows: the unsaved draft when there is one, else the stored version. */
    val body: String get() = draft ?: current?.text.orEmpty()

    val storedText: String get() = current?.text.orEmpty()

    val isDirty: Boolean get() = draft != null && draft != current?.text

    val nextVersion: Int get() = document.latestVersion + 1

    val comparison: CanvasVersion? get() = comparisonVersion?.let { wanted ->
        document.versions.firstOrNull { it.version == wanted }
    }

    /**
     * Diff from the comparison version to what is on screen, so the change view updates while the
     * user types instead of only after a save. `null` when there is nothing to compare.
     */
    val diff: CanvasDiff? get() {
        val from = comparison ?: return null
        if (from.version == selectedVersion && !isDirty) return null
        return diffCanvasText(from.text, body)
    }

    val selection: CanvasSelection? get() {
        val version = current ?: return null
        if (selectionEnd <= selectionStart || selectionEnd > body.length) return null
        return CanvasSelection(
            documentId = document.id,
            version = version.version,
            start = selectionStart,
            end = selectionEnd,
        )
    }

    /** The request Ask would send, or `null` while there is no selection to ask about. */
    val ask: CanvasAskResult? get() {
        val version = current ?: return null
        if (selection == null) return null
        if (isDirty) {
            return CanvasAskResult.Refused("Save this version before asking about a selection")
        }
        return buildSelectionAsk(version, selectionStart, selectionEnd, question)
    }

    /** True only when Ask would produce a prompt: a live control must never be a no-op. */
    val canAsk: Boolean get() = ask is CanvasAskResult.Ready

    fun canSelectVersion(version: Int): Boolean =
        version != current?.version && document.versions.any { it.version == version }

    fun selectVersion(version: Int): CanvasEditorState {
        if (isDirty || !canSelectVersion(version)) return this
        return copy(selectedVersion = version, selectionStart = 0, selectionEnd = 0, draft = null)
    }

    /** `null` stops comparing; an unknown version is ignored. */
    fun compareWith(version: Int?): CanvasEditorState {
        if (version == null) return copy(comparisonVersion = null)
        if (document.versions.none { it.version == version }) return this
        return copy(comparisonVersion = version)
    }

    fun withDraft(text: String): CanvasEditorState = copy(draft = text)

    /** Drops unsaved edits and shows the stored version again. */
    fun discardDraft(): CanvasEditorState = copy(draft = null, selectionStart = 0, selectionEnd = 0)

    /** Clamps a selection to the text on screen so a stale offset cannot point outside it. */
    fun withSelection(start: Int, end: Int): CanvasEditorState {
        val length = body.length
        val safeStart = start.coerceIn(0, length)
        val safeEnd = end.coerceIn(0, length)
        return copy(selectionStart = minOf(safeStart, safeEnd), selectionEnd = maxOf(safeStart, safeEnd))
    }

    fun withQuestion(text: String): CanvasEditorState = copy(question = text)

    /**
     * Reopens the editor after a save: [document] is the reloaded document (with the new version),
     * the newest version is selected and the draft is cleared.
     */
    fun saved(newDocument: CanvasDocument): CanvasEditorState = of(newDocument)

    companion object {
        /** Opens [document] at its newest version, comparing it with the previous one when it exists. */
        fun of(document: CanvasDocument): CanvasEditorState {
            val latest = document.latest
            val previous = document.versions.dropLast(1).lastOrNull()
            return CanvasEditorState(
                document = document,
                selectedVersion = latest?.version ?: 0,
                comparisonVersion = previous?.version,
            )
        }
    }
}
