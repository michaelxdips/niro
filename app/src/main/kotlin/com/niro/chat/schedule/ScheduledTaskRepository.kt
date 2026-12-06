package com.niro.chat.schedule

import com.niro.data.database.ScheduledTaskDao
import com.niro.data.database.ScheduledTaskEntity
import com.niro.data.database.ScheduledTaskOutcome
import com.niro.data.database.ScheduledTaskState
import com.niro.tool.builtin.CronExpression
import com.niro.tool.builtin.ScheduledTaskInput
import com.niro.tool.builtin.ScheduledTaskPort
import com.niro.tool.builtin.ScheduledTaskView
import java.time.ZoneId
import java.util.UUID

/**
 * One owner for the task clock: the store computes the next fire time, arms the scheduler and
 * records the outcome, so `task_create`, the Tasks screen and the worker cannot disagree about when
 * a task runs next.
 *
 * Every state change goes through the conditional SQL in `ScheduledTaskSql` and checks the returned
 * row count. A refused transition is reported as `false`, never as a success with an unchanged row.
 */
class ScheduledTaskRepository(
    private val dao: ScheduledTaskDao,
    private val scheduler: TaskScheduler,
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
        // The claim happens in the worker, so a task paused between this check and the firing is
        // refused there instead of running anyway.
        scheduler.arm(id, clock(), force = true)
        return true
    }

    /**
     * Runs one firing if it still owns the task. Returns false when the claim was refused (already
     * running, paused, deleted, or its fire time moved) and true when it was handled, whether the run
     * succeeded or failed: the outcome is durable either way.
     */
    suspend fun runClaimed(taskId: String, force: Boolean): Boolean {
        val now = clock()
        val claimed = if (force) dao.claimNow(taskId, now) else dao.claim(taskId, now)
        if (claimed != 1) return false
        val task = dao.byId(taskId) ?: return false
        val executor = ScheduledTasksProvider.executor
        if (executor == null) {
            finish(task, ScheduledTaskOutcome.FAILED, runId = null, reason = "no run executor is installed in this build")
            return true
        }
        val result = runCatching { executor.run(task.toView()) }.getOrElse { error ->
            Result.failure(IllegalStateException(error.message ?: error::class.simpleName ?: "the run failed"))
        }
        if (result.isSuccess) {
            finish(task, ScheduledTaskOutcome.OK, runId = result.getOrNull())
        } else {
            finish(task, ScheduledTaskOutcome.FAILED, runId = null, reason = result.exceptionOrNull()?.message)
        }
        return true
    }

    /**
     * Records the outcome and arms the next firing, or pauses the task when it keeps failing. The
     * reason, when there is one, is stored with the outcome so the Tasks screen can show why a task
     * stopped instead of only that it did.
     */
    private suspend fun finish(
        task: ScheduledTaskEntity,
        outcome: String,
        runId: String?,
        reason: String? = null,
    ) {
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
        val changed = dao.finish(
            id = task.id,
            state = state,
            outcome = recorded,
            lastRunId = runId,
            nextRunAtEpochMs = next,
            consecutiveFailures = failures,
            nowEpochMs = now,
        ) == 1
        if (changed && next != null) scheduler.arm(task.id, next)
    }

    private fun nextRun(cron: String, timezone: String, afterEpochMs: Long): Long? {
        val expression = CronExpression.parse(cron).getOrNull() ?: return null
        val zone = if (timezone.isBlank()) deviceZone() else runCatching { ZoneId.of(timezone) }.getOrNull() ?: return null
        return expression.nextAfter(afterEpochMs, zone)
    }

    /**
     * A process that died mid-run leaves a `running` row. Boot puts it back to `active` before
     * re-arming, so a task is never stuck claiming a run that no longer exists.
     */
    suspend fun resetInterrupted(): Int = dao.resetRunning(clock())

    /** Re-arms every active task. Called at boot and after the device time zone changes. */
    suspend fun rearmAll() {
        val now = clock()
        for (task in dao.all()) {
            if (task.state != ScheduledTaskState.ACTIVE) continue
            val next = nextRun(task.cron, task.timezone, now)
            if (next == null) {
                dao.pause(task.id, now)
                continue
            }
            scheduler.arm(task.id, next)
            // Also armed as an alarm: WorkManager's own database is not guaranteed to survive a
            // reboot, and a task the user created must not vanish because of that.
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
 * Install point for the pieces the platform constructs (BroadcastReceiver, Worker) and for the two
 * tools, none of which can be handed dependencies.
 *
 * A null repository is a build where scheduling was never wired; the worker reports nothing and the
 * tools say so, instead of pretending a task exists.
 */
object ScheduledTasksProvider {

    @Volatile
    private var installed: ScheduledTaskRepository? = null

    /** The engine-backed executor. The composition root installs one; until then runs fail loudly. */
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

    /** The port `task_create` and `task_control` write through. */
    val port: ScheduledTaskPort? get() = installed
}

/** Runs one task's prompt as a normal Run, and returns its run id. */
fun interface ScheduledRunExecutor {
    suspend fun run(task: ScheduledTaskView): Result<String>
}
