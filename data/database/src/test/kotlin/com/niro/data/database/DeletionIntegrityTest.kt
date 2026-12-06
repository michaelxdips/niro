package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Deletion integrity: what `ChatDao.deleteConversation` does must remove every row the conversation
 * owned, across all three tables, and must not touch a second conversation. A leftover Run would keep
 * an active slot claimed for a conversation nobody can see, blocking the next generation forever.
 */
class DeletionIntegrityTest {

    @Test
    fun deletingAConversationRemovesItsMessagesItsRunsAndItsRow() {
        SqliteTestSupport.openV2().use { connection ->
            seedTwoConversations(connection)

            deleteConversation(connection, "c1")

            assertNull(SqliteTestSupport.scalar(connection, "SELECT id FROM conversations WHERE id = 'c1'"))
            assertEquals(0, rowsFor(connection, "messages", "c1"))
            assertEquals(0, rowsFor(connection, "runs", "c1"))

            // The neighbour is untouched: same conversation, same two messages, same terminal Run.
            assertEquals(1, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM conversations WHERE id = 'c2'") as Number).toInt())
            assertEquals(2, rowsFor(connection, "messages", "c2"))
            assertEquals(1, rowsFor(connection, "runs", "c2"))
            assertEquals("COMPLETED", SqliteTestSupport.run(connection, "r4")["state"])
        }
    }

    @Test
    fun deletingTheSameConversationTwiceChangesNothing() {
        SqliteTestSupport.openV2().use { connection ->
            seedTwoConversations(connection)
            deleteConversation(connection, "c1")

            val second = deleteConversation(connection, "c1")

            assertEquals("a repeated delete must be a no-op", 0, second)
            assertEquals(1, (SqliteTestSupport.scalar(connection, PortableSql.COUNT_CONVERSATIONS) as Number).toInt())
            assertEquals(2, rowsFor(connection, "messages", "c2"))
        }
    }

    // ------------------------------------------------------------------ fixture

    /** c1 and c2 each own one finished turn; c1 also owns a second, never-finalized answer. */
    private fun seedTwoConversations(connection: Connection) {
        SqliteTestSupport.seedConversation(connection, conversationId = "c1")
        SqliteTestSupport.seedConversation(connection, conversationId = "c2")

        SqliteTestSupport.seedRun(connection, id = "r1", assistantMessageId = "a1", state = "COMPLETED", endedAtEpochMs = 2_000L)
        SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "question", createdAtEpochMs = 1_000L)
        SqliteTestSupport.seedMessage(connection, id = "a1", parentMessageId = "u1", runId = "r1", content = "answer", createdAtEpochMs = 1_500L, finalizedAtEpochMs = 2_000L)
        SqliteTestSupport.seedMessage(connection, id = "u2", parentMessageId = "a1", role = "USER", content = "another", createdAtEpochMs = 3_000L)

        SqliteTestSupport.seedRun(connection, id = "r4", conversationId = "c2", userMessageId = "u3", assistantMessageId = "a3", state = "COMPLETED", endedAtEpochMs = 6_000L)
        SqliteTestSupport.seedMessage(connection, id = "u3", conversationId = "c2", role = "USER", content = "question", createdAtEpochMs = 5_000L)
        SqliteTestSupport.seedMessage(connection, id = "a3", conversationId = "c2", parentMessageId = "u3", runId = "r4", content = "answer", createdAtEpochMs = 5_500L, finalizedAtEpochMs = 6_000L)
    }

    /** The three statements `ChatDao.deleteConversation` runs inside its transaction, in its order. */
    private fun deleteConversation(connection: Connection, conversationId: String): Int {
        val runs = SqliteTestSupport.exec(connection, ChatSql.DELETE_RUNS_FOR_CONVERSATION, "conversationId" to conversationId)
        val messages = SqliteTestSupport.exec(connection, ChatSql.DELETE_MESSAGES_FOR_CONVERSATION, "conversationId" to conversationId)
        val conversation = SqliteTestSupport.exec(connection, ChatSql.DELETE_CONVERSATION_ROW, "conversationId" to conversationId)
        return runs + messages + conversation
    }

    private fun rowsFor(connection: Connection, table: String, conversationId: String): Int =
        (SqliteTestSupport.scalar(
            connection,
            "SELECT COUNT(*) FROM $table WHERE conversationId = :conversationId",
            "conversationId" to conversationId,
        ) as Number).toInt()
}
