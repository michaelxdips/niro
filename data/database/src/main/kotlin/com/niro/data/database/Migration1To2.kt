package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 1 → 2, the first real migration. It is deliberately additive, and it does the same thing a
 * cold start does to a database that was mid-generation when the process died:
 *
 * 1. `messages.status` / `errorCode` / `textVersion` are added (no data loss, no table rebuild);
 * 2. every Run that v1 left non-terminal is terminalized. No writer survives a migration, so "still
 *    running" would be a lie; this is the same decision `cancelInterruptedRuns` makes at startup;
 * 3. messages that were left unfinalized under such a Run are finalized with status `cancelled`, so
 *    history never shows an answer that is "streaming" forever;
 * 4. `runs.activeSlot` is added and the unique index `(conversationId, activeSlot)` is created.
 *    Every pre-existing Run is terminal by then, so all slots are NULL and the index cannot conflict.
 *
 * The statements live in [STATEMENTS] so the unit tests can execute exactly this SQL against a real
 * SQLite engine (see `Migration1To2Test`); [MIGRATION_1_2] is the thin Room shell around it.
 */
object Migration1To2 {

    /**
     * Milliseconds since the epoch, in SQLite, so the migration has no parameters and stays replayable
     * from a schema dump alone.
     */
    private const val NOW_MS = "CAST(strftime('%s','now') AS INTEGER) * 1000"

    val STATEMENTS: List<String> = listOf(
        "ALTER TABLE messages ADD COLUMN status TEXT NOT NULL DEFAULT 'complete'",
        "ALTER TABLE messages ADD COLUMN errorCode TEXT",
        "ALTER TABLE messages ADD COLUMN textVersion INTEGER NOT NULL DEFAULT 0",
        // A v1 row that is still mutable was, by definition, mid-stream when the process ended.
        "UPDATE messages SET status = 'streaming' WHERE finalizedAtEpochMs IS NULL AND runId IS NOT NULL",
        // Reading history must not need the Run table for the common case of a finished answer.
        "UPDATE messages SET status = 'complete' WHERE finalizedAtEpochMs IS NOT NULL",
        "ALTER TABLE runs ADD COLUMN activeSlot INTEGER",
        """
        UPDATE runs
        SET state = 'CANCELLED',
            errorCode = COALESCE(errorCode, 'migration_terminalized'),
            endedAtEpochMs = COALESCE(endedAtEpochMs, $NOW_MS),
            activeSlot = NULL
        WHERE state IN (${RunStateSql.NON_TERMINAL_LIST})
        """,
        // A terminal Run with no end time is a v1 inconsistency; give it one instead of leaving a
        // row that contradicts invariant "terminal ⇒ endedAt".
        "UPDATE runs SET endedAtEpochMs = $NOW_MS WHERE state IN (${RunStateSql.TERMINAL_LIST}) AND endedAtEpochMs IS NULL",
        // Everything is terminal now, so this closes exactly the rows a dead writer left open.
        """
        UPDATE messages
        SET finalizedAtEpochMs = $NOW_MS, status = 'cancelled'
        WHERE finalizedAtEpochMs IS NULL AND runId IN (SELECT id FROM runs WHERE state IN (${RunStateSql.TERMINAL_LIST}))
        """,
        // Index names match the Room-declared indices exactly: a mismatch makes Room reject the
        // migrated schema at open time instead of silently running with an unindexed table.
        "CREATE UNIQUE INDEX IF NOT EXISTS index_runs_conversationId_activeSlot ON runs (conversationId, activeSlot)",
        "CREATE INDEX IF NOT EXISTS index_messages_conversationId_branchId_createdAtEpochMs " +
            "ON messages (conversationId, branchId, createdAtEpochMs)",
        "CREATE INDEX IF NOT EXISTS index_messages_runId ON messages (runId)",
    )
}

val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration1To2.STATEMENTS.forEach(db::execSQL)
    }
}
