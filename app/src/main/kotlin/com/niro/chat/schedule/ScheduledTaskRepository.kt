package com.niro.chat.schedule

import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.ModelId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import com.niro.core.presentation.GenerationEngine
import com.niro.core.presentation.RunStore
import com.niro.core.presentation.SendAdmission
import com.niro.core.presentation.ToolContinuation
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolRoundDriver
import com.niro.core.tools.ToolRoundOutcome
import com.niro.core.tools.ToolRoundRunner
import com.niro.data.database.ScheduledTaskDao
import com.niro.data.database.ScheduledTaskEntity
import com.niro.data.database.ScheduledTaskOutcome
import com.niro.data.database.ScheduledTaskState
import com.niro.tool.builtin.CronExpression
import com.niro.tool.builtin.ScheduledRunPolicy
import com.niro.tool.builtin.ScheduledTaskInput
import com.niro.tool.builtin.ScheduledTaskPort
import com.niro.tool.builtin.ScheduledTaskView
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Durable execution result of one scheduled task run after reaching a terminal state.
 */
data class ScheduledExecutionResult(
    val runId: String,
    val conversationId: String,
)

/**
 * Explicit firing outcome returned to [ScheduledTaskWorker] so notifications and status reflect the
 * actual lease-guarded terminal outcome instead of conflating admission with success.
 */
sealed interface ScheduledFiringOutcome {
    data object Refused : ScheduledFiringOutcome
    data class Succeeded(
        val taskId: String,
        val firingId: String,
        val runId: String,
        val conversationId: String,
    ) : ScheduledFiringOutcome

    data class Failed(
        val taskId: String,
        val firingId: String,
        val reason: String,
    ) : ScheduledFiringOutcome
}

/**
 * One owner for the task clock: computes the next fire time, arms the scheduler, enforces a unique
 * firing lease token per claim, and persists terminal outcomes under lease validation.
 */
