package com.niro.data.database

import java.sql.Connection
import java.sql.SQLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Run-event DDL on the real SQLite engine, independent of the device test. The integrator composes
 * [RunEventsSchema.STATEMENTS] into Migration5To6, so this is the executable form of that contract:
 * columns, indices, append-only triggers, and the banner query all behave as the DAO expects.
 */
class RunEventsSchemaTest {

    private fun migrated(): Connection = SqliteTestSupport.open().apply {
        createStatement().use { statement ->
            RunEventsSchema.STATEMENTS.forEach(statement::execute)
        }
    }

    private fun Connection.append(runId: String, kind: String, at: Long, conversation: String = "conv-1") {
        createStatement().use { statement ->
            statement.execute(
                "INSERT INTO run_events (runId, conversationId, messageId, kind, payload, createdAtEpochMs) " +
                    "VALUES ('$runId', '$conversation', 'msg-1', '$kind', NULL, $at)",
            )
        }
    }

    @Test
    fun `the table has the columns the entity declares`() {
        migrated().use { connection ->
            val columns = connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA table_info(`run_events`)").use { rows ->
                    buildMap {
                        while (rows.next()) put(rows.getString("name"), rows.getString("type"))
                    }
                }
            }
            assertEquals(
                mapOf(
                    "id" to "INTEGER",
                    "runId" to "TEXT",
                    "conversationId" to "TEXT",
                    "messageId" to "TEXT",
                    "kind" to "TEXT",
                    "payload" to "TEXT",
                    "createdAtEpochMs" to "INTEGER",
                ),
                columns,
            )
        }
    }

    @Test
    fun `the three declared indices exist`() {
        migrated().use { connection ->
            val names = connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'run_events'",
                ).use { rows ->
                    buildSet { while (rows.next()) add(rows.getString(1)) }
                }
            }
            assertTrue("runId index missing, was $names", "index_run_events_runId" in names)
            assertTrue(
                "conversation index missing, was $names",
                "index_run_events_conversationId_createdAtEpochMs" in names,
            )
            assertTrue("kind index missing, was $names", "index_run_events_kind" in names)
        }
    }

    @Test
    fun `append succeeds while update and delete abort`() {
        migrated().use { connection ->
            connection.append("run-1", RunEventKind.CHECKPOINT, 1_000)
            try {
                connection.createStatement().use { it.execute("UPDATE run_events SET kind = 'run.settled'") }
                fail("run_events must refuse UPDATE")
            } catch (_: SQLException) {
                // expected
            }
            try {
                connection.createStatement().use { it.execute("DELETE FROM run_events") }
                fail("run_events must refuse DELETE")
            } catch (_: SQLException) {
                // expected
            }
            val count = connection.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM run_events").use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
            assertEquals(1, count)
        }
    }

    @Test
    fun `the banner query hides a run whose newest event settled`() {
        migrated().use { connection ->
            connection.append("run-live", RunEventKind.CHECKPOINT, 1_000)
            connection.append("run-live", RunEventKind.FOREGROUND_TIMEOUT, 2_000)
            connection.append("run-done", RunEventKind.CHECKPOINT, 1_500, conversation = "conv-2")
            connection.append("run-done", RunEventKind.SETTLED, 3_000, conversation = "conv-2")

            val resumable = connection.createStatement().use { statement ->
                statement.executeQuery(RunEventSql.RESUMABLE_RUNS).use { rows ->
                    buildList {
                        while (rows.next()) add(rows.getString("runId") to rows.getString("lastKind"))
                    }
                }
            }

            assertEquals(listOf("run-live" to RunEventKind.FOREGROUND_TIMEOUT), resumable)
        }
    }
}
