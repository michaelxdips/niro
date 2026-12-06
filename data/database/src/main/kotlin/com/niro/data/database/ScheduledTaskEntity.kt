package com.niro.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One standing automation: a prompt that runs on a cron schedule without a chat turn behind it.
 *
 * `state` is the only source of truth for whether a task may run. There is deliberately no separate
 * `enabled` flag: two booleans that must agree is how a paused task ends up scheduled anyway. The
 * allowed values live in [ScheduledTaskState], and every state change in [ScheduledTaskSql] is a
 * conditional UPDATE, so a transition the state machine does not allow writes zero rows instead of
 * silently succeeding.
 *
 * `conversationId` is nullable because a task may be created before it has ever run. When it points
 * at a conversation, deleting that conversation deletes the task: a standing job that writes into a
 * thread that no longer exists would fail on every future tick with no way for the user to see why.
 *
 * Schema 7 is assembled by the integrator; [ScheduledTasksSchema] holds the exact DDL that the
 * migration and [ScheduledTaskDao] must agree on.
 */
@Entity(
    tableName = "scheduled_tasks",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        // The due query is `state = 'active' AND nextRunAtEpochMs <= now`, ordered by that column.
        Index(value = ["state", "nextRunAtEpochMs"]),
        // SQLite needs an index on the child column of a foreign key, or every conversation delete
        // scans this table.
        Index(value = ["conversationId"]),
    ],
)
data class ScheduledTaskEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** The user prompt handed to a fresh run. Stored verbatim; it is not a secret. */
    val prompt: String,
    val conversationId: String?,
    /** Five-field cron: minute hour day-of-month month day-of-week. */
    val cron: String,
    /** IANA zone id used to interpret [cron]. Empty means the device zone at run time. */
    val timezone: String,
    /** One of [ScheduledTaskState]. */
    val state: String,
    /** Next fire time, or null when the task is paused and therefore not scheduled. */
    val nextRunAtEpochMs: Long?,
    val lastRunAtEpochMs: Long?,
    /** Short outcome code of the last run, for the Tasks screen. Null until the first run. */
    val lastOutcome: String?,
    /** Run id of the last attempt, so the transcript can be opened from the task. */
    val lastRunId: String?,
    /** Reset on a successful run; reaching [ScheduledTaskState.MAX_FAILURES] pauses the task. */
    val consecutiveFailures: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

/** Task lifecycle. Stored as text so a new value needs no migration. */
object ScheduledTaskState {
    const val ACTIVE = "active"
    const val PAUSED = "paused"
    const val RUNNING = "running"

    /** A task that fails this many times in a row pauses itself instead of retrying forever. */
    const val MAX_FAILURES = 5

    val ALL: Set<String> = setOf(ACTIVE, PAUSED, RUNNING)
}

/** Outcome codes written to `lastOutcome`. */
object ScheduledTaskOutcome {
    const val OK = "ok"
    const val FAILED = "failed"
    const val DENIED = "denied"

    /** A run that was claimed but never finished: the process died or the boot reset it. */
    const val INTERRUPTED = "interrupted"
}

/**
 * DDL for `scheduled_tasks`, kept next to the entity so the integrator's Migration6To7 test can run
 * exactly the text the migration executes. Column order, affinity, nullability and the foreign key
 * clause mirror what Room generates from the entity above.
 */
object ScheduledTasksSchema {

    const val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS `scheduled_tasks` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `prompt` TEXT NOT NULL,
            `conversationId` TEXT,
            `cron` TEXT NOT NULL,
            `timezone` TEXT NOT NULL,
            `state` TEXT NOT NULL,
            `nextRunAtEpochMs` INTEGER,
            `lastRunAtEpochMs` INTEGER,
            `lastOutcome` TEXT,
            `lastRunId` TEXT,
            `consecutiveFailures` INTEGER NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`id`),
            FOREIGN KEY(`conversationId`) REFERENCES `conversations`(`id`)
                ON UPDATE NO ACTION ON DELETE CASCADE
        )
    """

    const val CREATE_INDEX_DUE = "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_state_nextRunAtEpochMs` " +
        "ON `scheduled_tasks` (`state`, `nextRunAtEpochMs`)"

    const val CREATE_INDEX_CONVERSATION = "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_conversationId` " +
        "ON `scheduled_tasks` (`conversationId`)"

    /** Executed in this order by Migration6To7. */
    val STATEMENTS: List<String> = listOf(
        CREATE_TABLE,
        CREATE_INDEX_DUE,
        CREATE_INDEX_CONVERSATION,
    )
}
