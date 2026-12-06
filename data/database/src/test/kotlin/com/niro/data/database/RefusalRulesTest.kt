package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The refusal rules, executed as the SQL the DAO ships ([ChatSql]) against a migrated database.
 *
 * These are the rules that make durable history trustworthy: a finished or stopped answer cannot be
 * overwritten by a late callback, a second finalization is refused, and one conversation cannot own two
 * live Runs.
 */
class RefusalRulesTest {

    @Test
    fun streamingWriteIsRefusedAfterTheMessageIsFinalized() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)

            assertEquals(1, chunk(connection, content = "Hel"))
            val first = SqliteTestSupport.message(connection, "a1")
            assertEquals("Hel", first["content"])
            assertEquals(MessageStatus.STREAMING, first["status"])
            assertEquals(1, (first["textVersion"] as Number).toInt())

            assertEquals(1, chunk(connection, content = "Hello"))
            assertEquals(2, (SqliteTestSupport.message(connection, "a1")["textVersion"] as Number).toInt())

            assertEquals(1, finalize(connection, content = "Hello"))

            assertEquals("late chunk must be refused", 0, chunk(connection, content = "Hello, world"))
            val durable = SqliteTestSupport.message(connection, "a1")
            assertEquals("Hello", durable["content"])
            assertEquals(2, (durable["textVersion"] as Number).toInt())
            assertNotNull(durable["finalizedAtEpochMs"])
        }
    }

    @Test
    fun secondFinalizationIsRefused() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)
            assertEquals(1, finalize(connection, content = "first"))
            assertEquals(0, finalize(connection, content = "second"))
            assertEquals("first", SqliteTestSupport.message(connection, "a1")["content"])
        }
    }

    @Test
    fun streamingWriteIsRefusedOnceTheRunIsTerminalEvenIfTheMessageIsMutable() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)
            // Stop: the Run goes terminal first, the finalize of the row happens after it.
            assertEquals(
                1,
                SqliteTestSupport.exec(
                    connection,
                    ChatSql.UPDATE_RUN_STATE,
                    "runId" to "r1",
                    "state" to "CANCELLED",
                    "endedAtEpochMs" to 5_000L,
                    "errorCode" to null,
                ),
            )
            assertNull(SqliteTestSupport.message(connection, "a1")["finalizedAtEpochMs"])
            assertEquals("a stopped Run must refuse new output", 0, chunk(connection, content = "zombie"))
            assertEquals("", SqliteTestSupport.message(connection, "a1")["content"])
        }
    }

    @Test
    fun streamingWriteIsRefusedForAnotherRunsMessage() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)
            assertEquals(
                0,
                SqliteTestSupport.exec(
                    connection,
                    ChatSql.WRITE_STREAMING_CHUNK,
                    "messageId" to "a1",
                    "runId" to "some-other-run",
                    "content" to "hijack",
                    "reasoning" to null,
                ),
            )
            assertEquals("", SqliteTestSupport.message(connection, "a1")["content"])
        }
    }

    @Test
    fun stopKeepsWhateverStreamedAndMarksTheRowTerminal() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)
            assertEquals(1, chunk(connection, content = "partial"))
            assertEquals(1, preservingFinalize(connection))
            // Status follows the Run, written by the same transaction as the terminal transition.
            assertEquals(
                1,
                SqliteTestSupport.exec(
                    connection,
                    ChatSql.UPDATE_RUN_STATE,
                    "runId" to "r1",
                    "state" to "CANCELLED",
                    "endedAtEpochMs" to 5_000L,
                    "errorCode" to null,
                ),
            )
            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.SYNC_MESSAGE_STATUS, "runId" to "r1", "state" to "CANCELLED"))

            val row = SqliteTestSupport.message(connection, "a1")
            assertEquals("partial", row["content"])
            assertEquals(MessageStatus.CANCELLED, row["status"])
            assertNotNull(row["finalizedAtEpochMs"])
        }
    }

    @Test
    fun terminalRunFreesTheSlotAndTwoLiveRunsCannotCoexist() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedRun(connection, id = "r1", state = "PENDING")
            assertEquals(1, (SqliteTestSupport.run(connection, "r1")["activeSlot"] as Number).toInt())
            assertEquals(
                listOf("r1"),
                SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") },
            )

            SqliteTestSupport.exec(
                connection,
                ChatSql.UPDATE_RUN_STATE,
                "runId" to "r1",
                "state" to "COMPLETED",
                "endedAtEpochMs" to 9_000L,
                "errorCode" to null,
            )
            assertNull(SqliteTestSupport.run(connection, "r1")["activeSlot"])

            SqliteTestSupport.seedRun(connection, id = "r2", state = "STREAMING")
            assertEquals(
                listOf("r2"),
                SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") },
            )

            // Terminal insert never takes the slot.
            SqliteTestSupport.seedRun(connection, id = "r3", state = "FAILED", endedAtEpochMs = 9_100L)
            assertNull(SqliteTestSupport.run(connection, "r3")["activeSlot"])
        }
    }

    @Test
    fun waitingForToolRunHoldsTheSlotUntilItGoesTerminal() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "use the tool", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedRun(connection, id = "r1", state = "WAITING_FOR_TOOL")
            SqliteTestSupport.seedMessage(connection, id = "a1", parentMessageId = "u1", content = "", runId = "r1")

            assertEquals(1, (SqliteTestSupport.run(connection, "r1")["activeSlot"] as Number).toInt())
            assertEquals(
                listOf("r1"),
                SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") },
            )
            org.junit.Assert.assertThrows(java.sql.SQLException::class.java) {
                SqliteTestSupport.seedRun(connection, id = "r2", state = "WAITING_FOR_TOOL", assistantMessageId = "a1")
            }

            SqliteTestSupport.exec(
                connection,
                ChatSql.UPDATE_RUN_STATE,
                "runId" to "r1",
                "state" to "COMPLETED",
                "endedAtEpochMs" to 9_000L,
                "errorCode" to null,
            )
            assertNull(SqliteTestSupport.run(connection, "r1")["activeSlot"])
            assertEquals(
                emptyList<String>(),
                SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") },
            )
        }
    }

    @Test
    fun messageStatusFollowsTheTerminalRunState() {
        SqliteTestSupport.openV2().use { connection ->
            seedConversationWithStreamingTurn(connection)
            assertEquals(1, chunk(connection, content = "text"))

            listOf(
                "COMPLETED" to MessageStatus.COMPLETE,
                "FAILED" to MessageStatus.FAILED,
                "CANCELLED" to MessageStatus.CANCELLED,
            ).forEach { (runState, expectedStatus) ->
                SqliteTestSupport.exec(connection, ChatSql.SYNC_MESSAGE_STATUS, "runId" to "r1", "state" to runState)
                assertEquals(expectedStatus, SqliteTestSupport.message(connection, "a1")["status"])
            }
        }
    }

    @Test
    fun historyFilterFollowsTheSelectedBranch() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c1", selectedBranchId = "b2")
            SqliteTestSupport.seedMessage(connection, id = "m1", branchId = "b1", role = "USER", content = "one")
            SqliteTestSupport.seedMessage(connection, id = "m2", branchId = "b2", role = "USER", content = "two")

            assertEquals(
                listOf("m2"),
                SqliteTestSupport.query(connection, ChatSql.MESSAGES_IN_SELECTED_BRANCH, "conversationId" to "c1") { it.getString("id") },
            )

            SqliteTestSupport.exec(connection, "UPDATE conversations SET selectedBranchId = NULL WHERE id = 'c1'")
            assertEquals(
                listOf("m1", "m2"),
                SqliteTestSupport.query(connection, ChatSql.MESSAGES_IN_SELECTED_BRANCH, "conversationId" to "c1") { it.getString("id") },
            )
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun seedConversationWithStreamingTurn(connection: java.sql.Connection) {
        SqliteTestSupport.seedConversation(connection)
        SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "2+2?", finalizedAtEpochMs = 1_000L)
        SqliteTestSupport.seedRun(connection, id = "r1", state = "STREAMING")
        SqliteTestSupport.seedMessage(connection, id = "a1", parentMessageId = "u1", content = "", runId = "r1")
        assertEquals(MessageStatus.QUEUED, SqliteTestSupport.message(connection, "a1")["status"])
        assertNotEquals(null, SqliteTestSupport.run(connection, "r1")["activeSlot"])
    }

    private fun chunk(connection: java.sql.Connection, content: String): Int {
        val before = SqliteTestSupport.message(connection, "a1")["finalizedAtEpochMs"]
        val result = SqliteTestSupport.exec(
            connection,
            ChatSql.WRITE_STREAMING_CHUNK,
            "messageId" to "a1",
            "runId" to "r1",
            "content" to content,
            "reasoning" to null,
        )
        if (result == 0) {
            assertEquals("a refused write must not touch the row", before, SqliteTestSupport.message(connection, "a1")["finalizedAtEpochMs"])
        }
        return result
    }

    private fun finalize(connection: java.sql.Connection, content: String): Int =
        SqliteTestSupport.exec(
            connection,
            ChatSql.FINALIZE_MESSAGE,
            "messageId" to "a1",
            "runId" to "r1",
            "content" to content,
            "reasoning" to null,
            "finalizedAtEpochMs" to 6_000L,
        )

    private fun preservingFinalize(connection: java.sql.Connection): Int =
        SqliteTestSupport.exec(
            connection,
            ChatSql.FINALIZE_MESSAGE_PRESERVING_CONTENT,
            "messageId" to "a1",
            "runId" to "r1",
            "finalizedAtEpochMs" to 6_000L,
        )
}
