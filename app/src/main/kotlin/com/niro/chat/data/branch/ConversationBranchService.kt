package com.niro.chat.data.branch

import androidx.room.withTransaction
import com.niro.data.database.ChatDatabase
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.MessageStatus
import java.util.UUID

/** Why a branch operation was refused. Every refusal is a typed value, never an exception. */
enum class BranchRefusal {
    MESSAGE_NOT_FOUND,
    CONVERSATION_NOT_FOUND,
    NOT_A_USER_MESSAGE,
    BLANK_TEXT,
    UNCHANGED_TEXT,
    ACTIVE_RUN,
    NOT_LATEST_USER_MESSAGE,
    CROSS_CONVERSATION,
}

sealed interface BranchResult {
    data class Edited(
        val messageId: String,
        val parentMessageId: String?,
        val branchId: String,
        val replacedMessageId: String?,
        val removedMessages: Int,
    ) : BranchResult

    data class Rewound(val removedMessages: Int) : BranchResult

    data class Forked(val conversationId: String, val copiedMessages: Int) : BranchResult

    data class Refused(val reason: BranchRefusal) : BranchResult
}

/**
 * Branch, edit, rewind and fork over the existing message columns.
 *
 * No schema change: a branch is a `branchId` value on rows, a sibling is a row sharing
 * `parentMessageId`, and the active branch is `conversations.selectedBranchId`. Two operations exist
 * on purpose:
 *
 * - [editUserMessage] is the canonical edit: the conversation's tail is replaced in one transaction,
 *   so the transcript (which is not branch-filtered) never renders two versions of the same question.
 *   It only accepts the newest user message; editing history below the tail goes through
 *   [rewindAfter] and then a fresh send.
 * - [branchUserMessage] is the non-destructive alternative that keeps the old tail. It writes a
 *   sibling row and selects the new branch; the transcript must filter user siblings to show only the
 *   selected one, which is the integration point reported to the UI owner.
 *
 * Every mutating call refuses while a Run is active: rewriting the tail under a live stream would
 * orphan the run's finalized message and leave the conversation unable to generate again.
 */
