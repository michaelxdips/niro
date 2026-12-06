package com.niro.data.database

import android.database.sqlite.SQLiteDatabase
import java.io.File

/** What the on-disk database file is, decided *before* Room is allowed to open it. */
sealed interface DatabaseCompatibility {
    /** No database file (or an empty one): Room creates the schema normally. */
    data object Missing : DatabaseCompatibility

    /** A file this build can open. [needsMigration] is true when it predates [ChatDatabase.VERSION]. */
    data class Supported(val storedVersion: Int, val needsMigration: Boolean) : DatabaseCompatibility

    /** Written by a newer build than this one. Opening it with this build's schema would corrupt it. */
    data class FutureVersion(val storedVersion: Int, val supportedVersion: Int) : DatabaseCompatibility

    /** Present but not ours, or not readable. Fail closed rather than let Room throw on every start. */
    data class Unreadable(val storedVersion: Int?, val reason: String) : DatabaseCompatibility
}

/**
 * Read-only preflight for the chat database file (gap matrix SH-01 / PS-09).
 *
 * Room's own failure mode for an incompatible file is an exception thrown from inside
 * `databaseBuilder`, i.e. a crash loop on every launch with no explanation. This gate answers the
 * question first: an unknown/foreign file, a newer schema, or a wiped `room_master_table` is reported
 * as a value the app can show, so the user can export/reset instead of watching the app die.
 *
 * [classify] is pure and unit-tested on the JVM; [inspect] is the Android read-only probe.
 */
object DatabasePreflight {

    const val SUPPORTED_VERSION: Int = ChatDatabase.VERSION

    /**
     * Identity hash Room writes into `room_master_table` for [SUPPORTED_VERSION]. It is verified
     * against the committed `schemas/<version>.json` by `DatabasePreflightTest`, so a schema edit that
     * forgot to update this constant fails the build's tests instead of shipping.
     */
    const val EXPECTED_IDENTITY_HASH: String = "8202f522f888ac95785bc5fb56e24f3f"

    fun classify(
        storedVersion: Int?,
        storedIdentity: String?,
        supportedVersion: Int = SUPPORTED_VERSION,
        expectedIdentity: String = EXPECTED_IDENTITY_HASH,
    ): DatabaseCompatibility = when {
        storedVersion == null || storedVersion == 0 -> DatabaseCompatibility.Missing
        storedVersion > supportedVersion ->
            DatabaseCompatibility.FutureVersion(storedVersion = storedVersion, supportedVersion = supportedVersion)
        storedVersion < supportedVersion -> DatabaseCompatibility.Supported(storedVersion, needsMigration = true)
        // Same version but not the identity we wrote: the file was produced by another schema (or the
        // identity row was lost). Room would fail its own validation; say so up front.
        storedIdentity == null ->
            DatabaseCompatibility.Unreadable(storedVersion, "room_master_table identity is missing")
        storedIdentity != expectedIdentity ->
            DatabaseCompatibility.Unreadable(storedVersion, "room_master_table identity does not match schema v$supportedVersion")
        else -> DatabaseCompatibility.Supported(storedVersion, needsMigration = false)
    }

    /** Reads `PRAGMA user_version` and Room's identity row without creating, migrating or writing. */
    fun inspect(databaseFile: File): DatabaseCompatibility {
        if (!databaseFile.isFile || databaseFile.length() == 0L) return DatabaseCompatibility.Missing
        var database: SQLiteDatabase? = null
        return try {
            database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
            val version = database.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            val identity = if (hasRoomMasterTable(database)) {
                database.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            } else {
                null
            }
            classify(version, identity)
        } catch (failure: Exception) {
            // The type is enough to explain the failure; the message can contain the file path and is
            // not needed for the user-facing text.
            DatabaseCompatibility.Unreadable(null, failure.javaClass.simpleName)
        } finally {
            try {
                database?.close()
            } catch (_: Exception) {
                // Closing a read-only handle cannot fail in a way the caller can act on.
            }
        }
    }

    /**
     * The call the app makes before `Room.databaseBuilder`. Throws with an actionable message for the
     * two states this build must never open; returns [DatabaseCompatibility.Missing] or
     * [DatabaseCompatibility.Supported] otherwise.
     */
    fun requireOpenable(databaseFile: File): DatabaseCompatibility {
        val compatibility = inspect(databaseFile)
        when (compatibility) {
            is DatabaseCompatibility.FutureVersion -> throw IllegalStateException(futureVersionMessage(compatibility))
            is DatabaseCompatibility.Unreadable -> throw IllegalStateException(unreadableMessage(compatibility))
            else -> return compatibility
        }
    }

    /** User-facing explanation for [DatabaseCompatibility.FutureVersion]; contains no file content. */
    fun futureVersionMessage(compatibility: DatabaseCompatibility.FutureVersion): String =
        "Chat database was written by a newer version of Niro " +
            "(stored schema ${compatibility.storedVersion}, this build supports ${compatibility.supportedVersion}). " +
            "Update the app or reset the database; opening it with this build would lose data."

    /** User-facing explanation for [DatabaseCompatibility.Unreadable]; contains no file content. */
    fun unreadableMessage(compatibility: DatabaseCompatibility.Unreadable): String =
        "Chat database cannot be verified (${compatibility.reason}). " +
            "Refusing to open it; reset the database after exporting any history you need."

    private fun hasRoomMasterTable(database: SQLiteDatabase): Boolean =
        database.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'room_master_table' LIMIT 1", null)
            .use { cursor -> cursor.moveToFirst() }
}
