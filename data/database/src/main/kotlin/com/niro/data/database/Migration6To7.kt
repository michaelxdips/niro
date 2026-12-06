package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 6 -> 7: the scheduled task table.
 *
 * Additive only: one table and two indices, no rebuild, no rewrite, so conversations, messages, runs,
 * tool calls, attachments, projects and the run event log survive verbatim. The DDL is the constant
 * from [ScheduledTasksSchema], so the text this migration runs is the text the JVM test executes.
 *
 * The foreign key to `conversations` cascades on delete: a schedule that pointed at a deleted chat
 * would fire into nothing, and SQLite can express that here because this is a CREATE TABLE and not an
 * `ALTER TABLE`. A task with no conversation is legal and starts a new one per run.
 */
object Migration6To7 {

    val STATEMENTS: List<String> = ScheduledTasksSchema.STATEMENTS
}

val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration6To7.STATEMENTS.forEach(db::execSQL)
    }
}