class ScheduledTaskRepository(
    private val dao: ScheduledTaskDao,
    private val scheduler: TaskSchedulePort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deviceZone: () -> ZoneId = { ZoneId.systemDefault() },
) : ScheduledTaskPort {

    override suspend fun create(input: ScheduledTaskInput): Result<ScheduledTaskView> {
        val now = clock()
        val next = nextRun(input.cron, input.timezone, now)
            ?: return Result.failure(IllegalArgumentException("this cron expression never matches a real date"))
        val entity = ScheduledTaskEntity(
            id = UUID.randomUUID().toString(),
            name = input.name,
            prompt = input.prompt,
            conversationId = input.conversationId,
            cron = input.cron,
            timezone = input.timezone,
            state = ScheduledTaskState.ACTIVE,
            nextRunAtEpochMs = next,
            lastRunAtEpochMs = null,
            lastOutcome = null,
            lastRunId = null,
            consecutiveFailures = 0,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        if (dao.insert(entity) == -1L) {
            return Result.failure(IllegalStateException("a task with this id already exists"))
        }
        scheduler.arm(entity.id, next)
        return Result.success(entity.toView())
    }

    override suspend fun list(): List<ScheduledTaskView> = dao.all().map { it.toView() }

    override suspend fun find(id: String): ScheduledTaskView? = dao.byId(id)?.toView()

    override suspend fun pause(id: String): Boolean {
        val changed = dao.pause(id, clock()) == 1
        if (changed) scheduler.cancel(id)
        return changed
    }

    override suspend fun resume(id: String): Boolean {
        val task = dao.byId(id) ?: return false
        val now = clock()
        val next = nextRun(task.cron, task.timezone, now) ?: return false
        if (dao.resume(id, next, now) != 1) return false
        scheduler.arm(id, next)
        return true
    }

    override suspend fun delete(id: String): Boolean {
        val deleted = dao.delete(id) == 1
        scheduler.cancel(id)
        return deleted
    }

    override suspend fun runNow(id: String): Boolean {
        val task = dao.byId(id) ?: return false
        if (task.state != ScheduledTaskState.ACTIVE) return false
        scheduler.arm(id, clock(), force = true)
        return true
    }

    /**
     * Claims a scheduled task with a unique [firingId] lease token, runs its executor to terminal
     * completion, and records the result strictly under that lease so a stale completion after boot
     * reset + re-claim writes 0 rows and returns [ScheduledFiringOutcome.Refused].
     */
    suspend fun runClaimed(taskId: String, force: Boolean): ScheduledFiringOutcome {
        val now = clock()
        val firingId = UUID.randomUUID().toString()
        val claimed = if (force) {
            dao.claimNowWithLease(taskId, firingId, now)
        } else {
            dao.claimWithLease(taskId, firingId, now)
        }
        if (claimed != 1) return ScheduledFiringOutcome.Refused

        val task = dao.byId(taskId) ?: return ScheduledFiringOutcome.Refused
        val executor = ScheduledTasksProvider.executor
        if (executor == null) {
            val reason = "no run executor is installed in this build"
            val updated = finish(
                task = task,
                expectedLeaseToken = firingId,
                outcome = ScheduledTaskOutcome.FAILED,
                runId = null,
                reason = reason,
            )
            return if (updated) ScheduledFiringOutcome.Failed(taskId, firingId, reason) else ScheduledFiringOutcome.Refused
        }

        val result = runCatching { executor.run(task.toView()) }.getOrElse { error ->
            Result.failure(IllegalStateException(error.message ?: error::class.simpleName ?: "the run failed"))
        }
        val exec = result.getOrNull()
        return if (result.isSuccess && exec != null) {
            val updated = finish(
                task = task,
                expectedLeaseToken = firingId,
                outcome = ScheduledTaskOutcome.OK,
                runId = exec.runId,
            )
            if (updated) {
                ScheduledFiringOutcome.Succeeded(taskId, firingId, exec.runId, exec.conversationId)
            } else {
                ScheduledFiringOutcome.Refused
            }
        } else {
            val reason = result.exceptionOrNull()?.message ?: "the run failed"
            val updated = finish(
                task = task,
                expectedLeaseToken = firingId,
                outcome = ScheduledTaskOutcome.FAILED,
                runId = null,
                reason = reason,
            )
            if (updated) ScheduledFiringOutcome.Failed(taskId, firingId, reason) else ScheduledFiringOutcome.Refused
        }
    }

    private suspend fun finish(
        task: ScheduledTaskEntity,
        expectedLeaseToken: String,
        outcome: String,
        runId: String?,
        reason: String? = null,
    ): Boolean {
        val now = clock()
        val failed = outcome != ScheduledTaskOutcome.OK
        val failures = if (failed) task.consecutiveFailures + 1 else 0
        val next = if (failures >= ScheduledTaskState.MAX_FAILURES) null else nextRun(task.cron, task.timezone, now)
        val state = if (next == null) ScheduledTaskState.PAUSED else ScheduledTaskState.ACTIVE
        val recorded = if (reason.isNullOrBlank()) {
            outcome
        } else {
            "$outcome: ${reason.replace('\n', ' ').take(OUTCOME_REASON_CHARS)}"
        }
        val changed = dao.finishWithLease(
            id = task.id,
            expectedLeaseToken = expectedLeaseToken,
            state = state,
            outcome = recorded,
            lastRunId = runId,
            nextRunAtEpochMs = next,
            consecutiveFailures = failures,
            nowEpochMs = now,
        ) == 1
        if (changed && next != null) scheduler.arm(task.id, next)
        return changed
    }

    private fun nextRun(cron: String, timezone: String, afterEpochMs: Long): Long? {
        val expression = CronExpression.parse(cron).getOrNull() ?: return null
        val zone = if (timezone.isBlank()) deviceZone() else runCatching { ZoneId.of(timezone) }.getOrNull() ?: return null
        return expression.nextAfter(afterEpochMs, zone)
    }

    suspend fun resetInterrupted(): Int = dao.resetRunning(clock())

    /** Re-arms every active task, persisting the new `nextRunAtEpochMs` before scheduling work. */
    suspend fun rearmAll() {
        val now = clock()
        for (task in dao.all()) {
            if (task.state != ScheduledTaskState.ACTIVE) continue
            val next = nextRun(task.cron, task.timezone, now)
            if (next == null) {
                dao.pause(task.id, now)
                continue
            }
            if (dao.updateNextRun(task.id, next, now) != 1) continue
            scheduler.arm(task.id, next)
            scheduler.armAlarm(task.id, next)
        }
    }

    private fun ScheduledTaskEntity.toView(): ScheduledTaskView = ScheduledTaskView(
        id = id,
        name = name,
        prompt = prompt,
        cron = cron,
        timezone = timezone,
        state = state,
        nextRunAtEpochMs = nextRunAtEpochMs,
        lastRunAtEpochMs = lastRunAtEpochMs,
        lastOutcome = lastOutcome,
        consecutiveFailures = consecutiveFailures,
    )

    private companion object {
        const val OUTCOME_REASON_CHARS = 200
    }
}

/**
 * Process-level cold-start execution of one unattended scheduled task under [ScheduledRunPolicy]:
 * exposes ONLY pre-approved read-only tool schemas, refuses any interactive/write tool immediately
 * without waiting for confirmation, and awaits the run's terminal state before returning.
 */
suspend fun executeScheduledTaskRun(
    task: ScheduledTaskView,
    store: RunStore,
    createConversation: suspend (conversationId: String, title: String) -> Unit,
    registry: ToolRegistry,
    provider: LlmProvider,
    credential: ProviderCredential,
    modelId: ModelId,
    systemPrompt: String?,
    options: GenerationOptions,
    history: List<Message> = emptyList(),
    onRunStarted: ((Run) -> Unit)? = null,
    onUsage: ((runId: String, usage: com.niro.core.contracts.StreamEvent.Usage) -> Unit)? = null,
): Result<ScheduledExecutionResult> {
    val conversationId = UUID.randomUUID().toString()
    return try {
        createConversation(conversationId, task.name)
        val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = GenerationEngine(
                store = store,
                scope = runnerScope,
                clock = { System.currentTimeMillis() },
                newId = { UUID.randomUUID().toString() },
                onUsage = onUsage,
                onRunStarted = onRunStarted,
            )
            val scopedAuth = ScheduledRunPolicy.authorization()
            val toolDriver = ToolRoundDriver(
                runner = ToolRoundRunner(
                    registry = registry,
                    authorization = scopedAuth,
                    executor = ToolExecutor(),
                    // Unattended runs never block waiting for a human confirmation prompt.
                    confirm = { false },
                ),
            )
            // Only advertise read-only tools approved for unattended execution.
            val readOnlySchemas = options.tools.filterKeys { it in ScheduledRunPolicy.APPROVED_TOOLS }
            val scopedOptions = options.copy(tools = readOnlySchemas)

            val admission = engine.sendOrQueue(
                conversationId = ConversationId(conversationId),
                text = task.prompt,
                provider = provider,
                credential = credential,
                modelId = modelId,
                systemPrompt = systemPrompt,
                history = history,
                options = scopedOptions,
                queueIfBusy = false,
            )
            val accepted = when (admission) {
                is SendAdmission.Direct -> admission
                is SendAdmission.Queued -> return Result.failure(IllegalStateException("a scheduled run cannot be queued"))
                is SendAdmission.Rejected -> return Result.failure(IllegalStateException("the scheduled run was rejected: ${admission.reason}"))
            }

            val roundPump = runnerScope.launch {
                engine.overlayFor(ConversationId(conversationId)).collect { overlay ->
                    if (overlay != null &&
                        overlay.runId == accepted.runId.value &&
                        overlay.state == RunState.WAITING_FOR_TOOL &&
                        overlay.pendingToolCalls.isNotEmpty()
                    ) {
                        val scope = ToolExecutionScope(
                            runId = overlay.runId,
                            conversationId = conversationId,
                        )
                        when (val outcome = toolDriver.onWaitingForTool(overlay.runId, overlay.pendingToolCalls, scope)) {
                            is ToolRoundOutcome.Produced -> {
                                val cont = engine.continueWithToolResults(RunId(outcome.runId), outcome.results)
                                if (cont == ToolContinuation.CONTINUE_REQUIRED) {
                                    engine.stopRun(RunId(outcome.runId))
                                }
                            }
                            ToolRoundOutcome.Ignored -> Unit
                        }
                    }
                }
            }

            try {
                // Wait until the engine clears the live overlay (terminal state reached and persisted).
                engine.overlayFor(ConversationId(conversationId)).first { overlay ->
                    overlay == null || overlay.runId != accepted.runId.value
                }
            } finally {
                roundPump.cancel()
                toolDriver.forget(accepted.runId.value)
            }

            val settledRun = store.findRun(accepted.runId)
            val terminalState = settledRun?.state
            when (terminalState) {
                RunState.COMPLETED, null -> {
                    val lastErr = engine.lastError.value
                    if (settledRun == null && lastErr != null) {
                        Result.failure(lastErr)
                    } else {
                        Result.success(ScheduledExecutionResult(accepted.runId.value, conversationId))
                    }
                }
                else -> Result.failure(
                    IllegalStateException(
                        settledRun.errorCode ?: engine.lastError.value?.message ?: "scheduled run ended with state $terminalState",
                    ),
                )
            }
        } finally {
            runnerScope.cancel()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}

object ScheduledTasksProvider {

    @Volatile
    private var installed: ScheduledTaskRepository? = null

    /** The engine-backed executor. Installed in [com.niro.chat.NiroApplication.onCreate]. */
    @Volatile
    var executor: ScheduledRunExecutor? = null

    fun install(repository: ScheduledTaskRepository) {
        installed = repository
    }

    fun uninstall() {
        installed = null
        executor = null
    }

    val repository: ScheduledTaskRepository? get() = installed

    val port: ScheduledTaskPort? get() = installed
}

/** Runs one task's prompt to terminal completion and returns its run & conversation ids. */
fun interface ScheduledRunExecutor {
    suspend fun run(task: ScheduledTaskView): Result<ScheduledExecutionResult>
}
