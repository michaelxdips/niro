package com.niro.chat.data.canvas

/** A range inside one saved version. Offsets are UTF-16 indices, the same unit a Compose selection uses. */
data class CanvasSelection(
    val documentId: String,
    val version: Int,
    val start: Int,
    val end: Int,
) {
    val length: Int get() = end - start
}

sealed interface CanvasAskResult {
    data class Ready(val prompt: String, val selectedText: String) : CanvasAskResult
    data class Refused(val reason: String) : CanvasAskResult
}

/**
 * The inline "ask about this selection" request.
 *
 * The selected text is taken from [body] with the range, never from the caller: a selection that does
 * not exist in this version cannot be quoted, so the model is never asked about text the user is not
 * looking at. A blank question, a blank range or an out-of-range range is refused with a sentence the
 * UI can show next to a disabled Ask control, which is what keeps the control honest.
 */
fun buildSelectionAsk(
    documentId: String,
    version: Int,
    body: String,
    start: Int,
    end: Int,
    question: String,
): CanvasAskResult {
    val asked = question.trim()
    if (asked.isEmpty()) return CanvasAskResult.Refused("Write a question about the selection first")
    if (body.isEmpty()) return CanvasAskResult.Refused("This version has no text to select")
    if (start < 0 || end > body.length || start >= end) {
        return CanvasAskResult.Refused("The selection is empty or outside this version")
    }
    val selected = body.substring(start, end)
    if (selected.isBlank()) return CanvasAskResult.Refused("The selection has no text")
    val prompt = buildString {
        append("About this selection from ")
        append(documentId)
        append(" v")
        append(version)
        append(" (characters ")
        append(start)
        append(" to ")
        append(end)
        append("):\n\n\"\"\"\n")
        append(selected)
        append("\n\"\"\"\n\n")
        append(asked)
    }
    return CanvasAskResult.Ready(prompt = prompt, selectedText = selected)
}

/** Same request, bound to a stored version so the offsets are checked against the text actually saved. */
fun buildSelectionAsk(
    version: CanvasVersion,
    start: Int,
    end: Int,
    question: String,
): CanvasAskResult = buildSelectionAsk(
    documentId = version.documentId,
    version = version.version,
    body = version.text,
    start = start,
    end = end,
    question = question,
)
