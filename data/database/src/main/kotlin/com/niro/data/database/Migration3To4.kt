package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 3 → 4: the executed tool-call audit table.
 *
 * Additive only, no existing table is rewritten, so a user's history, runs, selections and attachment
 * references are untouched. The table starts empty because the app never stored a tool call before this
 * version; there is no backfill that could invent one.
 *
 * The foreign key is part of the table definition (not a trigger) because SQLite enforces it once and
 * in every code path: deleting a Run drops its tool calls, which keeps "a tool call belongs to a Run"
 * true even when history is deleted through [ChatSql].
 *
 * Index names match the Room-declared indices exactly, so a mismatch makes Room reject the migrated
 * schema at open time instead of silently running with unindexed lookups.
 */
object Migration3To4 {

    val STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `tool_calls` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `runId` TEXT NOT NULL,
            `messageId` TEXT NOT NULL,
            `callId` TEXT NOT NULL,
            `toolName` TEXT NOT NULL,
            `arguments` TEXT NOT NULL,
            `output` TEXT NOT NULL,
            `isError` INTEGER NOT NULL,
            `startedAtEpochMs` INTEGER NOT NULL,
            `endedAtEpochMs` INTEGER NOT NULL,
            FOREIGN KEY(`runId`) REFERENCES `runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """,
        "CREATE INDEX IF NOT EXISTS `index_tool_calls_runId` ON `tool_calls` (`runId`)",
        "CREATE INDEX IF NOT EXISTS `index_tool_calls_messageId` ON `tool_calls` (`messageId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tool_calls_runId_callId` ON `tool_calls` (`runId`, `callId`)",
    )
}

val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration3To4.STATEMENTS.forEach(db::execSQL)
    }
}
