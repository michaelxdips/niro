package com.niro.data.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Append-only log of what a Run was doing at each durable boundary.
 *
 * The message row already stores the partial answer (the checkpoint writer owns that), so this table
 * stores *lifecycle* facts: a checkpoint was crossed, a tool round started, the foreground service
 * timed out, the user stopped, the Run settled. Together they answer "was this turn interrupted
 * mid-flight?" without re-deriving it from an overlay that no longer exists after process death.
 *
 * Append-only is enforced twice: this DAO exposes insert and select only, and the migrated schema
 * carries BEFORE UPDATE / BEFORE DELETE triggers that abort. No foreign key on purpose: deleting a
 * conversation must not erase the evidence that its Run was interrupted before the user could read
 * the banner, and an orphan row is cheap.
 *
 * Schema 6 is assembled by the integrator; [RunEventsSchema] holds the exact DDL that migration and
 * [RunEventDao] must agree on.
 */
@Entity(
    tableName = "run_events",
    indices = [
        Index(value = ["runId"]),
        Index(value = ["conversationId", "createdAtEpochMs"]),
        Index(value = ["kind"]),
    ],
)
data class RunEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: String,
    val conversationId: String,
    /** Assistant message the Run is writing; empty when the event predates the placeholder. */
    val messageId: String = "",
    /** One of [RunEventKind]; stored as text so a new kind needs no migration. */
    val kind: String,
    /** Opaque JSON. Readers must ignore keys they do not know. */
    val payload: String? = null,
    val createdAtEpochMs: Long,
)

/** Kinds written by the engine, the foreground service and the Stop path. */
object RunEventKind {
    /** A streaming checkpoint crossed the durable barrier. */
    const val CHECKPOINT = "run.checkpoint"

    /** The Run asked for tools and is waiting for them to execute. */
    const val WAITING_FOR_TOOL = "run.waiting_for_tool"

    /** One executed tool round was handed back to the provider. */
    const val TOOL_ROUND = "run.tool_round"

    /** The iteration budget is spent; the turn waits for an explicit Continue. */
    const val BUDGET_PAUSED = "run.budget_paused"

    /** The foreground service ran out of its time slice (Android 15 onTimeout). */
    const val FOREGROUND_TIMEOUT = "run.foreground_timeout"

    /** Stop arrived before a requested tool could run; synthetic results were written. */
    const val STOPPED_MID_ROUND = "run.stopped_mid_round"

    /** Terminal marker. A Run whose newest event is this one is not resumable. */
    const val SETTLED = "run.settled"

    /** Every kind that means "still unfinished" for the banner query. */
    val UNFINISHED: Set<String> = setOf(
        CHECKPOINT,
        WAITING_FOR_TOOL,
        TOOL_ROUND,
        BUDGET_PAUSED,
        FOREGROUND_TIMEOUT,
        STOPPED_MID_ROUND,
    )
}

/**
 * DDL for the append-only table, kept next to the entity so [Migration5To6Test] can run exactly the
 * text the integrator's Migration5To6 will execute.
 */
object RunEventsSchema {

    const val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS `run_events` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `runId` TEXT NOT NULL,
            `conversationId` TEXT NOT NULL,
            `messageId` TEXT NOT NULL,
            `kind` TEXT NOT NULL,
            `payload` TEXT,
            `createdAtEpochMs` INTEGER NOT NULL
        )
    """

    const val NO_UPDATE_TRIGGER = """
        CREATE TRIGGER IF NOT EXISTS `run_events_no_update`
        BEFORE UPDATE ON `run_events`
        BEGIN
            SELECT RAISE(ABORT, 'run_events is append-only');
        END
    """

    const val NO_DELETE_TRIGGER = """
        CREATE TRIGGER IF NOT EXISTS `run_events_no_delete`
        BEFORE DELETE ON `run_events`
        BEGIN
            SELECT RAISE(ABORT, 'run_events is append-only');
        END
    """

    /** Executed in this order by Migration5To6. */
    val STATEMENTS: List<String> = listOf(
        CREATE_TABLE,
        "CREATE INDEX IF NOT EXISTS `index_run_events_runId` ON `run_events` (`runId`)",
        "CREATE INDEX IF NOT EXISTS `index_run_events_conversationId_createdAtEpochMs` " +
            "ON `run_events` (`conversationId`, `createdAtEpochMs`)",
        "CREATE INDEX IF NOT EXISTS `index_run_events_kind` ON `run_events` (`kind`)",
        NO_UPDATE_TRIGGER,
        NO_DELETE_TRIGGER,
    )

    /**
     * Installs the append-only guards on every open.
     *
     * A migration runs the statements above, but a *fresh* database is created by Room from the
     * entity declarations, and triggers are not part of that description: without this callback a new
     * install would have the table and no guard, so "append-only" would depend on how the file came
     * to exist. Issued with `IF NOT EXISTS` on every open, which makes it idempotent for both paths.
     */
    fun callback(): androidx.room.RoomDatabase.Callback = object : androidx.room.RoomDatabase.Callback() {
        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = installTriggers(db)

        override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) = installTriggers(db)

        private fun installTriggers(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(NO_UPDATE_TRIGGER)
            db.execSQL(NO_DELETE_TRIGGER)
        }
    }
}
