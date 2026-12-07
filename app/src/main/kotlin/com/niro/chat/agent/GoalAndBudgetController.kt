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
enum class GoalStatus {
    ACTIVE,
    PAUSED_USER,
    PAUSED_BUDGET,
    COMPLETED_VERIFIED,
    STOPPED,
}

@Serializable
data class PersistentGoalRecord(
    val goalId: String,
    val title: String,
    val verificationCriteria: String,
    val maxTokens: Int,
    val maxCostUsd: Double,
    val maxDurationMs: Long,
    val usedTokens: Int = 0,
    val usedCostUsd: Double = 0.0,
    val elapsedMs: Long = 0L,
    val status: GoalStatus = GoalStatus.ACTIVE,
    val pauseReason: String? = null,
    val verifiedRunId: String? = null,
    val evidenceSummary: String? = null,
)

/**
 * Persistent goal and budget manager (`GAP-005`, `GAP-028`).
 * Never confuses budget exhaustion ([GoalStatus.PAUSED_BUDGET]) with verified completion
 * ([GoalStatus.COMPLETED_VERIFIED]).
 */
class GoalAndBudgetController(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val _goals = MutableStateFlow(load())
    val goals: StateFlow<List<PersistentGoalRecord>> = _goals.asStateFlow()

    fun createGoal(
        title: String,
        verificationCriteria: String,
        maxTokens: Int,
        maxCostUsd: Double,
        maxDurationMs: Long,
    ): PersistentGoalRecord = synchronized(lock) {
        val record = PersistentGoalRecord(
            goalId = "goal-" + UUID.randomUUID().toString().take(8),
            title = title.trim(),
            verificationCriteria = verificationCriteria.trim(),
            maxTokens = maxTokens.coerceAtLeast(1),
            maxCostUsd = maxCostUsd.coerceAtLeast(0.0),
            maxDurationMs = maxDurationMs.coerceAtLeast(1L),
        )
        upsert(record)
        record
    }

    fun get(goalId: String): PersistentGoalRecord? = _goals.value.firstOrNull { it.goalId == goalId }

    fun recordUsage(
        goalId: String,
        tokensDelta: Int,
        costUsdDelta: Double,
        elapsedMsDelta: Long,
    ): PersistentGoalRecord = synchronized(lock) {
        val current = get(goalId) ?: throw IllegalArgumentException("Unknown goal '$goalId'.")
        if (current.status == GoalStatus.STOPPED || current.status == GoalStatus.COMPLETED_VERIFIED) {
            return@synchronized current
        }
        val nextTokens = current.usedTokens + tokensDelta.coerceAtLeast(0)
        val nextCost = current.usedCostUsd + costUsdDelta.coerceAtLeast(0.0)
        val nextElapsed = current.elapsedMs + elapsedMsDelta.coerceAtLeast(0L)

        val reason = when {
            nextTokens > current.maxTokens -> "Token budget exhausted ($nextTokens/${current.maxTokens})"
            nextCost > current.maxCostUsd -> "Cost budget exhausted ($nextCost/${current.maxCostUsd})"
            nextElapsed > current.maxDurationMs -> "Time budget exhausted (${nextElapsed}ms/${current.maxDurationMs}ms)"
            else -> null
        }

        val updated = current.copy(
            usedTokens = nextTokens,
            usedCostUsd = nextCost,
            elapsedMs = nextElapsed,
            status = if (reason != null) GoalStatus.PAUSED_BUDGET else current.status,
            pauseReason = reason ?: current.pauseReason,
        )
        upsert(updated)
        updated
    }

    fun pause(goalId: String, reason: String = "Paused by user"): PersistentGoalRecord = synchronized(lock) {
        val current = get(goalId) ?: throw IllegalArgumentException("Unknown goal '$goalId'.")
        if (current.status == GoalStatus.STOPPED || current.status == GoalStatus.COMPLETED_VERIFIED) {
            return@synchronized current
        }
        val updated = current.copy(status = GoalStatus.PAUSED_USER, pauseReason = reason)
        upsert(updated)
        updated
    }

    fun resume(goalId: String): PersistentGoalRecord = synchronized(lock) {
        val current = get(goalId) ?: throw IllegalArgumentException("Unknown goal '$goalId'.")
        if (current.status == GoalStatus.STOPPED || current.status == GoalStatus.COMPLETED_VERIFIED) {
            return@synchronized current
        }
        val updated = current.copy(status = GoalStatus.ACTIVE, pauseReason = null)
        upsert(updated)
        updated
    }

    fun completeWithEvidence(
        goalId: String,
        runId: String,
        evidenceSummary: String,
    ): PersistentGoalRecord = synchronized(lock) {
        val current = get(goalId) ?: throw IllegalArgumentException("Unknown goal '$goalId'.")
        require(runId.isNotBlank() && evidenceSummary.isNotBlank()) {
            "Verified goal completion requires both runId and evidenceSummary."
        }
        val updated = current.copy(
            status = GoalStatus.COMPLETED_VERIFIED,
            pauseReason = null,
            verifiedRunId = runId,
            evidenceSummary = evidenceSummary,
        )
        upsert(updated)
        updated
    }

    fun stop(goalId: String): PersistentGoalRecord = synchronized(lock) {
        val current = get(goalId) ?: throw IllegalArgumentException("Unknown goal '$goalId'.")
        val updated = current.copy(status = GoalStatus.STOPPED)
        upsert(updated)
        updated
    }

    private fun upsert(record: PersistentGoalRecord) {
        val next = (_goals.value.filterNot { it.goalId == record.goalId } + record).takeLast(MAX_GOALS)
        _goals.value = next
        save(next)
    }

    private fun load(): List<PersistentGoalRecord> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(PersistentGoalRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save(records: List<PersistentGoalRecord>) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(PersistentGoalRecord.serializer()), records), Charsets.UTF_8)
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
        private const val MAX_GOALS = 50
    }
}
