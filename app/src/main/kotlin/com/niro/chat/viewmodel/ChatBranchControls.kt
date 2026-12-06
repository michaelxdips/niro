package com.niro.chat.viewmodel

import com.niro.chat.data.branch.BranchRefusal
import com.niro.data.database.MessageEntity

/**
 * Which message the canonical edit may rewrite: the newest one the user wrote.
 *
 * The branch service refuses anything else, so the transcript offers "Edit" on exactly this row
 * instead of showing an action that would be declined after the editor was already opened.
 */
fun latestEditableUserMessageId(messages: List<MessageEntity>): String? =
    messages
        .filter { it.role.equals("USER", ignoreCase = true) }
        .maxWithOrNull(compareBy({ it.createdAtEpochMs }, { it.id }))
        ?.id

/**
 * A refusal in words the user can act on.
 *
 * Every branch operation returns a typed refusal instead of throwing; silently doing nothing was the
 * defect this table exists to prevent. Each sentence says what was refused and what to do instead.
 */
fun branchRefusalMessage(reason: BranchRefusal): String = when (reason) {
    BranchRefusal.MESSAGE_NOT_FOUND -> "that message is no longer in this conversation"
    BranchRefusal.CONVERSATION_NOT_FOUND -> "that conversation no longer exists"
    BranchRefusal.NOT_A_USER_MESSAGE -> "only your own messages can be edited"
    BranchRefusal.BLANK_TEXT -> "the edited message is empty"
    BranchRefusal.UNCHANGED_TEXT -> "the message was not changed"
    BranchRefusal.ACTIVE_RUN -> "still answering - stop it first"
    BranchRefusal.NOT_LATEST_USER_MESSAGE ->
        "only your newest message can be edited - rewind to it first to change an older one"
    BranchRefusal.CROSS_CONVERSATION -> "that message belongs to another conversation"
}

/**
 * The refusal to report before a branch operation touches the store, or null when it may proceed.
 * The service repeats this check inside its transaction; this copy exists so the UI can say why
 * without a database read first.
 */
fun busyRefusal(hasActiveRun: Boolean): String? =
    if (hasActiveRun) branchRefusalMessage(BranchRefusal.ACTIVE_RUN) else null
