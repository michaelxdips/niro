package com.niro.chat.migration

import android.database.sqlite.SQLiteException
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.data.database.ChatDatabase
import com.niro.data.database.RunEventKind
import com.niro.data.database.RunEventsSchema
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schema 6, run_events table only. The rest of Migration5To6 is assembled by the integrator from
 * every worker's DDL; this test proves this worker's statements on a real device against the
 * committed version-5 schema and leaves the merged validation to the integrator's single migration.
 *
 * What must hold: the table exists with the entity's columns and indices, a row can be appended, and
 * both UPDATE and DELETE are refused by the append-only triggers.
 */
@RunWith(AndroidJUnit4::class)
class Migration5To6Test {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ChatDatabase::class.java,
    )

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val databaseName = "niro-migration-5-6-test.db"

    @Before
    fun removeStaleFile() {
        context.deleteDatabase(databaseName)
    }

    @After
    fun removeTestFile() {
        context.deleteDatabase(databaseName)
    }

    private fun migrate(): SupportSQLiteDatabase {
        val database = helper.createDatabase(databaseName, 5)
        assertEquals(5, database.version)
        RunEventsSchema.STATEMENTS.forEach(database::execSQL)
        return database
    }

    @Test
    fun runEventsTableHasTheEntityColumns() {
        val database = migrate()
        try {
            val columns = database.query("PRAGMA table_info(`run_events`)").use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(cursor.getColumnIndexOrThrow("name")), cursor.getInt(cursor.getColumnIndexOrThrow("notnull")))
                    }
                }
            }
            assertEquals(
                setOf("id", "runId", "conversationId", "messageId", "kind", "payload", "createdAtEpochMs"),
                columns.keys,
            )
            assertEquals(1, columns["id"])
            assertEquals(1, columns["runId"])
            assertEquals(1, columns["conversationId"])
            assertEquals(1, columns["messageId"])
            assertEquals(1, columns["kind"])
            assertEquals(0, columns["payload"])
            assertEquals(1, columns["createdAtEpochMs"])
        } finally {
            database.close()
        }
    }

    @Test
    fun runEventsIndicesExist() {
        val database = migrate()
        try {
            val indices = database.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'run_events'",
            ).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }
            assertTrue("runId index missing, was $indices", "index_run_events_runId" in indices)
            assertTrue(
                "conversation timeline index missing, was $indices",
                "index_run_events_conversationId_createdAtEpochMs" in indices,
            )
            assertTrue("kind index missing, was $indices", "index_run_events_kind" in indices)
        } finally {
            database.close()
        }
    }

    @Test
    fun appendIsAllowedButUpdateAndDeleteAreRefused() {
        val database = migrate()
        try {
            database.execSQL(
                "INSERT INTO run_events (runId, conversationId, messageId, kind, payload, createdAtEpochMs) " +
                    "VALUES ('run-1', 'conv-1', 'msg-1', ?, '{}', 1000)",
                arrayOf(RunEventKind.CHECKPOINT),
            )
            assertEquals(1, database.scalarInt("SELECT COUNT(*) FROM run_events"))

            try {
                database.execSQL("UPDATE run_events SET kind = 'run.settled' WHERE runId = 'run-1'")
                fail("run_events must refuse UPDATE")
            } catch (_: SQLiteException) {
                // expected
            }
            try {
                database.execSQL("DELETE FROM run_events WHERE runId = 'run-1'")
                fail("run_events must refuse DELETE")
            } catch (_: SQLiteException) {
                // expected
            }
            assertEquals("the original row is untouched", 1, database.scalarInt("SELECT COUNT(*) FROM run_events"))
        } finally {
            database.close()
        }
    }

    @Test
    fun theBannerQuerySeesTheNewestUnfinishedRunOnly() {
        val database = migrate()
        try {
            assertEquals(0, database.scalarInt("SELECT COUNT(*) FROM run_events"))
            database.execSQL(
                "INSERT INTO run_events (runId, conversationId, messageId, kind, payload, createdAtEpochMs) " +
                    "VALUES ('run-live', 'conv-1', 'msg-1', ?, NULL, 2000)",
                arrayOf(RunEventKind.FOREGROUND_TIMEOUT),
            )
            database.execSQL(
                "INSERT INTO run_events (runId, conversationId, messageId, kind, payload, createdAtEpochMs) " +
                    "VALUES ('run-done', 'conv-2', 'msg-2', ?, NULL, 3000)",
                arrayOf(RunEventKind.SETTLED),
            )

            val unfinished = database.query(
                "SELECT events.runId FROM run_events AS events " +
                    "INNER JOIN (SELECT runId AS groupedRunId, MAX(id) AS latestId FROM run_events GROUP BY runId) " +
                    "AS latest ON events.id = latest.latestId " +
                    "WHERE events.kind != ? ORDER BY events.createdAtEpochMs DESC",
                arrayOf(RunEventKind.SETTLED),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }

            assertEquals("a settled run must not appear in the banner", listOf("run-live"), unfinished)
            assertNotNull(RunEventsSchema.NO_UPDATE_TRIGGER)
            assertNotNull(RunEventsSchema.NO_DELETE_TRIGGER)
        } finally {
            database.close()
        }
    }

    private fun SupportSQLiteDatabase.scalarInt(sql: String, vararg args: Any?): Int =
        query(sql, args).use {
            assertTrue("query returned no rows: $sql", it.moveToFirst())
            it.getInt(0)
        }
}
