package com.niro.chat.data

import com.niro.data.database.ChatDao
import com.niro.data.database.ChatDatabase
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.MessagePaging
import kotlinx.coroutines.flow.Flow

/**
 * The transcript window the screen renders: one contiguous range of a conversation, oldest first.
 *
 * [hasMore] is the database's answer to "is there a row below the window", not an inference from the
 * last page's length, so the "older" affordance disappears exactly when history runs out.
 */
data class MessagePagingState(
    val messages: List<MessageEntity> = emptyList(),
    val hasMore: Boolean = false,
    val loadingOlder: Boolean = false,
)

/**
 * Single entry point for chat persistence. The UI never talks to the DAO directly, so every read is
 * reactive (Flow) and every write goes through one audited place.
 */
class ChatRepository(private val database: ChatDatabase) {

    private val dao: ChatDao = database.chatDao()

    val runStore = RoomRunStore(database)

    fun conversations(): Flow<List<ConversationEntity>> = dao.conversations()

    /** One-shot read used at startup, where waiting for the Flow's first emission would race. */
    suspend fun conversationsOnce(): List<ConversationEntity> = dao.conversationsOnce()

    suspend fun messageCount(conversationId: String): Int = dao.messageCount(conversationId)

    fun messages(conversationId: String): Flow<List<MessageEntity>> = dao.messages(conversationId)

    /**
     * Newest [limit] rows of a conversation, oldest first: what the transcript shows before the user
     * asks for more, and the page that decides where the paging window starts.
     */
    suspend fun newestMessagePage(conversationId: String, limit: Int = MESSAGE_PAGE_SIZE): List<MessageEntity> =
        dao.newestMessagePage(conversationId, limit).reversed()

    /**
     * One page strictly older than [beforeRowId] (the `seq` of the oldest row already in hand), oldest
     * first. Keyset, so a turn written between two calls can only land on the newer side of the cursor.
     */
    suspend fun messagesPage(
        conversationId: String,
        beforeRowId: Long,
        limit: Int = MESSAGE_PAGE_SIZE,
    ): List<MessageEntity> = dao.messagesPage(conversationId, beforeRowId, limit).reversed()

    /** Live loaded window, oldest first; paging down only lowers [fromRowId]. */
    fun messagesFrom(conversationId: String, fromRowId: Long): Flow<List<MessageEntity>> =
        dao.messagesFrom(conversationId, fromRowId)

    suspend fun hasMessagesBefore(conversationId: String, beforeRowId: Long): Boolean =
        dao.hasMessagesBefore(conversationId, beforeRowId)

    /** Tool calls of one conversation, for the transcript cards. */
    fun toolCalls(conversationId: String): Flow<List<com.niro.data.database.ToolCallEntity>> =
        database.toolCallDao().toolCallsForConversation(conversationId)

    suspend fun conversation(conversationId: String): ConversationEntity? = dao.conversation(conversationId)

    suspend fun messagesOnce(conversationId: String): List<MessageEntity> = dao.messagesOnce(conversationId)

    suspend fun createConversation(id: String, title: String?, nowEpochMs: Long): ConversationEntity {
        val entity = ConversationEntity(
            id = id,
            title = title,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
            selectedBranchId = null,
        )
        dao.insertConversation(entity)
        return entity
    }

    suspend fun rename(conversationId: String, title: String, nowEpochMs: Long) =
        dao.renameConversation(conversationId, title, nowEpochMs)

    suspend fun deleteConversation(conversationId: String) = dao.deleteConversation(conversationId)

    suspend fun search(query: String): List<ConversationEntity> = dao.searchConversations(query)

    suspend fun deleteMessageSubtree(messageId: String) = dao.deleteMessageSubtree(messageId)

    suspend fun selectBranch(conversationId: String, branchId: String) = dao.selectBranch(conversationId, branchId)

    suspend fun activeRuns(conversationId: String) = dao.activeRuns(conversationId)

    /**
     * Startup repair. Runs that a dead process left active become CANCELLED, and any message they
     * left unfinalized is finalized so history reads as a finished (truncated) answer instead of an
     * answer that is "still streaming" forever.
     */
    suspend fun recoverInterrupted(nowEpochMs: Long): Int {
        val cancelled = dao.cancelInterruptedRuns(nowEpochMs)
        dao.finalizeRecoveredMessages(nowEpochMs)
        return cancelled
    }

    companion object {
        /** One page of transcript history: enough for a screen and its overscroll, no more. */
        const val MESSAGE_PAGE_SIZE = MessagePaging.PAGE_SIZE

        /**
         * Rows the transcript keeps loaded at once. Bounded on purpose: an unbounded window turns a
         * long conversation back into the full-table read this slice exists to remove.
         */
        const val MESSAGE_WINDOW = MessagePaging.WINDOW

        /** Pages a window holds; `loadOlder` stops here even if the database has more. */
        const val MESSAGE_WINDOW_PAGES = MessagePaging.WINDOW_PAGES
    }
}
