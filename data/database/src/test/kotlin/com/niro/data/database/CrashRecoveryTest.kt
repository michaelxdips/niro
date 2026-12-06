package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crash recovery: what a process death leaves behind must come back as a *finished, truncated* answer
 * with no Run pretending to still be running, and the conversation must be usable again immediately.
 */
class CrashRecoveryTest {

    @Test
    fun recoveryCancelsLiveRunsFreesSlotsAndFinalizesTheirRows() {
        SqliteTestSupport.openV2().use { connection ->
            seedInterruptedTurn(connection)
            SqliteTestSupport.seedRun(
                connection,
                id = "r0",
                assistantMessageId = "a0",
                state = "COMPLETED",
                startedAtEpochMs = 500L,
                endedAtEpochMs = 600L,
            )

            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.CANCEL_INTERRUPTED_RUNS, "nowEpochMs" to 9_000L))

            val cancelled = SqliteTestSupport.run(connection, "r1")
            assertEquals("CANCELLED", cancelled["state"])
            assertEquals("process_died", cancelled["errorCode"])
            assertEquals(9_000L, (cancelled["endedAtEpochMs"] as Number).toLong())
            assertNull("a dead Run must not keep the conversation's slot", cancelled["activeSlot"])

            val untouched = SqliteTestSupport.run(connection, "r0")
            assertEquals("COMPLETED", untouched["state"])
            assertEquals(600L, (untouched["endedAtEpochMs"] as Number).toLong())
            assertNull(untouched["errorCode"])

            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.FINALIZE_RECOVERED_MESSAGES, "nowEpochMs" to 9_000L))
            val recovered = SqliteTestSupport.message(connection, "a1")
            assertEquals(MessageStatus.CANCELLED, recovered["status"])
            assertEquals(9_000L, (recovered["finalizedAtEpochMs"] as Number).toLong())

            // Nothing is "active" after recovery, and the next generation can start.
            assertEquals(
                0,
                SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") }.size,
            )
            SqliteTestSupport.seedRun(connection, id = "r2", state = "PENDING", assistantMessageId = "a2")
            assertEquals(1, (SqliteTestSupport.run(connection, "r2")["activeSlot"] as Number).toInt())
        }
    }

    @Test
    fun recoveryIsIdempotent() {
        SqliteTestSupport.openV2().use { connection ->
            seedInterruptedTurn(connection)

            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.CANCEL_INTERRUPTED_RUNS, "nowEpochMs" to 9_000L))
            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.FINALIZE_RECOVERED_MESSAGES, "nowEpochMs" to 9_000L))

            val snapshot = SqliteTestSupport.message(connection, "a1")
            assertEquals(0, SqliteTestSupport.exec(connection, ChatSql.CANCEL_INTERRUPTED_RUNS, "nowEpochMs" to 20_000L))
            assertEquals(0, SqliteTestSupport.exec(connection, ChatSql.FINALIZE_RECOVERED_MESSAGES, "nowEpochMs" to 20_000L))
            assertEquals(snapshot, SqliteTestSupport.message(connection, "a1"))
            assertEquals(9_000L, (SqliteTestSupport.run(connection, "r1")["endedAtEpochMs"] as Number).toLong())
        }
    }

    @Test
    fun recoveryDoesNotTouchRowsOfADifferentConversationThatAreStillAlive() {
        SqliteTestSupport.openV2().use { connection ->
            seedInterruptedTurn(connection, conversationId = "c1")
            // A live turn in c2 as well: recovery is a database-wide sweep, but every Run it holds
            // must be closable independently.
            SqliteTestSupport.seedConversation(connection, conversationId = "c2")
            SqliteTestSupport.seedMessage(connection, id = "u2", conversationId = "c2", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedRun(connection, id = "r2", conversationId = "c2", userMessageId = "u2", assistantMessageId = "a2", state = "STREAMING")
            SqliteTestSupport.seedMessage(connection, id = "a2", conversationId = "c2", parentMessageId = "u2", content = "", runId = "r2")

            assertEquals(2, SqliteTestSupport.exec(connection, ChatSql.CANCEL_INTERRUPTED_RUNS, "nowEpochMs" to 9_000L))
            assertEquals(2, SqliteTestSupport.exec(connection, ChatSql.FINALIZE_RECOVERED_MESSAGES, "nowEpochMs" to 9_000L))
            assertTrue(SqliteTestSupport.message(connection, "a1")["finalizedAtEpochMs"] != null)
            assertTrue(SqliteTestSupport.message(connection, "a2")["finalizedAtEpochMs"] != null)
            assertNotNull(SqliteTestSupport.run(connection, "r2")["endedAtEpochMs"])
        }
    }

    @Test
    fun recoveryCancelsARunLeftWaitingForTool() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "run the tool", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedRun(connection, id = "r1", state = "WAITING_FOR_TOOL")
            SqliteTestSupport.seedMessage(connection, id = "a1", parentMessageId = "u1", content = "calling tool", runId = "r1")
            assertEquals(1, (SqliteTestSupport.run(connection, "r1")["activeSlot"] as Number).toInt())

            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.CANCEL_INTERRUPTED_RUNS, "nowEpochMs" to 9_000L))
            assertEquals(1, SqliteTestSupport.exec(connection, ChatSql.FINALIZE_RECOVERED_MESSAGES, "nowEpochMs" to 9_000L))

            val recovered = SqliteTestSupport.run(connection, "r1")
            assertEquals("CANCELLED", recovered["state"])
            assertEquals("process_died", recovered["errorCode"])
            assertNull(recovered["activeSlot"])
            assertEquals(MessageStatus.CANCELLED, SqliteTestSupport.message(connection, "a1")["status"])
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun seedInterruptedTurn(connection: Connection, conversationId: String = "c1") {
        SqliteTestSupport.seedConversation(connection, conversationId = conversationId)
        SqliteTestSupport.seedMessage(connection, id = "u1", conversationId = conversationId, role = "USER", content = "2+2?", finalizedAtEpochMs = 1_000L)
        SqliteTestSupport.seedRun(connection, id = "r1", conversationId = conversationId, state = "STREAMING")
        SqliteTestSupport.seedMessage(connection, id = "a1", conversationId = conversationId, parentMessageId = "u1", content = "part", runId = "r1")
        SqliteTestSupport.exec(
            connection,
            ChatSql.WRITE_STREAMING_CHUNK,
            "messageId" to "a1",
            "runId" to "r1",
            "content" to "partial",
            "reasoning" to null,
        )
        assertEquals(MessageStatus.STREAMING, SqliteTestSupport.message(connection, "a1")["status"])
    }
}
