package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Durable tool-call audit: the same round cannot be written twice, a deleted Run leaves no orphan rows,
 * and both lookup paths (per Run, per message) read back what was written.
 *
 * The SQL under test is [ToolCallSql.INSERT] / [ToolCallSql.FOR_RUN] / [ToolCallSql.FOR_MESSAGE], i.e.
 * exactly the text [ToolCallDao] compiles. Room cannot be opened off-device here, so the SQLite engine is
 * the closest honest proof.
 */
class ToolCallPersistenceTest {

    @Test
    fun insertingTheSameRoundTwiceLeavesExactlyOneRow() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            seedRunnableRun(connection)

            assertTrue(SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c1", output = "first"))
            assertFalse(
                "the same (runId, callId) must be ignored, not inserted again",
                SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c1", output = "second"),
            )

            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls"))
            val stored = SqliteTestSupport.query(connection, ToolCallSql.FOR_RUN, "runId" to "r1") {
                it.getString("output")
            }
            assertEquals(listOf("first"), stored)
        }
    }

    @Test
    fun callsAreReadablePerRunAndPerMessage() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            seedRunnableRun(connection)
            SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c1", startedAtEpochMs = 10L)
            SqliteTestSupport.seedToolCall(
                connection,
                runId = "r1",
                callId = "c2",
                messageId = "a2",
                toolName = "file_write",
                isError = true,
                startedAtEpochMs = 20L,
            )

            val forRun = SqliteTestSupport.query(connection, ToolCallSql.FOR_RUN, "runId" to "r1") {
                Triple(it.getString("callId"), it.getString("toolName"), it.getInt("isError") == 1)
            }
            assertEquals(
                listOf(Triple("c1", "file_read", false), Triple("c2", "file_write", true)),
                forRun,
            )

            val forMessage = SqliteTestSupport.query(connection, ToolCallSql.FOR_MESSAGE, "messageId" to "a2") {
                it.getString("callId")
            }
            assertEquals(listOf("c2"), forMessage)
        }
    }

    @Test
    fun deletingTheRunCascadesToItsToolCalls() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            seedRunnableRun(connection)
            SqliteTestSupport.seedRun(connection, id = "r2", state = "COMPLETED", endedAtEpochMs = 2_000L)
            SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c1")
            SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c2")
            SqliteTestSupport.seedToolCall(connection, runId = "r2", callId = "c3")

            SqliteTestSupport.exec(connection, "DELETE FROM runs WHERE id = :id", "id" to "r1")

            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls WHERE runId = 'r1'"))
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls WHERE runId = 'r2'"))
        }
    }

    @Test
    fun aToolCallCannotReferenceAMissingRun() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")

            val thrown = runCatching {
                SqliteTestSupport.seedToolCall(connection, runId = "missing", callId = "c1")
            }.isFailure

            assertTrue("the FK must reject a tool call whose Run does not exist", thrown)
            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls"))
        }
    }

    private fun seedRunnableRun(connection: java.sql.Connection, runId: String = "r1") {
        SqliteTestSupport.seedConversation(connection)
        SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi")
        SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", runId = runId)
        SqliteTestSupport.seedMessage(connection, id = "a2", content = "second answer", runId = runId)
        SqliteTestSupport.seedRun(connection, id = runId)
    }
}
