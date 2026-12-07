package com.niro.chat.agent

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class SubagentSessionStatus {
    RUNNING,
    COMPLETED,
    STOPPED,
    FAILED,
}

@Serializable
data class SubagentSessionRecord(
    val sessionId: String,
    val parentRunId: String,
    val modelId: String,
    val objective: String,
    val status: SubagentSessionStatus = SubagentSessionStatus.RUNNING,
    val timeline: List<String> = emptyList(),
    val finalSummary: String? = null,
)

/**
 * Persistent child subagent session registry supporting independent steering, selective Stop, and
 * idempotent final result delivery (`GAP-009`).
 */
class SubagentSessionStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val _sessions = MutableStateFlow(load())
    val sessions: StateFlow<List<SubagentSessionRecord>> = _sessions.asStateFlow()

    fun startSession(
        parentRunId: String,
        modelId: String,
        objective: String,
    ): SubagentSessionRecord = synchronized(lock) {
        val record = SubagentSessionRecord(
            sessionId = "sub-" + UUID.randomUUID().toString().take(8),
            parentRunId = parentRunId,
            modelId = modelId,
            objective = objective.trim(),
        )
        upsert(record)
        record
    }

    fun get(sessionId: String): SubagentSessionRecord? = _sessions.value.firstOrNull { it.sessionId == sessionId }

    fun appendTimeline(sessionId: String, event: String): SubagentSessionRecord = synchronized(lock) {
        val current = get(sessionId) ?: throw IllegalArgumentException("Unknown subagent session '$sessionId'.")
        val updated = current.copy(timeline = current.timeline + event)
        upsert(updated)
        updated
    }

    fun steer(sessionId: String, instruction: String): SubagentSessionRecord =
        appendTimeline(sessionId, "[STEER] ${instruction.trim()}")

    fun stopSession(sessionId: String): SubagentSessionRecord = synchronized(lock) {
        val current = get(sessionId) ?: throw IllegalArgumentException("Unknown subagent session '$sessionId'.")
        if (current.status != SubagentSessionStatus.RUNNING) return@synchronized current
        val updated = current.copy(
            status = SubagentSessionStatus.STOPPED,
            timeline = current.timeline + "[STOPPED]",
        )
        upsert(updated)
        updated
    }

    /** Records the child's final summary at most once; duplicate calls return false. */
    fun recordFinalResult(sessionId: String, summary: String): Boolean = synchronized(lock) {
        val current = get(sessionId) ?: return@synchronized false
        if (current.status != SubagentSessionStatus.RUNNING || current.finalSummary != null) {
            return@synchronized false
        }
        val updated = current.copy(
            status = SubagentSessionStatus.COMPLETED,
            finalSummary = summary,
            timeline = current.timeline + "[COMPLETED]",
        )
        upsert(updated)
        true
    }

    private fun upsert(record: SubagentSessionRecord) {
        val next = (_sessions.value.filterNot { it.sessionId == record.sessionId } + record).takeLast(MAX_SESSIONS)
        _sessions.value = next
        save(next)
    }

    private fun load(): List<SubagentSessionRecord> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(SubagentSessionRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save(records: List<SubagentSessionRecord>) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(SubagentSessionRecord.serializer()), records), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val MAX_SESSIONS = 100
    }
}
