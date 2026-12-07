package com.niro.chat.agent

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class WorkflowRunStatus {
    RUNNING,
    WAITING_REVIEW,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
data class WorkflowStepSpec(
    val stepId: String,
    val title: String,
    val dependsOn: List<String> = emptyList(),
    val requiresHumanReview: Boolean = false,
    val maxRetries: Int = 1,
)

@Serializable
data class WorkflowRunRecord(
    val workflowId: String,
    val title: String,
    val steps: List<WorkflowStepSpec>,
    val completedSteps: Set<String> = emptySet(),
    val approvedReviewSteps: Set<String> = emptySet(),
    val outputs: Map<String, String> = emptyMap(),
    val status: WorkflowRunStatus = WorkflowRunStatus.RUNNING,
    val pendingReviewStepId: String? = null,
    val errorReason: String? = null,
)

/**
 * Acyclic workflow DAG scheduler with isolated per-workflow state, human review gates, and
 * atomic persistence (`GAP-010`).
 */
class WorkflowDagEngine(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val mutex = Mutex()
    private val _workflows = MutableStateFlow(load())
    val workflows: StateFlow<List<WorkflowRunRecord>> = _workflows.asStateFlow()

    suspend fun createWorkflow(title: String, steps: List<WorkflowStepSpec>): Result<WorkflowRunRecord> {
        if (steps.isEmpty()) return Result.failure(IllegalArgumentException("Workflow requires at least one step."))
        if (hasCycle(steps)) return Result.failure(IllegalArgumentException("Workflow DAG contains a cycle."))
        val record = WorkflowRunRecord(
            workflowId = "wf-" + UUID.randomUUID().toString().take(8),
            title = title.trim(),
            steps = steps,
        )
        upsert(record)
        return Result.success(record)
    }

    suspend fun approveReviewStep(workflowId: String, stepId: String, approved: Boolean): Result<WorkflowRunRecord> =
        mutex.withLock {
            val current = _workflows.value.firstOrNull { it.workflowId == workflowId }
                ?: return Result.failure(IllegalArgumentException("Unknown workflow '$workflowId'."))
            val updated = if (!approved) {
                current.copy(
                    status = WorkflowRunStatus.CANCELLED,
                    pendingReviewStepId = null,
                    errorReason = "Rejected by human reviewer on step '$stepId'.",
                )
            } else {
                current.copy(
                    approvedReviewSteps = current.approvedReviewSteps + stepId,
                    pendingReviewStepId = if (current.pendingReviewStepId == stepId) null else current.pendingReviewStepId,
                    status = WorkflowRunStatus.RUNNING,
                )
            }
            saveLocked(updated)
            Result.success(updated)
        }

    suspend fun advanceNext(
        workflowId: String,
        executor: suspend (WorkflowStepSpec) -> Result<String>,
    ): Result<WorkflowRunRecord> {
        var current = _workflows.value.firstOrNull { it.workflowId == workflowId }
            ?: return Result.failure(IllegalArgumentException("Unknown workflow '$workflowId'."))
        if (current.status == WorkflowRunStatus.COMPLETED || current.status == WorkflowRunStatus.CANCELLED) {
            return Result.success(current)
        }

        while (true) {
            val ready = current.steps.firstOrNull { step ->
                step.stepId !in current.completedSteps &&
                    step.dependsOn.all { dep -> dep in current.completedSteps }
            }
            if (ready == null) {
                val allDone = current.steps.all { it.stepId in current.completedSteps }
                current = if (allDone) current.copy(status = WorkflowRunStatus.COMPLETED) else current
                upsert(current)
                return Result.success(current)
            }
            if (ready.requiresHumanReview && ready.stepId !in current.approvedReviewSteps) {
                current = current.copy(
                    status = WorkflowRunStatus.WAITING_REVIEW,
                    pendingReviewStepId = ready.stepId,
                )
                upsert(current)
                return Result.success(current)
            }

            var attempt = 0
            var stepResult: Result<String> = Result.failure(IllegalStateException("Step did not run"))
            while (attempt <= ready.maxRetries.coerceAtLeast(0)) {
                stepResult = executor(ready)
                if (stepResult.isSuccess) break
                attempt++
            }
            if (stepResult.isFailure) {
                current = current.copy(
                    status = WorkflowRunStatus.FAILED,
                    errorReason = stepResult.exceptionOrNull()?.message ?: "Step '${ready.stepId}' failed",
                )
                upsert(current)
                return Result.success(current)
            }

            current = current.copy(
                completedSteps = current.completedSteps + ready.stepId,
                outputs = current.outputs + (ready.stepId to stepResult.getOrThrow()),
                status = WorkflowRunStatus.RUNNING,
            )
            upsert(current)
        }
    }

    private fun hasCycle(steps: List<WorkflowStepSpec>): Boolean {
        val byId = steps.associateBy { it.stepId }
        val state = mutableMapOf<String, Int>()
        fun visit(id: String): Boolean {
            when (state[id]) {
                1 -> return true
                2 -> return false
            }
            state[id] = 1
            val deps = byId[id]?.dependsOn.orEmpty()
            for (dep in deps) {
                if (dep !in byId || visit(dep)) return true
            }
            state[id] = 2
            return false
        }
        return steps.any { visit(it.stepId) }
    }

    private suspend fun upsert(record: WorkflowRunRecord) {
        mutex.withLock { saveLocked(record) }
    }

    private fun saveLocked(record: WorkflowRunRecord) {
        val next = (_workflows.value.filterNot { it.workflowId == record.workflowId } + record).takeLast(MAX_WORKFLOWS)
        _workflows.value = next
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(WorkflowRunRecord.serializer()), next), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    private fun load(): List<WorkflowRunRecord> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(WorkflowRunRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    companion object {
        private const val MAX_WORKFLOWS = 50
    }
}

@Serializable
private data class PersistedGatewayState(
    val processedKeys: List<String> = emptyList(),
)

sealed interface GatewayEventReceipt {
    data class Accepted(val dedupKey: String, val dryRun: Boolean) : GatewayEventReceipt
    data class Duplicate(val dedupKey: String) : GatewayEventReceipt
    data class RejectedChannel(val channelId: String) : GatewayEventReceipt
}

/**
 * Channel allowlist and idempotent event deduplicator for external gateway triggers (`GAP-065`, `TOOL-023`).
 */
class EventGatewayDeduplicator(
    private val file: File,
    private val allowedChannels: Set<String> = emptySet(),
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val keys = load().toMutableSet()

    fun ingest(channelId: String, eventId: String, payload: String, dryRun: Boolean = true): GatewayEventReceipt =
        synchronized(lock) {
            if (channelId !in allowedChannels) {
                return@synchronized GatewayEventReceipt.RejectedChannel(channelId)
            }
            val key = "${channelId.trim()}:${eventId.trim()}"
            if (!keys.add(key)) {
                return@synchronized GatewayEventReceipt.Duplicate(key)
            }
            save()
            GatewayEventReceipt.Accepted(dedupKey = key, dryRun = dryRun)
        }

    private fun load(): Set<String> {
        if (!file.exists()) return emptySet()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptySet()
        return runCatching { json.decodeFromString(PersistedGatewayState.serializer(), raw) }
            .getOrDefault(PersistedGatewayState())
            .processedKeys
            .toSet()
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(
                json.encodeToString(PersistedGatewayState.serializer(), PersistedGatewayState(keys.toList().takeLast(500))),
                Charsets.UTF_8,
            )
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }
}
