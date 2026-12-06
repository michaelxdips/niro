package com.niro.data.database

/**
 * One executed tool call, in the data module's own vocabulary so this module does not have to depend on
 * the provider contracts. The caller maps its `ToolRoundResult` onto this before handing it over.
 */
data class ToolCallRecord(
    val callId: String,
    val toolName: String,
    val arguments: String,
    val output: String,
    val isError: Boolean,
)

/**
 * Write side of the tool-call audit trail.
 *
 * The interface exists so the caller (app module) can persist a round without owning SQL, and so the
 * write can be swapped for a fake in tests. Implementations must be idempotent per `(runId, callId)`.
 */
interface ToolCallRecorder {
    suspend fun recordRound(
        runId: String,
        messageId: String,
        records: List<ToolCallRecord>,
        startedAtEpochMs: Long,
        endedAtEpochMs: Long,
    )
}

/** Room-backed recorder: [ToolCallDao] owns the statement, this class only maps rows. */
class RoomToolCallRecorder(private val dao: ToolCallDao) : ToolCallRecorder {

    override suspend fun recordRound(
        runId: String,
        messageId: String,
        records: List<ToolCallRecord>,
        startedAtEpochMs: Long,
        endedAtEpochMs: Long,
    ) {
        if (records.isEmpty()) return
        dao.insertToolCalls(
            records.map { record ->
                ToolCallEntity(
                    runId = runId,
                    messageId = messageId,
                    callId = record.callId,
                    toolName = record.toolName,
                    arguments = record.arguments,
                    output = record.output,
                    isError = record.isError,
                    startedAtEpochMs = startedAtEpochMs,
                    endedAtEpochMs = endedAtEpochMs,
                )
            },
        )
    }
}
