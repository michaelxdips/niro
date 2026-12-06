package com.niro.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** The banner row: newest event of a Run that never reached a terminal marker. */
data class ResumableRun(
    val runId: String,
    val conversationId: String,
    val messageId: String,
    val lastKind: String,
    val lastEventAtEpochMs: Long,
) {
    val interrupted: Boolean get() = lastKind != RunEventKind.SETTLED
}

/**
 * Insert/select only: no update, no delete. The SQL triggers installed by [RunEventsSchema] refuse
 * both at the engine level too, so a mistake elsewhere cannot rewrite history.
 */
@Dao
interface RunEventDao {

    @Insert
    suspend fun append(event: RunEventEntity): Long

    @Query("SELECT * FROM run_events WHERE runId = :runId ORDER BY id")
    suspend fun eventsForRun(runId: String): List<RunEventEntity>

    @Query("SELECT * FROM run_events WHERE runId = :runId ORDER BY id DESC LIMIT 1")
    suspend fun latestForRun(runId: String): RunEventEntity?

    /**
     * Newest event per Run, minus the Runs that settled. Ordered so the banner shows the most
     * recently interrupted turn first. A flow, so the banner disappears the moment a Run settles.
     */
    @Query(RunEventSql.RESUMABLE_RUNS)
    fun resumableRuns(): Flow<List<ResumableRun>>
}

/** Query text as a constant so the append-only contract is reviewable in one place. */
object RunEventSql {
    const val RESUMABLE_RUNS: String =
        "SELECT events.runId AS runId, " +
            "events.conversationId AS conversationId, " +
            "events.messageId AS messageId, " +
            "events.kind AS lastKind, " +
            "events.createdAtEpochMs AS lastEventAtEpochMs " +
            "FROM run_events AS events " +
            "INNER JOIN (SELECT runId AS groupedRunId, MAX(id) AS latestId FROM run_events GROUP BY runId) " +
            "AS latest ON events.id = latest.latestId " +
            "WHERE events.kind != '" + RunEventKind.SETTLED + "' " +
            "ORDER BY events.createdAtEpochMs DESC"
}

/**
 * Process-wide append point for callers that cannot hold a DAO: the foreground service runs in its
 * own component with no composition root. Installing the DAO once at startup keeps the service
 * writing the real table instead of a second connection, and an uninstalled writer fails closed
 * (returns false) rather than pretending the checkpoint reached disk.
 */
fun interface RunEventWriter {
    suspend fun append(event: RunEventEntity): Long
}

object RunEvents {

    @Volatile
    private var writer: RunEventWriter? = null

    fun install(writer: RunEventWriter) {
        this.writer = writer
    }

    fun uninstall() {
        writer = null
    }

    /** True only when the row reached the database. */
    suspend fun append(event: RunEventEntity): Boolean {
        val target = writer ?: return false
        return runCatching { target.append(event) }.isSuccess
    }

    val installed: Boolean get() = writer != null
}
