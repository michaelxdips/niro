package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 4 → 5: the integer keyset cursor on `messages` (MEGA_PLAN §9 N3).
 *
 * Additive: one column is appended and two indices are created. No row is rewritten beyond the
 * backfill of the new column, so history, Runs, branch selections and attachment references survive
 * verbatim.
 *
 * The backfill copies SQLite's `rowid`, which is unique per table and already in insertion order ,
 * that is why every pre-existing row gets a distinct cursor without a renumbering pass, and why
 * migrated history keeps the exact order it had before the upgrade. The column is *named* `seq` and
 * not `rowid` on purpose: a column named `rowid` shadows the implicit one, so the backfill would read
 * NULL for every existing row instead of the cursor it needs.
 *
 * Insert remains the only writer of the column ([ChatSql.INSERT_MESSAGE]); the `DEFAULT 0` exists so
 * that `ALTER TABLE` can add a NOT NULL column to a populated table. A cursor value may never repeat,
 * so `index_messages_seq` is UNIQUE: two rows sharing a cursor would let a page boundary skip one.
 *
 * Index names and column order match the Room entity declaration exactly, so a mismatch makes Room
 * reject the migrated schema at open time instead of running with an unindexed page query.
 */
object Migration4To5 {

    val STATEMENTS: List<String> = listOf(
        "ALTER TABLE `messages` ADD COLUMN `seq` INTEGER NOT NULL DEFAULT 0",
        // Only reachable while the cursor is still empty for old rows; new inserts compute their own.
        "UPDATE `messages` SET `seq` = `rowid`",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_messages_seq` ON `messages` (`seq`)",
        "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_seq` ON `messages` (`conversationId`, `seq`)",
    )
}

val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration4To5.STATEMENTS.forEach(db::execSQL)
    }
}