class ConversationBranchService(
    private val database: ChatDatabase,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {

    private val dao get() = database.chatDao()

    /** `< 1 / 2 >` position for one message, or null when it has no sibling group. */
    suspend fun position(conversationId: String, messageId: String): BranchPosition? {
        val messages = dao.messagesOnce(conversationId)
        return branchPosition(messages, messageId)
    }

    /** Records [messageId]'s branch as the conversation's visible branch. */
    suspend fun selectMessageBranch(conversationId: String, messageId: String): Boolean {
        val message = dao.messageById(messageId) ?: return false
        if (message.conversationId != conversationId) return false
        dao.selectBranch(conversationId, message.branchId)
        return true
    }

    /** The visible chain of a conversation, oldest first. Read-only projection for the transcript. */
    suspend fun visiblePath(conversationId: String): List<MessageEntity> {
        val conversation = dao.conversation(conversationId) ?: return emptyList()
        return resolveBranchPath(dao.messagesOnce(conversationId), conversation.selectedBranchId)
    }

    /**
     * Replaces the newest user message and drops the answer that followed it, in one transaction.
     *
     * @return [BranchResult.Edited] with the new row and how many rows the replacement removed.
     */
    suspend fun editUserMessage(messageId: String, newText: String, nowEpochMs: Long): BranchResult {
        val message = dao.messageById(messageId) ?: return BranchResult.Refused(BranchRefusal.MESSAGE_NOT_FOUND)
        if (!message.role.equals("USER", ignoreCase = true)) {
            return BranchResult.Refused(BranchRefusal.NOT_A_USER_MESSAGE)
        }
        val replacement = newText.trim()
        if (replacement.isEmpty()) return BranchResult.Refused(BranchRefusal.BLANK_TEXT)
        if (replacement == message.content) return BranchResult.Refused(BranchRefusal.UNCHANGED_TEXT)

        val conversationId = message.conversationId
        if (dao.activeRuns(conversationId).isNotEmpty()) return BranchResult.Refused(BranchRefusal.ACTIVE_RUN)
        val messages = dao.messagesOnce(conversationId)
        if (!isLatestUserMessage(messages, messageId)) {
            return BranchResult.Refused(BranchRefusal.NOT_LATEST_USER_MESSAGE)
        }
        if (wouldCycle(messages, messageId, message.parentMessageId)) {
            return BranchResult.Refused(BranchRefusal.MESSAGE_NOT_FOUND)
        }

        val before = messages.size
        val newMessageId = newId()
        val createdAt = dao.maxMessageCreatedAt(conversationId) + 1
        database.withTransaction {
            dao.insertMessageRow(
                id = newMessageId,
                conversationId = conversationId,
                parentMessageId = message.parentMessageId,
                branchId = message.branchId,
                role = message.role,
                content = replacement,
                reasoning = null,
                finalizedAtEpochMs = nowEpochMs,
                createdAtEpochMs = createdAt,
                runId = null,
            )
            dao.deleteMessageSubtree(messageId)
            dao.touchConversation(conversationId, nowEpochMs)
        }
        val after = dao.messageCount(conversationId)
        return BranchResult.Edited(
            messageId = newMessageId,
            parentMessageId = message.parentMessageId,
            branchId = message.branchId,
            replacedMessageId = messageId,
            removedMessages = (before + 1 - after).coerceAtLeast(0),
        )
    }

    /**
     * Keeps the original message and adds the edited text as a sibling on a new branch.
     *
     * This is the "edit and compare" path. It deliberately does not delete anything, so the answer it
     * replaced remains readable from the branch it belonged to.
     */
    suspend fun branchUserMessage(messageId: String, newText: String, nowEpochMs: Long): BranchResult {
        val message = dao.messageById(messageId) ?: return BranchResult.Refused(BranchRefusal.MESSAGE_NOT_FOUND)
        if (!message.role.equals("USER", ignoreCase = true)) {
            return BranchResult.Refused(BranchRefusal.NOT_A_USER_MESSAGE)
        }
        val replacement = newText.trim()
        if (replacement.isEmpty()) return BranchResult.Refused(BranchRefusal.BLANK_TEXT)
        if (replacement == message.content) return BranchResult.Refused(BranchRefusal.UNCHANGED_TEXT)

        val conversationId = message.conversationId
        if (dao.activeRuns(conversationId).isNotEmpty()) return BranchResult.Refused(BranchRefusal.ACTIVE_RUN)

        val branchId = newBranchId("edit", newId().take(8))
        val newMessageId = newId()
        val createdAt = dao.maxMessageCreatedAt(conversationId) + 1
        database.withTransaction {
            dao.insertMessageRow(
                id = newMessageId,
                conversationId = conversationId,
                parentMessageId = message.parentMessageId,
                branchId = branchId,
                role = message.role,
                content = replacement,
                reasoning = null,
                finalizedAtEpochMs = nowEpochMs,
                createdAtEpochMs = createdAt,
                runId = null,
            )
            dao.selectBranch(conversationId, branchId)
            dao.touchConversation(conversationId, nowEpochMs)
        }
        return BranchResult.Edited(
            messageId = newMessageId,
            parentMessageId = message.parentMessageId,
            branchId = branchId,
            replacedMessageId = null,
            removedMessages = 0,
        )
    }

    /** Drops everything after [messageId] (its children and their subtrees), keeping the message. */
    suspend fun rewindAfter(messageId: String, nowEpochMs: Long): BranchResult {
        val message = dao.messageById(messageId) ?: return BranchResult.Refused(BranchRefusal.MESSAGE_NOT_FOUND)
        val conversationId = message.conversationId
        if (dao.activeRuns(conversationId).isNotEmpty()) return BranchResult.Refused(BranchRefusal.ACTIVE_RUN)

        val messages = dao.messagesOnce(conversationId)
        val children = childIds(messages, messageId)
        if (children.isEmpty()) return BranchResult.Rewound(0)
        val before = messages.size
        database.withTransaction {
            children.forEach { child -> dao.deleteMessageSubtree(child) }
            dao.touchConversation(conversationId, nowEpochMs)
        }
        return BranchResult.Rewound((before - dao.messageCount(conversationId)).coerceAtLeast(0))
    }

    /**
     * Copies a conversation and its full row set into [newConversationId].
     *
     * Rows keep their branch ids and status; parent links are remapped to the new ids; `runId` is
     * cleared because a Run belongs to the conversation that produced it. The copy is one transaction,
     * so a refused row leaves no half-forked conversation behind.
     */
    suspend fun forkConversation(
        sourceConversationId: String,
        newConversationId: String,
        title: String?,
        nowEpochMs: Long,
    ): BranchResult {
        val source = dao.conversation(sourceConversationId)
            ?: return BranchResult.Refused(BranchRefusal.CONVERSATION_NOT_FOUND)
        if (dao.activeRuns(sourceConversationId).isNotEmpty()) {
            return BranchResult.Refused(BranchRefusal.ACTIVE_RUN)
        }
        if (newConversationId == sourceConversationId) {
            return BranchResult.Refused(BranchRefusal.CROSS_CONVERSATION)
        }
        val messages = dao.messagesOnce(sourceConversationId)
        val remapped = messages.associate { it.id to newId() }
        val forkTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: source.title?.let { "$it (fork)" }
            ?: "Fork"

        database.withTransaction {
            dao.insertConversation(
                ConversationEntity(
                    id = newConversationId,
                    title = forkTitle,
                    createdAtEpochMs = nowEpochMs,
                    updatedAtEpochMs = nowEpochMs,
                    selectedBranchId = source.selectedBranchId,
                    projectId = source.projectId,
                ),
            )
            messages.forEach { message ->
                dao.insertMessageRestored(
                    id = remapped.getValue(message.id),
                    conversationId = newConversationId,
                    parentMessageId = message.parentMessageId?.let(remapped::get),
                    branchId = message.branchId,
                    role = message.role,
                    content = message.content,
                    reasoning = message.reasoning,
                    finalizedAtEpochMs = message.finalizedAtEpochMs,
                    createdAtEpochMs = message.createdAtEpochMs,
                    runId = null,
                    status = if (MessageStatus.isTerminal(message.status)) message.status else MessageStatus.CANCELLED,
                    errorCode = message.errorCode,
                    textVersion = message.textVersion,
                )
            }
        }
        return BranchResult.Forked(conversationId = newConversationId, copiedMessages = messages.size)
    }
}
