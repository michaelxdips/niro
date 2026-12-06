package com.niro.chat.ui.chat

import androidx.compose.runtime.saveable.listSaver

internal data class MessageEditDraft(val messageId: String, val text: String) {
    fun target(turns: List<ChatTurn>, editableId: String?): ChatTurn? =
        turns.firstOrNull { it.id == messageId && it.id == editableId && it.role == ChatRole.USER }

    companion object {
        val Saver = listSaver<MessageEditDraft?, String>(
            save = { if (it == null) emptyList() else listOf(it.messageId, it.text) },
            restore = { if (it.size == 2) MessageEditDraft(it[0], it[1]) else null },
        )
    }
}

internal data class ComposerTextDraft(val text: String = "", val clearToken: Long? = null) {
    fun acknowledge(token: Long?): ComposerTextDraft =
        if (token == null || token == clearToken) this else ComposerTextDraft(clearToken = token)

    companion object {
        val Saver = listSaver<ComposerTextDraft, String>(
            save = { listOf(it.text, it.clearToken?.toString().orEmpty()) },
            restore = { ComposerTextDraft(it[0], it[1].toLongOrNull()) },
        )
    }
}
