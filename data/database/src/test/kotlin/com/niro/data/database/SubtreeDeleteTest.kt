package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Subtree deletion integrity. Deleting one answer branch must take its descendants with it, leave
 * sibling branches alone, and never leave a Run whose messages are all gone (an orphan Run would keep
 * the conversation's active slot taken and block the next send).
 */
class SubtreeDeleteTest {

    @Test
    fun deletingABranchRemovesItsDescendantsAndTheOrphanRun() = withFixture { connection ->
        // a1 plus its own follow-up turn u2.
        assertEquals(2, delete(connection, "a1"))

        assertEquals(
            listOf("u1", "a2"),
            SqliteTestSupport.query(connection, "SELECT id FROM messages ORDER BY createdAtEpochMs") { it.getString("id") },
        )
        assertNull("the Run of the deleted branch must be removed", SqliteTestSupport.runOrNull(connection, "r1"))
        assertEquals("COMPLETED", SqliteTestSupport.run(connection, "r2")["state"])
    }

    @Test
    fun deletingTheRootRemovesEveryMessageAndRun() = withFixture { connection ->
        assertEquals(4, delete(connection, "u1"))
        assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
        assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM runs"))
        assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM conversations"))
    }

    @Test
    fun deletingAnUnknownMessageChangesNothing() = withFixture { connection ->
        // The DAO returns before running any statement when the root does not exist; assert the SQL
        // it would run is also a no-op so a future refactor cannot silently sweep Runs.
        assertEquals(0, SqliteTestSupport.exec(connection, ChatSql.DELETE_MESSAGE_SUBTREE, "rootId" to "missing"))
        assertEquals(4L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
        assertEquals(2L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM runs"))
    }

    @Test
    fun deletingASubtreeKeepsTheActiveRunOfAnotherBranch() = withFixture { connection ->
        SqliteTestSupport.seedMessage(connection, id = "u3", parentMessageId = "a2", content = "next turn", role = "USER", createdAtEpochMs = 1_400L)
        SqliteTestSupport.seedRun(connection, id = "r3", userMessageId = "u3", assistantMessageId = "a1", state = "STREAMING", startedAtEpochMs = 1_500L)
        SqliteTestSupport.seedMessage(connection, id = "a3", parentMessageId = "u3", content = "", runId = "r3", createdAtEpochMs = 1_600L)

        delete(connection, "a1")

        assertEquals("a live Run of an untouched branch must survive", "STREAMING", SqliteTestSupport.run(connection, "r3")["state"])
        assertEquals(1, (SqliteTestSupport.run(connection, "r3")["activeSlot"] as Number).toInt())
    }

    // ------------------------------------------------------------------ helpers

    private fun withFixture(block: (java.sql.Connection) -> Unit) {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "question", finalizedAtEpochMs = 1_000L, createdAtEpochMs = 1_000L)
            SqliteTestSupport.seedRun(connection, id = "r1", state = "COMPLETED", endedAtEpochMs = 1_200L, startedAtEpochMs = 1_100L)
            SqliteTestSupport.seedMessage(connection, id = "a1", parentMessageId = "u1", content = "answer one", finalizedAtEpochMs = 1_200L, runId = "r1", createdAtEpochMs = 1_100L)
            SqliteTestSupport.seedRun(connection, id = "r2", state = "COMPLETED", endedAtEpochMs = 1_300L, startedAtEpochMs = 1_250L)
            SqliteTestSupport.seedMessage(connection, id = "a2", parentMessageId = "u1", content = "answer two", finalizedAtEpochMs = 1_300L, runId = "r2", createdAtEpochMs = 1_250L)
            SqliteTestSupport.seedMessage(connection, id = "u2", parentMessageId = "a1", content = "follow up", role = "USER", finalizedAtEpochMs = 1_400L, createdAtEpochMs = 1_400L)

            block(connection)
        }
    }

    /** Mirrors [ChatDao.deleteMessageSubtree]: subtree statement, then the orphan-Run sweep. */
    private fun delete(connection: java.sql.Connection, rootId: String): Int {
        val deleted = SqliteTestSupport.exec(connection, ChatSql.DELETE_MESSAGE_SUBTREE, "rootId" to rootId)
        SqliteTestSupport.exec(connection, ChatSql.DELETE_RUNS_WITHOUT_MESSAGES, "conversationId" to "c1")
        return deleted
    }
}
