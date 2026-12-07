package com.niro.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Scheduled-task SQL, as constants so the JVM schema tests run exactly the text Room compiles (same
 * convention as [ChatSql], [ProjectSql] and [ToolCallSql]).
 *
 * Every state change is a conditional UPDATE that returns the number of rows written. That is the
 * refusal rule, expressed in SQL rather than in a Kotlin `if`: a paused task cannot be claimed for a
 * run, an unclaimed task cannot be finished, and a task that is already paused cannot be paused twice
 * and report success. A caller that ignores the returned count is the only way to break it.
 */
object ScheduledTaskSql {

    /** `OR IGNORE` keeps a retried create idempotent instead of duplicating the task. */
    const val INSERT = """
        INSERT OR IGNORE INTO scheduled_tasks
            (id, name, prompt, conversationId, cron, timezone, state, nextRunAtEpochMs,
             lastRunAtEpochMs, lastOutcome, lastRunId, consecutiveFailures,
             createdAtEpochMs, updatedAtEpochMs)
        VALUES
            (:id, :name, :prompt, :conversationId, :cron, :timezone, :state, :nextRunAtEpochMs,
             NULL, NULL, NULL, 0, :nowEpochMs, :nowEpochMs)
    """

    /**
     * Tasks that are due. `state` is compared to a literal on purpose: a parameter would let a caller
     * ask for `running` rows and run a task twice.
     */
    const val DUE = """
        SELECT * FROM scheduled_tasks
        WHERE state = 'active' AND nextRunAtEpochMs IS NOT NULL AND nextRunAtEpochMs <= :nowEpochMs
        ORDER BY nextRunAtEpochMs, id
        LIMIT :limit
    """

    const val ALL = "SELECT * FROM scheduled_tasks ORDER BY createdAtEpochMs DESC, id"

    const val BY_ID = "SELECT * FROM scheduled_tasks WHERE id = :id"

    /**
     * Atomically takes ownership of one due task. Zero rows means "someone else already has it, it is
     * paused, or its next run moved": the caller must not run it.
     */
    const val CLAIM = """
        UPDATE scheduled_tasks
        SET state = 'running', lastRunAtEpochMs = :nowEpochMs, updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'active'
          AND nextRunAtEpochMs IS NOT NULL AND nextRunAtEpochMs <= :nowEpochMs
    """

    /**
     * The same claim for an explicit "run now": the schedule is ignored because the user asked, but
     * `state` still decides, so a paused task cannot be forced to run.
     */
    const val CLAIM_NOW = """
        UPDATE scheduled_tasks
        SET state = 'running', lastRunAtEpochMs = :nowEpochMs, updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'active'
    """

    /** Atomically takes ownership of one due task with a unique firing lease token in `lastRunId`. */
    const val CLAIM_WITH_LEASE = """
        UPDATE scheduled_tasks
        SET state = 'running', lastRunAtEpochMs = :nowEpochMs, lastRunId = :leaseToken,
            updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'active'
          AND nextRunAtEpochMs IS NOT NULL AND nextRunAtEpochMs <= :nowEpochMs
    """

    /** Atomically claims a task for immediate execution while enforcing the firing lease token. */
    const val CLAIM_NOW_WITH_LEASE = """
        UPDATE scheduled_tasks
        SET state = 'running', lastRunAtEpochMs = :nowEpochMs, lastRunId = :leaseToken,
            updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'active'
    """

    /** Only a claimed (`running`) task can be finished, so a late result cannot overwrite a newer one. */
    const val FINISH = """
        UPDATE scheduled_tasks
        SET state = :state, lastOutcome = :outcome, lastRunId = :lastRunId,
            nextRunAtEpochMs = :nextRunAtEpochMs, consecutiveFailures = :consecutiveFailures,
            updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'running'
    """

