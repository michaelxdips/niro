package com.niro.chat.ui.chat

import com.niro.chat.R

/** Known local refusals are translated at the UI boundary; unknown provider errors stay intact. */
internal fun chatErrorResource(message: String?): Int? = when (message) {
    "no provider configured" -> R.string.niro_error_no_provider
    "no model selected" -> R.string.niro_error_no_model
    "still answering - stop it first" -> R.string.niro_error_busy
    "attachment could not be read" -> R.string.niro_error_attachment_unreadable
    "this model cannot read attached documents without tools" -> R.string.niro_error_document_tools_required
    "local models are disabled or unavailable" -> R.string.niro_local_selection_unavailable
    "that message is no longer in this conversation" -> R.string.niro_error_message_missing
    "that conversation no longer exists" -> R.string.niro_error_conversation_missing
    "only your own messages can be edited" -> R.string.niro_error_only_user_edit
    "the edited message is empty" -> R.string.niro_error_edit_empty
    "the message was not changed" -> R.string.niro_error_edit_unchanged
    "only your newest message can be edited - rewind to it first to change an older one" -> R.string.niro_error_edit_latest
    "that message belongs to another conversation" -> R.string.niro_error_cross_conversation
    "the edit did not change this conversation" -> R.string.niro_error_edit_no_change
    "that message has no branch to show" -> R.string.niro_error_no_branch
    "nothing to rewind: that is already the last message" -> R.string.niro_error_nothing_to_rewind
    "the conversation could not be rewound" -> R.string.niro_error_rewind_failed
    "cannot retry this answer - run not found" -> R.string.niro_error_retry_missing
    else -> null
}

internal fun unavailableProviderId(message: String?): String? {
    val prefix = "provider "
    val suffix = " cannot send requests yet"
    if (message == null || !message.startsWith(prefix) || !message.endsWith(suffix)) return null
    if (message.length <= prefix.length + suffix.length) return null
    return message.substring(prefix.length, message.length - suffix.length).takeIf { it.isNotBlank() }
}
