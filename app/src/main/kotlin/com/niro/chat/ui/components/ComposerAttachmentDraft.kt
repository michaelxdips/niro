package com.niro.chat.ui.components

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment

internal data class ComposerAttachmentDraft(
    val staged: List<StagedAttachment> = emptyList(),
    val promptAdditions: List<StagedAttachment> = emptyList(),
    val picks: List<PendingMediaPick> = emptyList(),
    val clearToken: Long? = null,
) {
    val pendingPick get() = picks.firstOrNull()

    fun addStaged(incoming: List<StagedAttachment>): ComposerAttachmentDraft {
        val unique = (staged + incoming).distinctBy { it.kind to it.token }
        return copy(staged = unique, promptAdditions = promptAdditions +
            unique.filter { it.kind == AttachmentKind.DOCUMENT && it !in staged })
    }

    fun consumePromptAdditions(): ComposerAttachmentDraft = copy(promptAdditions = emptyList())
    fun enqueue(pick: PendingMediaPick): ComposerAttachmentDraft = copy(picks = picks + pick)
    fun dismiss(pick: PendingMediaPick): ComposerAttachmentDraft =
        if (pendingPick !== pick) this else copy(picks = picks.drop(1))

    fun acknowledge(token: Long?): ComposerAttachmentDraft =
        if (token == null || token == clearToken) this else copy(
            staged = emptyList(), promptAdditions = emptyList(), clearToken = token,
        )
}
