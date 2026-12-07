package com.niro.chat.data.portability

import androidx.room.withTransaction
import com.niro.data.database.ChatDao
import com.niro.data.database.ChatDatabase
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.RunEntity

/**
 * Room implementation of the portable store.
 *
 * It does two things and nothing else: read the tables into [PortableConversation]s, and write
 * [PortableConversation]s back with the *restore* statements from `data/database` (`PortableSql`),
 * which bind every column. The live-turn inserts are deliberately not used here, they derive status,
 * drop `errorCode` and reset `textVersion`, which would quietly rewrite the history this feature exists
 * to preserve.
 *
 * Import runs inside `withTransaction`, so a refused row (constraint, disk, cancellation) rolls back the
 * conversations, messages and Runs of that import together.
 */
class RoomPortableChatStore(private val database: ChatDatabase) : PortableChatStore {

    private val dao: ChatDao get() = database.chatDao()

    override suspend fun snapshot(): List<PortableConversation> = database.withTransaction {
        val messagesByConversation = dao.allMessages().groupBy(MessageEntity::conversationId)
        val runsByConversation = dao.allRuns().groupBy(RunEntity::conversationId)
        dao.allConversations().map { conversation ->
            PortableConversation(
                id = conversation.id,
                title = conversation.title,
                createdAtEpochMs = conversation.createdAtEpochMs,
                updatedAtEpochMs = conversation.updatedAtEpochMs,
                selectedBranchId = conversation.selectedBranchId,
                messages = messagesByConversation[conversation.id].orEmpty().map { message ->
                    PortableMessage(
                        id = message.id,
                        parentMessageId = message.parentMessageId,
                        branchId = message.branchId,
                        role = message.role,
                        content = message.content,
                        reasoning = message.reasoning,
                        finalizedAtEpochMs = message.finalizedAtEpochMs,
                        createdAtEpochMs = message.createdAtEpochMs,
                        runId = message.runId,
                        status = message.status,
                        errorCode = message.errorCode,
                        textVersion = message.textVersion,
                    )
                },
                runs = runsByConversation[conversation.id].orEmpty().map { run ->
                    PortableRun(
                        id = run.id,
                        userMessageId = run.userMessageId,
                        assistantMessageId = run.assistantMessageId,
                        providerId = run.providerId,
                        modelId = run.modelId,
                        state = run.state,
                        startedAtEpochMs = run.startedAtEpochMs,
                        endedAtEpochMs = run.endedAtEpochMs,
                        errorCode = run.errorCode,
                    )
                },
            )
        }
    }

    override suspend fun storedIds(): StoredIds = database.withTransaction {
        StoredIds(
            conversations = dao.conversationIds().toSet(),
            messages = dao.messageIds().toSet(),
            runs = dao.runIds().toSet(),
        )
    }

    override suspend fun write(conversations: List<PortableConversation>) {
        database.withTransaction {
            conversations.forEach { conversation ->
                dao.insertConversationRestored(
                    ConversationEntity(
                        id = conversation.id,
                        title = conversation.title,
                        createdAtEpochMs = conversation.createdAtEpochMs,
                        updatedAtEpochMs = conversation.updatedAtEpochMs,
                        selectedBranchId = conversation.selectedBranchId,
                    ),
                )
                conversation.messages.forEach { message ->
                    dao.insertMessageRestored(
                        id = message.id,
                        conversationId = conversation.id,
                        parentMessageId = message.parentMessageId,
                        branchId = message.branchId,
                        role = message.role,
                        content = message.content,
                        reasoning = message.reasoning,
                        finalizedAtEpochMs = message.finalizedAtEpochMs,
                        createdAtEpochMs = message.createdAtEpochMs,
                        runId = message.runId,
                        status = message.status,
                        errorCode = message.errorCode,
                        textVersion = message.textVersion,
                    )
                }
                conversation.runs.forEach { run ->
                    dao.insertRunRestored(
                        id = run.id,
                        conversationId = conversation.id,
                        userMessageId = run.userMessageId,
                        assistantMessageId = run.assistantMessageId,
                        providerId = run.providerId,
                        modelId = run.modelId,
                        state = run.state,
                        startedAtEpochMs = run.startedAtEpochMs,
                        endedAtEpochMs = run.endedAtEpochMs,
                        errorCode = run.errorCode,
                        // Archived Runs are terminal (the importer refuses anything else), and a terminal
                        // Run owns no active slot. Written explicitly so a restore cannot resurrect one.
                        activeSlot = null,
                    )
                }
            }
        }
    }
}
