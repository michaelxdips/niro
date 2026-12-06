package com.niro.chat.migration

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.data.database.ChatDatabase
import com.niro.data.database.RunEventEntity
import com.niro.data.database.RunEventKind
import com.niro.data.database.RunEventsSchema
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schema 8 on a real device, against the database Room builds from the entity declarations.
 *
 * The JVM suites already prove every migration step against SQLite; this test asks the question a
 * migration test cannot: does the schema the app actually opens carry all nine tables of version 8,
 * and does the append-only guard exist and bite on an Android SQLite build. A fresh database is the
 * interesting one, because there Room creates tables from entities and triggers come only from
 * [RunEventsSchema.callback], which is wired in the composition root.
 */
@RunWith(AndroidJUnit4::class)
class Schema8IntegrityDeviceTest {

    private lateinit var database: ChatDatabase

    @Before
    fun openFreshDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            ChatDatabase::class.java,
        ).addCallback(RunEventsSchema.callback()).build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private fun tables(): Set<String> =
        database.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'")
            .use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }

    private fun columns(table: String): Set<String> =
        database.openHelper.writableDatabase.query("PRAGMA table_info(`$table`)").use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
            }
        }

    @Test
    fun versionIsEightAndTheWaveFourTablesExist() {
        assertEquals(8, ChatDatabase.VERSION)
        val tables = tables()
        for (table in listOf("message_embeddings", "scheduled_tasks", "run_events", "projects")) {
            assertTrue("missing table $table, present: $tables", table in tables)
        }
    }

    @Test
    fun messageEmbeddingsCarriesTheCompositeKeyAndVectorColumns() {
        val columns = columns("message_embeddings")

        assertTrue(columns.containsAll(listOf("messageId", "model", "projectId", "conversationId")))
        assertTrue(columns.containsAll(listOf("dimension", "vector", "sourceHash", "embeddedAtEpochMs")))
        val indexes = database.openHelper.writableDatabase
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'message_embeddings'")
            .use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        assertTrue("index on (projectId, model) is missing, present: $indexes", "index_message_embeddings_projectId_model" in indexes)
        assertTrue("index on conversationId is missing, present: $indexes", "index_message_embeddings_conversationId" in indexes)
    }

    @Test
    fun scheduledTasksAndProjectsKeepTheirColumns() {
        assertTrue(
            columns("scheduled_tasks").containsAll(
                listOf("id", "name", "prompt", "cron", "timezone", "state", "nextRunAtEpochMs", "conversationId"),
            ),
        )
        assertTrue(
            columns("projects").containsAll(
                listOf("id", "name", "systemInstructions", "createdAtEpochMs", "updatedAtEpochMs"),
            ),
        )
    }

    @Test
    fun runEventsIsAppendOnlyOnDevice() = runBlocking {
        val dao = database.runEventDao()
        val event = RunEventEntity(
            runId = "run-append-only",
            conversationId = "conversation-append-only",
            kind = RunEventKind.CHECKPOINT,
            payload = "{}",
            createdAtEpochMs = 1_700_000_000_000L,
        )
        val id = dao.append(event)
        assertTrue(id > 0)
        assertEquals(1, dao.eventsForRun(event.runId).size)

        val triggers = database.openHelper.writableDatabase
            .query("SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'run_events'")
            .use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        assertEquals(setOf("run_events_no_update", "run_events_no_delete"), triggers)

        val sql = database.openHelper.writableDatabase
        try {
            sql.execSQL("UPDATE run_events SET kind = 'rewritten' WHERE runId = '${event.runId}'")
            fail("UPDATE was accepted by an append-only table")
        } catch (expected: SQLiteException) {
            assertTrue(expected.message.orEmpty().contains("append-only"))
        }
        try {
            sql.execSQL("DELETE FROM run_events WHERE runId = '${event.runId}'")
            fail("DELETE was accepted by an append-only table")
        } catch (expected: SQLiteException) {
            assertTrue(expected.message.orEmpty().contains("append-only"))
        }

        assertEquals(RunEventKind.CHECKPOINT, dao.eventsForRun(event.runId).single().kind)
    }
}