    /** Lease-checked completion: writes zero rows if reset + re-claim replaced this firing's lease. */
    const val FINISH_WITH_LEASE = """
        UPDATE scheduled_tasks
        SET state = :state, lastOutcome = :outcome, lastRunId = :lastRunId,
            nextRunAtEpochMs = :nextRunAtEpochMs, consecutiveFailures = :consecutiveFailures,
            updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'running' AND lastRunId = :expectedLeaseToken
    """

    const val UPDATE_NEXT_RUN = """
        UPDATE scheduled_tasks
        SET nextRunAtEpochMs = :nextRunAtEpochMs, updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'active'
    """

    const val PAUSE = """
        UPDATE scheduled_tasks
        SET state = 'paused', nextRunAtEpochMs = NULL, updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state IN ('active', 'running')
    """

    const val RESUME = """
        UPDATE scheduled_tasks
        SET state = 'active', nextRunAtEpochMs = :nextRunAtEpochMs, consecutiveFailures = 0,
            updatedAtEpochMs = :nowEpochMs
        WHERE id = :id AND state = 'paused'
    """

    const val DELETE = "DELETE FROM scheduled_tasks WHERE id = :id"

    /**
     * Boot-time repair: a `running` row whose process died is put back to `active` and its next fire
     * time recomputed by the scheduler, never left claiming a run that no longer exists.
     */
    const val RESET_RUNNING = """
        UPDATE scheduled_tasks
        SET state = 'active', lastOutcome = 'interrupted', updatedAtEpochMs = :nowEpochMs
        WHERE state = 'running'
    """

    const val COUNT_BY_STATE = "SELECT COUNT(*) FROM scheduled_tasks WHERE state = :state"
}

@Dao
interface ScheduledTaskDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(task: ScheduledTaskEntity): Long

    /** Live list for the Tasks screen. Sorted newest first, which is the order the screen shows. */
    @Query(ScheduledTaskSql.ALL)
    fun tasks(): Flow<List<ScheduledTaskEntity>>

    @Query(ScheduledTaskSql.DUE)
    suspend fun due(nowEpochMs: Long, limit: Int = 32): List<ScheduledTaskEntity>

    /** One-shot list for the scheduler and the tools; [tasks] is the same rows as a live query. */
    @Query(ScheduledTaskSql.ALL)
    suspend fun all(): List<ScheduledTaskEntity>

    @Query(ScheduledTaskSql.BY_ID)
    suspend fun byId(id: String): ScheduledTaskEntity?

    @Query(ScheduledTaskSql.CLAIM)
    suspend fun claim(id: String, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.CLAIM_NOW)
    suspend fun claimNow(id: String, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.CLAIM_WITH_LEASE)
    suspend fun claimWithLease(id: String, leaseToken: String, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.CLAIM_NOW_WITH_LEASE)
    suspend fun claimNowWithLease(id: String, leaseToken: String, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.FINISH)
    suspend fun finish(
        id: String,
        state: String,
        outcome: String,
        lastRunId: String?,
        nextRunAtEpochMs: Long?,
        consecutiveFailures: Int,
        nowEpochMs: Long,
    ): Int

    @Query(ScheduledTaskSql.FINISH_WITH_LEASE)
    suspend fun finishWithLease(
        id: String,
        expectedLeaseToken: String,
        state: String,
        outcome: String,
        lastRunId: String?,
        nextRunAtEpochMs: Long?,
        consecutiveFailures: Int,
        nowEpochMs: Long,
    ): Int

    @Query(ScheduledTaskSql.UPDATE_NEXT_RUN)
    suspend fun updateNextRun(id: String, nextRunAtEpochMs: Long, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.PAUSE)
    suspend fun pause(id: String, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.RESUME)
    suspend fun resume(id: String, nextRunAtEpochMs: Long, nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.DELETE)
    suspend fun delete(id: String): Int

    @Query(ScheduledTaskSql.RESET_RUNNING)
    suspend fun resetRunning(nowEpochMs: Long): Int

    @Query(ScheduledTaskSql.COUNT_BY_STATE)
    suspend fun countInState(state: String): Int
}
