package com.niro.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 7 -> 8: the message embedding index behind project retrieval.
 *
 * Additive only: one table, two indices, no rebuild and no row rewriting, so every conversation,
 * message, run, tool call, project, schedule and run event survives verbatim.
 *
 * The vector is a BLOB of little-endian IEEE-754 float32 values with its `dimension` stored beside it,
 * because SQLite has no vector type here and cosine similarity is computed in Kotlin. Storing the
 * dimension is what lets a reader drop a vector produced by a different model instead of comparing
 * two arrays of different lengths and calling the result a match.
 *
 * The foreign key cascades: an embedding for a message that no longer exists is garbage, and SQLite
 * can say so here because this is a CREATE TABLE rather than an ALTER TABLE.
 */
object Migration7To8 {

    val STATEMENTS: List<String> = EmbeddingsSchema.STATEMENTS
}

val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Migration7To8.STATEMENTS.forEach(db::execSQL)
    }
}
