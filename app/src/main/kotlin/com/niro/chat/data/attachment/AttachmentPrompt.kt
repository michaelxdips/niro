package com.niro.chat.data.attachment

/**
 * The prompt-side half of document attachments.
 *
 * A document is not sent; one line naming its sandbox path is. The line is appended to the draft when
 * the chip is added and removed with the chip, so the user sees exactly what the model will read.
 */
object AttachmentPrompt {

    const val DOCUMENT_TOOLS_ERROR = "this model cannot read attached documents without tools"

    fun canSendDocuments(staged: List<StagedAttachment>, supportsTools: Boolean, text: String = ""): Boolean =
        supportsTools || (staged.none { it.kind == AttachmentKind.DOCUMENT } && text.lineSequence().none { line ->
            val value = line.trim()
            value.startsWith("Attachment: inbox/") && value.contains(" (use ") && value.endsWith(" on this path)")
        })

    fun line(staged: StagedAttachment): String? {
        val path = staged.sandboxPath ?: return null
        return AttachmentTypes.promptLine(path, staged.mimeType)
    }

    /** Appends any missing document line, keeps existing text and existing lines untouched. */
    fun append(draft: String, staged: List<StagedAttachment>): String {
        val lines = staged.mapNotNull(::line)
        if (lines.isEmpty()) return draft
        val missing = lines.filter { line -> draft.lineSequence().none { it.trim() == line } }
        if (missing.isEmpty()) return draft
        val prefix = if (draft.isBlank() || draft.endsWith("\n")) draft else "$draft\n"
        return prefix + missing.joinToString("\n")
    }

    /** Removes one exact line; every other byte of the draft survives. */
    fun removeLine(draft: String, line: String): String =
        draft.lines().filterNot { it.trim() == line }.joinToString("\n").trimEnd('\n')
}
