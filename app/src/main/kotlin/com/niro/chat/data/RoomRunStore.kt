package com.niro.chat.data

import androidx.room.withTransaction
import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import com.niro.core.presentation.RunStore
import com.niro.data.database.ChatDatabase
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.RoomToolCallRecorder
import com.niro.data.database.RunEntity
import com.niro.data.database.RunEventEntity
import com.niro.data.database.RunEventKind
import com.niro.data.database.RunEvents
import com.niro.data.database.ToolCallRecord

/**
 * Durable RunStore over Room. Every refusal rule lives in SQL (see ChatDao) so that correctness does
 * not depend on in-memory bookkeeping surviving a process death.
 */
class RoomRunStore(private val database: ChatDatabase) : RunStore {

    private val dao = database.chatDao()

    private val toolCalls = RoomToolCallRecorder(database.toolCallDao())

    override suspend fun appendUserMessage(message: Message) {
        database.withTransaction {
            dao.insertConversation(
                ConversationEntity(
                    id = message.conversationId.value,
                    title = null,
                    createdAtEpochMs = message.createdAtEpochMs,
                    updatedAtEpochMs = message.createdAtEpochMs,
                    selectedBranchId = message.branchId.value,
                ),
            )
            dao.insertMessage(message.toEntity())
        }
    }

    override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
        database.withTransaction {
            // Strictly increasing per conversation: regeneration siblings created in the same
            // millisecond still have a defined order, so "newest answer" is not a UUID tie-break.
            val previous = dao.maxMessageCreatedAt(run.conversationId.value)
            val ordered = assistantPlaceholder.copy(
                createdAtEpochMs = maxOf(assistantPlaceholder.createdAtEpochMs, previous + 1),
            )
            dao.insertRun(run.toEntity())
            dao.insertMessage(ordered.toEntity())
        }
    }

    override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean =
        dao.writeStreamingChunk(messageId.value, runId.value, content, reasoning) == 1

    override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean =
        runCatching {
            database.withTransaction {
                dao.finalizeRun(run.toEntity(), run.assistantMessageId.value, content, reasoning, atEpochMs)
            }
            true
        }.getOrDefault(false)

    override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
        database.withTransaction {
            // The terminal state is decided by the engine (CANCELLED for Stop, FAILED otherwise);
            // this store must not overwrite that decision.
            val terminal = if (run.state.isTerminal) run else run.copy(state = RunState.FAILED)
            dao.finalizeMessagePreservingContent(run.assistantMessageId.value, run.id.value, atEpochMs)
            dao.updateRun(terminal.copy(errorCode = run.errorCode ?: error.let { it::class.simpleName }).toEntity())
            dao.touchConversation(run.conversationId.value, atEpochMs)
        }
    }

    override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = dao.cancelInterruptedRuns(atEpochMs)

    /**
     * Retry support: lets `GenerationEngine.retry(runId)` find the Run and the durable user message it
     * belongs to without the caller having to re-supply anything. Returning null (rather than throwing)
     * is the documented contract, the engine falls back to an explicit caller-supplied message.
     */
    override suspend fun findRun(runId: RunId): Run? = dao.run(runId.value)?.toModel()

    override suspend fun findMessage(messageId: MessageId): Message? = dao.messageById(messageId.value)?.toModel()

    /**
     * Persists the non-terminal state the engine decided on.
     *
     * It is [run.state] and not a hardcoded `WAITING_FOR_TOOL`: the same call also records a turn
     * parked by a spent iteration budget, and writing the wrong state there made that turn invisible
     * to the recovery query, so the Continue banner could never find it.
     */
    override suspend fun markWaitingForTool(run: Run) {
        dao.updateRunState(run.id.value, run.state.name, run.endedAtEpochMs, run.errorCode)
    }

    /**
     * Writes tool results for calls the user cancelled before they could run.
     *
     * The provider history must never contain an assistant `tool_use` with no matching result, so
     * these rows are real: they are the reason the next turn can be sent at all. The insert is
     * idempotent per `(runId, callId)`, and the interruption itself is appended to the run log so the
     * resumable banner has durable evidence.
     */
    override suspend fun recordAbandonedToolResults(run: Run, results: List<ToolRoundResult>) {
        if (results.isEmpty()) return
        val now = System.currentTimeMillis()
        database.withTransaction {
            toolCalls.recordRound(
                runId = run.id.value,
                messageId = run.assistantMessageId.value,
                records = results.map { result ->
                    ToolCallRecord(
                        callId = result.callId,
                        toolName = result.toolName,
                        arguments = result.argumentsJson,
                        output = result.output,
                        isError = result.isError,
                    )
                },
                startedAtEpochMs = run.startedAtEpochMs,
                endedAtEpochMs = now,
            )
        }
        RunEvents.append(
            RunEventEntity(
                runId = run.id.value,
                conversationId = run.conversationId.value,
                messageId = run.assistantMessageId.value,
                kind = RunEventKind.STOPPED_MID_ROUND,
                payload = null,
                createdAtEpochMs = now,
            ),
        )
    }
}

private fun RunEntity.toModel() = Run(
    id = RunId(id),
    conversationId = ConversationId(conversationId),
    userMessageId = MessageId(userMessageId),
    assistantMessageId = MessageId(assistantMessageId),
    providerId = com.niro.core.model.ProviderId(providerId),
    modelId = com.niro.core.model.ModelId(modelId),
    state = RunState.valueOf(state),
    startedAtEpochMs = startedAtEpochMs,
    endedAtEpochMs = endedAtEpochMs,
    errorCode = errorCode,
)

private fun Message.toEntity() = MessageEntity(
    id = id.value,
    conversationId = conversationId.value,
    parentMessageId = parentMessageId?.value,
    branchId = branchId.value,
    role = role.name,
    content = content,
    reasoning = reasoning,
    finalizedAtEpochMs = finalizedAtEpochMs,
    createdAtEpochMs = createdAtEpochMs,
    runId = runId?.value,
)

private fun Run.toEntity() = RunEntity(
    id = id.value,
    conversationId = conversationId.value,
    userMessageId = userMessageId.value,
    assistantMessageId = assistantMessageId.value,
    providerId = providerId.value,
    modelId = modelId.value,
    state = state.name,
    startedAtEpochMs = startedAtEpochMs,
    endedAtEpochMs = endedAtEpochMs,
    errorCode = errorCode,
)

fun MessageEntity.toModel() = Message(
    id = MessageId(id),
    conversationId = ConversationId(conversationId),
    parentMessageId = parentMessageId?.let(::MessageId),
    branchId = BranchId(branchId),
    role = MessageRole.valueOf(role),
    content = content,
    reasoning = reasoning,
    finalizedAtEpochMs = finalizedAtEpochMs,
    createdAtEpochMs = createdAtEpochMs,
    runId = runId?.let(::RunId),
)
