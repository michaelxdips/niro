package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 5 -> 6: projects, the project reference on a conversation, and the run event log.
 *
 * One migration for the whole wave on purpose. Two features need durable state here (Projects and
 * crash recovery) and both were built against the same version, so shipping two version bumps would
 * make one of them untestable: a 5 -> 6 step that only creates `projects` would leave the run log
 * landing in a step nobody wrote. Every statement below is a constant from the object that owns it,
 * so the text the migration runs is the text the JVM tests execute ([ProjectSql], [RunEventsSchema]).
 *
 * All of it is additive. No table is rebuilt, no row is rewritten, so history, runs, tool calls,
 * attachments and branch selections survive verbatim. `conversations.projectId` is nullable with no
 * default exactly because `ALTER TABLE` cannot attach a foreign key in SQLite without rebuilding the
 * table: the reference is cleared by [ProjectDao.deleteProject] inside its own transaction, and a
 * `defaultValue` here would force that rebuild and make Room reject the migrated schema.
 *
 * `run_events` carries BEFORE UPDATE and BEFORE DELETE triggers that abort. The DAO already exposes
 * insert and select only; the triggers are what makes "append-only" a property of the database rather
 * than a promise made by a Kotlin class.
 */
object Migration5To6 {

    val STATEMENTS: List<String> = listOf(
        ProjectSql.CREATE_TABLE,
        ProjectSql.CREATE_INDEX_UPDATED_AT,
        ProjectSql.ADD_PROJECT_ID_TO_CONVERSATIONS,
        ProjectSql.CREATE_INDEX_CONVERSATIONS_PROJECT_ID,
    ) + RunEventsSchema.STATEMENTS
}

val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration5To6.STATEMENTS.forEach(db::execSQL)
    }
}
