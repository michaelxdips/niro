package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.sql.Connection

/**
 * Schema 5 -> 6 against a real SQLite engine.
 *
 * The assertion that matters is the first one: the hand-written DDL is compared to the committed Room
 * schema for version 6, field by field and index by index. Room validates that same description when
 * it opens a migrated file, so a column that is nullable here and NOT NULL there would fail on a
 * user's device rather than in this test.
 *
 * Two features share this step (Projects and the run-event log), which is why the tests are split per
 * feature while the migration is one object: a partial step would leave one of them unreachable.
 */
class Migration5To6Test {

    private val schema = SchemaJson.load(6)

    @Test
    fun `projects table matches the Room declaration`() {
        val connection = SqliteTestSupport.openV6()
        connection.use {
            assertEquals(schema.fields("projects").toSet(), SqliteTestSupport.tableFields(it, "projects"))
            assertEquals(schema.indices("projects").toSet(), SqliteTestSupport.tableIndices(it, "projects"))
        }
    }

    @Test
    fun `run events table matches the Room declaration`() {
        val connection = SqliteTestSupport.openV6()
        connection.use {
            assertEquals(
                schema.fields("run_events").toSet(),
                SqliteTestSupport.tableFields(it, "run_events"),
            )
            assertEquals(
                schema.indices("run_events").toSet(),
                SqliteTestSupport.tableIndices(it, "run_events"),
            )
        }
    }

    @Test
    fun `conversations gain a nullable project reference with its index`() {
        val connection = SqliteTestSupport.openV6()
        connection.use {
            val projectId = SqliteTestSupport.tableFields(it, "conversations")
                .single { field -> field.columnName == "projectId" }
            assertEquals("TEXT", projectId.affinity)
            // Nullable and with no default: ALTER TABLE cannot attach a foreign key, so the
            // reference is cleared by the DAO instead of ON DELETE SET NULL.
            assertEquals(false, projectId.notNull)
            assertNull(projectId.defaultValue)
            assertTrue(
                SqliteTestSupport.tableIndices(it, "conversations")
                    .any { index -> index.name == "index_conversations_projectId" },
            )
            assertEquals(
                schema.fields("conversations").toSet(),
                SqliteTestSupport.tableFields(it, "conversations"),
            )
            assertEquals(
                schema.indices("conversations").toSet(),
                SqliteTestSupport.tableIndices(it, "conversations"),
            )
        }
    }

    @Test
    fun `existing history survives the migration and starts unfiled`() {
        val connection = SqliteTestSupport.openV5()
        connection.use {
            SqliteTestSupport.seedConversation(it, conversationId = "c9")
            SqliteTestSupport.seedMessage(it, id = "m9", conversationId = "c9", content = "keep me")
            val before = SqliteTestSupport.message(it, "m9")

            SqliteTestSupport.migrateToV6(it)

            assertEquals(before["content"], SqliteTestSupport.message(it, "m9")["content"])
            assertEquals(
                null,
                SqliteTestSupport.scalar(it, "SELECT projectId FROM conversations WHERE id = 'c9'"),
            )
            assertEquals(6, (SqliteTestSupport.scalar(it, "PRAGMA user_version") as Number).toInt())
        }
    }

    @Test
    fun `events append and cannot be rewritten or deleted`() {
        val connection = SqliteTestSupport.openV6()
        connection.use {
            insertEvent(it, kind = RunEventKind.CHECKPOINT)
            assertEquals(1L, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM run_events") as Number).toLong())

            assertAborts(connection, "UPDATE run_events SET kind = 'run.settled' WHERE runId = 'r1'")
            assertAborts(connection, "DELETE FROM run_events WHERE runId = 'r1'")
            assertEquals(1L, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM run_events") as Number).toLong())
        }
    }

    @Test
    fun `the resumable banner query stops seeing a run once it settles`() {
        val connection = SqliteTestSupport.openV6()
        connection.use {
            insertEvent(it, kind = RunEventKind.WAITING_FOR_TOOL)
            assertEquals(
                listOf("r1"),
                SqliteTestSupport.query(it, RunEventSql.RESUMABLE_RUNS) { row -> row.getString("runId") },
            )

            insertEvent(it, kind = RunEventKind.SETTLED)

            assertTrue(
                SqliteTestSupport.query(it, RunEventSql.RESUMABLE_RUNS) { row -> row.getString("runId") }.isEmpty(),
            )
        }
    }

    private fun insertEvent(connection: Connection, kind: String) {
        SqliteTestSupport.exec(
            connection,
            "INSERT INTO run_events (runId, conversationId, messageId, kind, payload, createdAtEpochMs) " +
                "VALUES (:runId, :conversationId, :messageId, :kind, NULL, :createdAtEpochMs)",
            "runId" to "r1",
            "conversationId" to "c1",
            "messageId" to "a1",
            "kind" to kind,
            "createdAtEpochMs" to 1_000L,
        )
    }

    private fun assertAborts(connection: Connection, sql: String) {
        try {
            connection.createStatement().use { it.execute(sql) }
            fail("the statement should have been refused: $sql")
        } catch (expected: java.sql.SQLException) {
            assertTrue(
                "unexpected failure: ${expected.message}",
                expected.message.orEmpty().contains("append-only"),
            )
        }
    }
}
