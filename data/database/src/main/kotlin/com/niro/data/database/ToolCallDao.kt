package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * Tool-call persistence SQL, as constants so `Migration3To4Test` runs exactly the text Room compiles
 * (same convention as [ChatSql] and [AttachmentSql]).
 */
object ToolCallSql {

    /**
     * `OR IGNORE` plus the unique index `(runId, callId)` is the idempotency rule: the same round may
     * be offered more than once and still leaves exactly one row, with the first observed values.
     */
    const val INSERT = """
        INSERT OR IGNORE INTO tool_calls
            (runId, messageId, callId, toolName, arguments, output, isError, startedAtEpochMs, endedAtEpochMs)
        VALUES (:runId, :messageId, :callId, :toolName, :arguments, :output, :isError, :startedAtEpochMs, :endedAtEpochMs)
    """

    const val FOR_RUN = "SELECT * FROM tool_calls WHERE runId = :runId ORDER BY startedAtEpochMs, id"

    const val FOR_MESSAGE = "SELECT * FROM tool_calls WHERE messageId = :messageId ORDER BY startedAtEpochMs, id"

    /** Every tool call in a conversation, resolved through its messages; the transcript renders per message. */
    const val FOR_CONVERSATION = """
        SELECT * FROM tool_calls
        WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)
        ORDER BY startedAtEpochMs, id
    """
}

@Dao
interface ToolCallDao {

    @Query(ToolCallSql.INSERT)
    suspend fun insertToolCall(
        runId: String,
        messageId: String,
        callId: String,
        toolName: String,
        arguments: String,
        output: String,
        isError: Boolean,
        startedAtEpochMs: Long,
        endedAtEpochMs: Long,
    )

    /** Persists one completed round; a duplicate `(runId, callId)` is ignored, never rewritten. */
    @Transaction
    suspend fun insertToolCalls(calls: List<ToolCallEntity>) {
        calls.forEach { call ->
            insertToolCall(
                runId = call.runId,
                messageId = call.messageId,
                callId = call.callId,
                toolName = call.toolName,
                arguments = call.arguments,
                output = call.output,
                isError = call.isError,
                startedAtEpochMs = call.startedAtEpochMs,
                endedAtEpochMs = call.endedAtEpochMs,
            )
        }
    }

    @Query(ToolCallSql.FOR_RUN)
    suspend fun toolCallsForRun(runId: String): List<ToolCallEntity>

    @Query(ToolCallSql.FOR_MESSAGE)
    suspend fun toolCallsForMessage(messageId: String): List<ToolCallEntity>

    @Query(ToolCallSql.FOR_CONVERSATION)
    fun toolCallsForConversation(conversationId: String): kotlinx.coroutines.flow.Flow<List<ToolCallEntity>>
}
