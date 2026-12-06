package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 2 → 3: the attachment reference table.
 *
 * Additive only, no existing table is rewritten, so a user's history, runs and selections are
 * untouched. The foreign key is part of the table definition (not a trigger) because SQLite enforces
 * it once and in every code path: deleting a message drops its attachment rows, which is what keeps the
 * orphan sweeper from treating a dead reference as a live one.
 *
 * The SQL lives in [STATEMENTS] so `Migration2To3Test` can run exactly this text against a real SQLite
 * engine; [MIGRATION_2_3] is the thin Room shell around it.
 */
object Migration2To3 {

    val STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS `attachments` (
            `messageId` TEXT NOT NULL,
            `token` TEXT NOT NULL,
            `mimeType` TEXT NOT NULL,
            `byteSize` INTEGER NOT NULL,
            `sha256` TEXT NOT NULL,
            `storedName` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `finalizedAtEpochMs` INTEGER,
            PRIMARY KEY(`messageId`, `token`),
            FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """,
        // Index names match the Room-declared indices exactly: a mismatch makes Room reject the
        // migrated schema at open time instead of silently running with unindexed lookups.
        "CREATE INDEX IF NOT EXISTS `index_attachments_sha256` ON `attachments` (`sha256`)",
        "CREATE INDEX IF NOT EXISTS `index_attachments_storedName` ON `attachments` (`storedName`)",
    )
}

val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration2To3.STATEMENTS.forEach(db::execSQL)
    }
}
