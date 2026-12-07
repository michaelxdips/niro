package com.niro.data.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversation(conversation: ConversationEntity)

    /**
     * Inserts one message. The SQL decides the row status ([ChatSql.INSERT_MESSAGE]); the entity's own
     * [MessageEntity.status] is ignored on insert so a caller cannot claim "complete" for a row it is
     * about to stream into.
     */
    suspend fun insertMessage(message: MessageEntity) = insertMessageRow(
        id = message.id,
        conversationId = message.conversationId,
        parentMessageId = message.parentMessageId,
        branchId = message.branchId,
        role = message.role,
        content = message.content,
        reasoning = message.reasoning,
        finalizedAtEpochMs = message.finalizedAtEpochMs,
        createdAtEpochMs = message.createdAtEpochMs,
        runId = message.runId,
    )

    @Query(ChatSql.INSERT_MESSAGE)
    suspend fun insertMessageRow(
        id: String,
        conversationId: String,
        parentMessageId: String?,
        branchId: String,
        role: String,
        content: String,
        reasoning: String?,
        finalizedAtEpochMs: Long?,
        createdAtEpochMs: Long,
        runId: String?,
    )

    /**
     * Inserts one Run. The active slot is derived from [RunEntity.state] in SQL
     * ([ChatSql.INSERT_RUN]), so the unique index `(conversationId, activeSlot)` is the actual
     * enforcement of "one non-terminal Run per conversation" and not a Kotlin convention.
     */
    suspend fun insertRun(run: RunEntity) = insertRunRow(
        id = run.id,
        conversationId = run.conversationId,
        userMessageId = run.userMessageId,
        assistantMessageId = run.assistantMessageId,
        providerId = run.providerId,
        modelId = run.modelId,
        state = run.state,
        startedAtEpochMs = run.startedAtEpochMs,
        endedAtEpochMs = run.endedAtEpochMs,
        errorCode = run.errorCode,
    )

    @Query(ChatSql.INSERT_RUN)
    suspend fun insertRunRow(
        id: String,
        conversationId: String,
        userMessageId: String,
        assistantMessageId: String,
        providerId: String,
        modelId: String,
        state: String,
        startedAtEpochMs: Long,
        endedAtEpochMs: Long?,
        errorCode: String?,
    )

    /**
     * Writes the Run's state and, in the same transaction, derives the message status from it and
     * frees the active slot when the Run goes terminal. Writing the whole entity (the previous
     * behaviour) let a caller persist a terminal state while still holding slot 1.
     */
    @Transaction
    suspend fun updateRun(run: RunEntity) {
        updateRunState(run.id, run.state, run.endedAtEpochMs, run.errorCode)
        if (run.state in RunStateSql.TERMINAL_STATES) syncMessageStatus(run.id, run.state)
    }

    @Query(ChatSql.UPDATE_RUN_STATE)
    suspend fun updateRunState(runId: String, state: String, endedAtEpochMs: Long?, errorCode: String?): Int

    @Query(ChatSql.SYNC_MESSAGE_STATUS)
    suspend fun syncMessageStatus(runId: String, state: String): Int

    @Query("UPDATE conversations SET title = :title, updatedAtEpochMs = :nowEpochMs WHERE id = :conversationId")
    suspend fun renameConversation(conversationId: String, title: String, nowEpochMs: Long)

    @Query("UPDATE conversations SET updatedAtEpochMs = :nowEpochMs WHERE id = :conversationId")
    suspend fun touchConversation(conversationId: String, nowEpochMs: Long)

    @Query("UPDATE conversations SET selectedBranchId = :branchId WHERE id = :conversationId")
    suspend fun selectBranch(conversationId: String, branchId: String)

    @Transaction
    suspend fun deleteConversation(conversationId: String) {
        deleteRunsForConversation(conversationId)
        deleteMessagesForConversation(conversationId)
        deleteConversationRow(conversationId)
    }

    @Query(ChatSql.DELETE_RUNS_FOR_CONVERSATION)
    suspend fun deleteRunsForConversation(conversationId: String)

    @Query(ChatSql.DELETE_MESSAGES_FOR_CONVERSATION)
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query(ChatSql.DELETE_CONVERSATION_ROW)
    suspend fun deleteConversationRow(conversationId: String)

    @Query(ChatSql.DELETE_MESSAGE)
    suspend fun deleteMessage(messageId: String)

    /**
     * Removes a message together with every answer that hangs off it, then removes any Run that no
     * longer owns a message (an orphan Run would keep the conversation's active slot taken). Deleting
     * an id that does not exist changes nothing.
     */
    @Transaction
    suspend fun deleteMessageSubtree(messageId: String) {
        val root = messageById(messageId) ?: return
        deleteMessageSubtreeRows(messageId)
        deleteRunsWithoutMessages(root.conversationId)
    }

    @Query(ChatSql.DELETE_MESSAGE_SUBTREE)
    suspend fun deleteMessageSubtreeRows(rootId: String): Int

    @Query(ChatSql.MESSAGE_BY_ID)
    suspend fun messageById(messageId: String): MessageEntity?

    /**
     * Highest message timestamp in a conversation. Callers use it to keep insertion order
     * strictly increasing even when two rows land in the same millisecond, which is what makes
     * "newest answer" deterministic rather than a UUID tie-break.
     */
    @Query("SELECT COALESCE(MAX(createdAtEpochMs), 0) FROM messages WHERE conversationId = :conversationId")
    suspend fun maxMessageCreatedAt(conversationId: String): Long

    @Query(ChatSql.DELETE_RUNS_WITHOUT_MESSAGES)
    suspend fun deleteRunsWithoutMessages(conversationId: String): Int

    @Query("SELECT * FROM conversations ORDER BY updatedAtEpochMs DESC")
    fun conversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY updatedAtEpochMs DESC")
    suspend fun conversationsOnce(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE title LIKE '%' || :query || '%' ORDER BY updatedAtEpochMs DESC")
    suspend fun searchConversations(query: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    suspend fun conversation(conversationId: String): ConversationEntity?

    @Query(ChatSql.MESSAGES_FOR_CONVERSATION)
    fun messages(conversationId: String): Flow<List<MessageEntity>>

    @Query(ChatSql.MESSAGES_FOR_CONVERSATION)
    suspend fun messagesOnce(conversationId: String): List<MessageEntity>

    /**
     * Newest page of a conversation, newest first: the first read the transcript does, and the only
     * query that decides where the paging window starts.
     */
    @Query(ChatSql.MESSAGES_NEWEST_PAGE)
    suspend fun newestMessagePage(conversationId: String, limit: Int): List<MessageEntity>

    /**
     * Keyset page strictly older than [beforeRowId], newest first. The cursor is the `seq` of the
     * oldest row already loaded, so the page is a value boundary rather than a row offset: no row can
     * be skipped or repeated by a write landing between two page reads.
     */
    @Query(ChatSql.MESSAGES_PAGE_BEFORE)
    suspend fun messagesPage(conversationId: String, beforeRowId: Long, limit: Int): List<MessageEntity>

    /** The loaded window as a live range, oldest first; see [ChatSql.MESSAGES_FROM_ROW]. */
    @Query(ChatSql.MESSAGES_FROM_ROW)
    fun messagesFrom(conversationId: String, fromRowId: Long): Flow<List<MessageEntity>>

    /** True when at least one row sits below the loaded window, i.e. "older history exists". */
    @Query(ChatSql.MESSAGES_EXIST_BEFORE)
    suspend fun hasMessagesBefore(conversationId: String, beforeRowId: Long): Boolean

    /** History filtered by the conversation's stored branch selection, resolved in SQL. */
    @Query(ChatSql.MESSAGES_IN_SELECTED_BRANCH)
    suspend fun messagesInSelectedBranch(conversationId: String): List<MessageEntity>

    @Query(ChatSql.RUN_ROW)
    suspend fun run(runId: String): RunEntity?

    @Query(ChatSql.ACTIVE_RUNS)
    suspend fun activeRuns(conversationId: String): List<RunEntity>

    @Query(ChatSql.RUNS_FOR_CONVERSATION)
    suspend fun runsForConversation(conversationId: String): List<RunEntity>

    /**
     * Writes streaming output into the assistant row only while the Run is still active and the
     * message has not been finalized. Returns 0 when the write is refused, which is how a late
     * callback for a stopped or superseded Run is dropped instead of corrupting durable history.
     */
    @Query(ChatSql.WRITE_STREAMING_CHUNK)
    suspend fun writeStreamingChunk(messageId: String, runId: String, content: String, reasoning: String?): Int

    /** Durable finalization: marks the message immutable and the Run terminal in one transaction. */
    @Transaction
    suspend fun finalizeRun(run: RunEntity, messageId: String, content: String, reasoning: String?, finalizedAtEpochMs: Long) {
        val updated = finalizeMessage(messageId, run.id, content, reasoning, finalizedAtEpochMs)
        check(updated == 1) { "finalization refused for run ${run.id}: message missing or already finalized" }
        updateRun(run)
        touchConversation(run.conversationId, finalizedAtEpochMs)
    }

    @Query(ChatSql.FINALIZE_MESSAGE)
    suspend fun finalizeMessage(messageId: String, runId: String, content: String, reasoning: String?, finalizedAtEpochMs: Long): Int

    /**
     * Terminal state for a stopped or failed Run: keeps whatever text already streamed in and only
     * marks the row immutable, so a Stop never erases the partial answer the user watched arrive.
     */
    @Query(ChatSql.FINALIZE_MESSAGE_PRESERVING_CONTENT)
    suspend fun finalizeMessagePreservingContent(messageId: String, runId: String, finalizedAtEpochMs: Long): Int

    /** Crash recovery: cancels interrupted runs and finalizes their unfinalized messages atomically. */
    @Transaction
    suspend fun recoverInterruptedRunsAndMessages(nowEpochMs: Long): Int {
        val cancelled = cancelInterruptedRuns(nowEpochMs)
        finalizeRecoveredMessages(nowEpochMs)
        return cancelled
    }

    /** Crash recovery: any Run left active by a dead process becomes CANCELLED, never "still running". */
    @Query(ChatSql.CANCEL_INTERRUPTED_RUNS)
    suspend fun cancelInterruptedRuns(nowEpochMs: Long): Int

    /** Messages whose Run was cancelled by recovery but which were never finalized. */
    @Query(ChatSql.FINALIZE_RECOVERED_MESSAGES)
    suspend fun finalizeRecoveredMessages(nowEpochMs: Long): Int

    @Query(ChatSql.MESSAGE_COUNT)
    suspend fun messageCount(conversationId: String): Int

    // ------------------------------------------------------- portable archive (§19)

    /**
     * Reads for the portable archive. The order is fixed in SQL ([PortableSql]) so exporting the same
     * database twice produces identical bytes; a caller must not have to sort to get a stable archive.
     */
    @Query(PortableSql.ALL_CONVERSATIONS)
    suspend fun allConversations(): List<ConversationEntity>

    @Query(PortableSql.ALL_MESSAGES)
    suspend fun allMessages(): List<MessageEntity>

    @Query(PortableSql.ALL_RUNS)
    suspend fun allRuns(): List<RunEntity>

    @Query(PortableSql.CONVERSATION_IDS)
    suspend fun conversationIds(): List<String>

    @Query(PortableSql.MESSAGE_IDS)
    suspend fun messageIds(): List<String>

    @Query(PortableSql.RUN_IDS)
    suspend fun runIds(): List<String>

    /**
     * Restores one archived conversation. ABORT (Room's default for `@Insert`) instead of the live
     * path's IGNORE: an id collision the importer's pre-flight missed must abort the import
     * transaction, never be swallowed.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertConversationRestored(conversation: ConversationEntity)

    /** Restores one archived message with every column preserved ([PortableSql.INSERT_MESSAGE_RESTORED]). */
    @Query(PortableSql.INSERT_MESSAGE_RESTORED)
    suspend fun insertMessageRestored(
        id: String,
        conversationId: String,
        parentMessageId: String?,
        branchId: String,
        role: String,
        content: String,
        reasoning: String?,
        finalizedAtEpochMs: Long?,
        createdAtEpochMs: Long,
        runId: String?,
        status: String,
        errorCode: String?,
        textVersion: Int,
    )

    /** Restores one archived Run including its `activeSlot`, instead of re-deriving it. */
    @Query(PortableSql.INSERT_RUN_RESTORED)
    suspend fun insertRunRestored(
        id: String,
        conversationId: String,
        userMessageId: String,
        assistantMessageId: String,
        providerId: String,
        modelId: String,
        state: String,
        startedAtEpochMs: Long,
        endedAtEpochMs: Long?,
        errorCode: String?,
        activeSlot: Int?,
    )

    @Query(PortableSql.DELETE_ALL_RUNS)
    suspend fun deleteAllRuns(): Int

    @Query(PortableSql.DELETE_ALL_MESSAGES)
    suspend fun deleteAllMessages(): Int

    @Query(PortableSql.DELETE_ALL_CONVERSATIONS)
    suspend fun deleteAllConversations(): Int
}

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        RunEntity::class,
        AttachmentEntity::class,
        ToolCallEntity::class,
        ProjectEntity::class,
        RunEventEntity::class,
        ScheduledTaskEntity::class,
        MessageEmbeddingEntity::class,
    ],
    version = ChatDatabase.VERSION,
    exportSchema = true,
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    abstract fun attachmentDao(): AttachmentDao

    abstract fun toolCallDao(): ToolCallDao

    abstract fun projectDao(): ProjectDao

    abstract fun runEventDao(): RunEventDao

    abstract fun sessionSearchDao(): SessionSearchDao

    abstract fun scheduledTaskDao(): ScheduledTaskDao

    abstract fun embeddingDao(): EmbeddingDao

    abstract fun projectSearchDao(): ProjectSearchDao

    companion object {
        /** Bumped only together with a [MIGRATIONS] entry and a committed `schemas/<version>.json`. */
        const val VERSION = 8

        val MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
        )
    }
}
