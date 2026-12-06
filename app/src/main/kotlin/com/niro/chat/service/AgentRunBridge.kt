package com.niro.chat.service

import com.niro.data.database.RunEventEntity
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Snapshot of the live answer at the moment the foreground service is being torn down. */
data class AgentCheckpoint(
    val runId: String,
    val conversationId: String,
    val messageId: String,
    val content: String = "",
    val reasoning: String? = null,
    val pendingToolCallIds: List<String> = emptyList(),
) {
    /** JSON kept in `run_events.payload`; unknown keys are ignored by readers. */
    fun payloadJson(): String = buildJsonObject {
        put("content", content)
        put("reasoning", reasoning)
        put("pendingToolCalls", buildJsonArray { pendingToolCallIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        put("checkpointedAtEpochMs", System.currentTimeMillis())
    }.toString()

    fun toEvent(kind: String, atEpochMs: Long = System.currentTimeMillis()): RunEventEntity =
        RunEventEntity(
            runId = runId,
            conversationId = conversationId,
            messageId = messageId,
            kind = kind,
            payload = payloadJson(),
            createdAtEpochMs = atEpochMs,
        )
}

/**
 * The service's narrow view of the chat session: snapshot the live answer and cancel the Run when
 * the notification action is pressed. Implemented in the composition root, which is the only place
 * that owns the engine and the durable store.
 */
interface AgentRunBridge {
    /** Snapshots the buffer of [runId], or null when it already settled. */
    suspend fun flushCheckpoint(runId: String): AgentCheckpoint?

    /** Cancels [runId]; the engine writes its own terminal state and synthetic tool results. */
    fun cancel(runId: String)
}

/**
 * Process-wide install point, mirroring [com.niro.data.database.RunEvents]. A service is created by
 * the platform, so it cannot receive constructor dependencies; the application installs this once.
 */
object AgentRunBridgeProvider {

    @Volatile
    private var installed: AgentRunBridge? = null

    fun install(bridge: AgentRunBridge) {
        installed = bridge
    }

    fun uninstall() {
        installed = null
    }

    val bridge: AgentRunBridge? get() = installed
}
