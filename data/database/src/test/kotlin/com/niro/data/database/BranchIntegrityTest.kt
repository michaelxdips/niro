package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Branch integrity: a selection changes *what is shown*, never what is stored. The portable archive's
 * "selectedBranchId must name an existing message" rule (§19) exists because of the last test here ,
 * a selection pointing at a branch with no rows renders an empty history, which looks like data loss.
 */
class BranchIntegrityTest {

    @Test
    fun forkingABranchKeepsTheParentLinkAndBothBranches() {
        SqliteTestSupport.openV2().use { connection ->
            seedForkedConversation(connection)

            val main = history(connection, "c1")
            assertEquals(listOf("m1", "m2"), main)

            SqliteTestSupport.exec(connection, "UPDATE conversations SET selectedBranchId = 'alt' WHERE id = 'c1'")
            val alt = history(connection, "c1")
            assertEquals(listOf("m3", "m4"), alt)

            // Nothing was deleted or rewritten by the selection: both branches still exist, and the
            // first row of the forked branch still points into the branch it forked from.
            assertEquals(
                4,
                (SqliteTestSupport.scalar(connection, PortableSql.COUNT_MESSAGES) as Number).toInt(),
            )
            val forked = SqliteTestSupport.query(connection, ChatSql.MESSAGE_BY_ID, "messageId" to "m3") {
                it.getString("parentMessageId")
            }.single()
            assertEquals("m2", forked)
        }
    }

    @Test
    fun selectingOneBranchDoesNotTouchTheOtherBranchsRuns() {
        SqliteTestSupport.openV2().use { connection ->
            seedForkedConversation(connection)
            SqliteTestSupport.seedRun(connection, id = "r1", assistantMessageId = "m2", state = "COMPLETED", endedAtEpochMs = 2_000L)
            // A live Run on the branch that is *not* selected must keep holding the slot: selecting a
            // branch is a view decision, not a cancellation.
            SqliteTestSupport.seedRun(connection, id = "r2", userMessageId = "m3", assistantMessageId = "m4", state = "STREAMING")

            SqliteTestSupport.exec(connection, "UPDATE conversations SET selectedBranchId = 'main' WHERE id = 'c1'")

            val active = SqliteTestSupport.query(connection, ChatSql.ACTIVE_RUNS, "conversationId" to "c1") { it.getString("id") }
            assertEquals(listOf("r2"), active)
            assertEquals(1, (SqliteTestSupport.run(connection, "r2")["activeSlot"] as Number).toInt())
        }
    }

    @Test
    fun aSelectionThatNamesNoMessageShowsNoHistory() {
        SqliteTestSupport.openV2().use { connection ->
            seedForkedConversation(connection)

            SqliteTestSupport.exec(connection, "UPDATE conversations SET selectedBranchId = 'branch-that-is-gone' WHERE id = 'c1'")

            assertTrue("a dangling selection renders an empty conversation", history(connection, "c1").isEmpty())
            // The rows are still there; only the filter hides them. That is exactly why the importer
            // refuses an archive whose selectedBranchId has no message: import must not reproduce it.
            assertEquals(4, (SqliteTestSupport.scalar(connection, PortableSql.COUNT_MESSAGES) as Number).toInt())

            SqliteTestSupport.exec(connection, "UPDATE conversations SET selectedBranchId = NULL WHERE id = 'c1'")
            assertEquals(listOf("m1", "m2", "m3", "m4"), history(connection, "c1"))
        }
    }

    // ------------------------------------------------------------------ fixture

    /** c1: main = m1 → m2, then a fork "alt" whose first row hangs off m2. */
    private fun seedForkedConversation(connection: Connection) {
        SqliteTestSupport.seedConversation(connection, conversationId = "c1", selectedBranchId = "main")
        SqliteTestSupport.seedMessage(connection, id = "m1", role = "USER", content = "hello", createdAtEpochMs = 1_000L)
        SqliteTestSupport.seedMessage(
            connection,
            id = "m2",
            parentMessageId = "m1",
            content = "hi",
            createdAtEpochMs = 1_500L,
            finalizedAtEpochMs = 1_500L,
        )
        SqliteTestSupport.seedMessage(
            connection,
            id = "m3",
            parentMessageId = "m2",
            branchId = "alt",
            role = "USER",
            content = "try again",
            createdAtEpochMs = 3_000L,
        )
        SqliteTestSupport.seedMessage(
            connection,
            id = "m4",
            parentMessageId = "m3",
            branchId = "alt",
            content = "second answer",
            createdAtEpochMs = 3_500L,
            finalizedAtEpochMs = 4_000L,
        )
    }

    private fun history(connection: Connection, conversationId: String): List<String> =
        SqliteTestSupport.query(connection, ChatSql.MESSAGES_IN_SELECTED_BRANCH, "conversationId" to conversationId) {
            it.getString("id")
        }.also { rows ->
            // A selection can only hide rows; it must never resurrect a finalized flag or a Run.
            rows.forEach { id ->
                val status = SqliteTestSupport.message(connection, id)["status"]
                assertEquals(true, MessageStatus.isTerminal(status as String))
            }
        }
}
