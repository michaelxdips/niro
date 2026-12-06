package com.niro.chat.migration

import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.data.database.ChatDatabase
import com.niro.data.database.MIGRATION_3_4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schema 3 -> 4 on a real device, against the committed export in `data/database/schemas` (packaged
 * into the test APK by `app/build.gradle.kts`).
 *
 * The app's live database is already at version 4, so the helper never touches it: every test builds
 * a brand-new file from the schema-3 asset, runs the production [MIGRATION_3_4] on it and validates
 * the result against the schema-4 export (identity hash included).
 */
@RunWith(AndroidJUnit4::class)
class Migration3To4DeviceTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ChatDatabase::class.java,
    )

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val databaseName = "niro-migration-3-4-test.db"

    @Before
    fun removeStaleFile() {
        context.deleteDatabase(databaseName)
    }

    @After
    fun removeTestFile() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun schema3AssetMigratesTo4WithHistoryIntact() {
        // 1. Fresh copy of the version-3 schema, not the device's version-4 file.
        val v3 = helper.createDatabase(databaseName, 3)
        try {
            assertEquals(3, v3.version)
            v3.execSQL(
                "INSERT INTO conversations (id, title, createdAtEpochMs, updatedAtEpochMs, selectedBranchId) " +
                    "VALUES ('conv-1', 'Before upgrade', 1000, 2000, NULL)",
            )
            v3.execSQL(
                "INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning, " +
                    "finalizedAtEpochMs, createdAtEpochMs, runId, status, errorCode, textVersion) " +
                    "VALUES ('msg-1', 'conv-1', NULL, 'branch-1', 'ASSISTANT', 'kept text', NULL, 3000, 2500, 'run-1', 'complete', NULL, 2)",
            )
            v3.execSQL(
                "INSERT INTO runs (id, conversationId, userMessageId, assistantMessageId, providerId, modelId, " +
                    "state, startedAtEpochMs, endedAtEpochMs, errorCode, activeSlot) " +
                    "VALUES ('run-1', 'conv-1', 'msg-1', 'msg-1', 'provider', 'model', 'COMPLETED', 2400, 3000, NULL, NULL)",
            )
        } finally {
            v3.close()
        }

        // 2. The production migration, then Room's own schema-4 validation (identity hash + tables).
        val v4 = helper.runMigrationsAndValidate(databaseName, 4, true, MIGRATION_3_4)
        try {
            assertEquals(4, v4.version)

            assertEquals("Before upgrade", v4.scalarString("SELECT title FROM conversations WHERE id = 'conv-1'"))
            assertEquals("kept text", v4.scalarString("SELECT content FROM messages WHERE id = 'msg-1'"))
            assertEquals(2, v4.scalarInt("SELECT textVersion FROM messages WHERE id = 'msg-1'"))
            assertEquals("COMPLETED", v4.scalarString("SELECT state FROM runs WHERE id = 'run-1'"))
            assertEquals(2400L, v4.scalarLong("SELECT startedAtEpochMs FROM runs WHERE id = 'run-1'"))

            // The new table starts empty: nothing pretends a tool call happened before this version.
            assertEquals(0, v4.scalarInt("SELECT COUNT(*) FROM tool_calls"))
        } finally {
            v4.close()
        }
    }

    @Test
    fun migratedToolCallTableEnforcesForeignKeyAndUniqueCallId() {
        helper.createDatabase(databaseName, 3).use { v3 ->
            v3.execSQL(
                "INSERT INTO runs (id, conversationId, userMessageId, assistantMessageId, providerId, modelId, " +
                    "state, startedAtEpochMs, endedAtEpochMs, errorCode, activeSlot) " +
                    "VALUES ('run-1', 'conv-1', 'user-1', 'assistant-1', 'provider', 'model', 'COMPLETED', 1, 2, NULL, NULL)",
            )
        }

        val v4 = helper.runMigrationsAndValidate(databaseName, 4, true, MIGRATION_3_4)
        try {
            // Room turns this on for every runtime connection; the test helper does not, so enable it
            // here before asserting the foreign key and cascade the migrated schema declares.
            v4.execSQL("PRAGMA foreign_keys = ON")
            assertEquals(1, v4.scalarInt("PRAGMA foreign_keys"))

            v4.execSQL(INSERT_TOOL_CALL, arrayOf("run-1", "assistant-1", "call-1"))
            assertEquals(1, v4.scalarInt("SELECT COUNT(*) FROM tool_calls"))

            // (runId, callId) is unique: a re-emitted round cannot be persisted twice.
            try {
                v4.execSQL(INSERT_TOOL_CALL, arrayOf("run-1", "assistant-1", "call-1"))
                fail("duplicate (runId, callId) must be refused by the migrated schema")
            } catch (_: SQLiteConstraintException) {
                // expected
            }

            // A tool call without a Run is refused, and one that loses its Run is removed with it.
            try {
                v4.execSQL(INSERT_TOOL_CALL, arrayOf("missing-run", "assistant-1", "call-2"))
                fail("orphan tool call must be refused while foreign keys are enforced")
            } catch (_: SQLiteConstraintException) {
                // expected
            }
            v4.execSQL("DELETE FROM runs WHERE id = 'run-1'")
            assertEquals(0, v4.scalarInt("SELECT COUNT(*) FROM tool_calls"))
        } finally {
            v4.close()
        }
    }

    private fun SupportSQLiteDatabase.scalarString(sql: String, vararg args: Any?): String? =
        query(sql, args).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun SupportSQLiteDatabase.scalarInt(sql: String, vararg args: Any?): Int =
        query(sql, args).use {
            assertTrue("query returned no rows: $sql", it.moveToFirst())
            it.getInt(0)
        }

    private fun SupportSQLiteDatabase.scalarLong(sql: String, vararg args: Any?): Long =
        query(sql, args).use {
            assertTrue("query returned no rows: $sql", it.moveToFirst())
            it.getLong(0)
        }

    private companion object {
        const val INSERT_TOOL_CALL =
            "INSERT INTO tool_calls (runId, messageId, callId, toolName, arguments, output, isError, " +
                "startedAtEpochMs, endedAtEpochMs) VALUES (?, ?, ?, 'fs_read', '{}', 'ok', 0, 10, 20)"
    }
}
