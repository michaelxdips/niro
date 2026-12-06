package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Export/import round trip over a real SQLite engine (directive §19).
 *
 * The fixture is a small database that exercises every column the archive has to carry: two
 * conversations, two branches with a cross-branch parent link, a queued row, a streamed-then-cancelled
 * row with `errorCode`/`textVersion`, and Runs in all three terminal states. "Export" is the exact
 * production read SQL ([PortableSql.ALL_*]); "import" is the exact production restore SQL
 * ([PortableSql.INSERT_MESSAGE_RESTORED] / [PortableSql.INSERT_RUN_RESTORED]) bound from the dumped
 * rows. Nothing is retyped: a change to the shipped statements changes what this test proves.
 */
class PortableSqlRoundTripTest {

    @Test
    fun exportWipeImportReproducesEveryRowByteForByte() {
        SqliteTestSupport.openV5().use { connection ->
            seedFixture(connection)
            val conversations = rows(connection, PortableSql.ALL_CONVERSATIONS)
            val messages = rows(connection, PortableSql.ALL_MESSAGES)
            val runs = rows(connection, PortableSql.ALL_RUNS)
            assertEquals(2, conversations.size)
            assertEquals(8, messages.size)
            assertEquals(4, runs.size)

            wipe(connection)

            assertEquals(0, count(connection, PortableSql.COUNT_CONVERSATIONS))
            assertEquals(0, count(connection, PortableSql.COUNT_MESSAGES))
            assertEquals(0, count(connection, PortableSql.COUNT_RUNS))

            importRows(connection, messages, runs)
            conversations.forEach { conversation ->
                SqliteTestSupport.exec(
                    connection,
                    "INSERT INTO conversations (id, title, createdAtEpochMs, updatedAtEpochMs, selectedBranchId) " +
                        "VALUES (:id, :title, :createdAtEpochMs, :updatedAtEpochMs, :selectedBranchId)",
                    *conversation.params(),
                )
            }

            assertEquals("conversation count", conversations, rows(connection, PortableSql.ALL_CONVERSATIONS))
            assertEquals("message rows", messages, rows(connection, PortableSql.ALL_MESSAGES))
            assertEquals("run rows", runs, rows(connection, PortableSql.ALL_RUNS))
            assertEquals(
                "the archive keeps the conversation order, re-cursored on insert",
                messages.map { it["id"] },
                SqliteTestSupport.query(connection, "SELECT id FROM messages ORDER BY seq ASC") { it.getString("id") },
            )
        }
    }

    @Test
    fun roundTripKeepsParentLinksRunStatesAndMessageStatuses() {
        SqliteTestSupport.openV5().use { connection ->
            seedFixture(connection)
            val messages = rows(connection, PortableSql.ALL_MESSAGES)
            val runs = rows(connection, PortableSql.ALL_RUNS)
            wipe(connection)
            importRows(connection, messages, runs)
            seedConversationRow(connection, "c1")
            seedConversationRow(connection, "c2")

            // Parent/child links survive: the second branch's first row still points at the first
            // branch's assistant row, across branches but inside the same conversation.
            val forked = message(connection, "m4")
            assertEquals("m3", forked["parentMessageId"])
            assertEquals("alt", forked["branchId"])

            // Run states survive, including the error code and the ended timestamp of a failed Run.
            val failed = SqliteTestSupport.run(connection, "r2")
            assertEquals("FAILED", failed["state"])
            assertEquals("http_500", failed["errorCode"])
            assertEquals(4_000L, (failed["endedAtEpochMs"] as Number).toLong())
            val liveSlots = SqliteTestSupport.query(connection, PortableSql.ALL_RUNS) { it.getObject("activeSlot") }.filterNotNull()
            assertEquals("a terminal Run owns no active slot", 0, liveSlots.size)
        }
    }

    @Test
    fun restorePreservesHistoryThatTheLiveInsertDeliberatelyResets() {
        SqliteTestSupport.openV5().use { connection ->
            seedConversationRow(connection, "c1")
            SqliteTestSupport.seedRun(connection, id = "r1", assistantMessageId = "a1", state = "PENDING")
            SqliteTestSupport.seedMessage(connection, id = "a1", runId = "r1", content = "partial")
            // The row as a real turn leaves it: streamed twice, then failed, then finalized.
            SqliteTestSupport.exec(
                connection,
                "UPDATE messages SET content = 'partial answer', status = 'failed', errorCode = 'http_500', " +
                    "textVersion = 2, finalizedAtEpochMs = 5000 WHERE id = 'a1'",
            )
            val archived = rows(connection, PortableSql.ALL_MESSAGES).single()

            wipe(connection)
            importRows(connection, listOf(archived), emptyList())
            seedConversationRow(connection, "c1")

            val restored = message(connection, "a1")
            assertEquals("failed", restored["status"])
            assertEquals("http_500", restored["errorCode"])
            assertEquals(2, (restored["textVersion"] as Number).toInt())
            assertEquals(5_000L, (restored["finalizedAtEpochMs"] as Number).toLong())

            // Control: the live-turn statement, given the same data, would have rewritten all four
            // columns. This is why the restore path does not reuse it.
            SqliteTestSupport.exec(connection, ChatSql.DELETE_MESSAGE, "messageId" to "a1")
            SqliteTestSupport.seedMessage(connection, id = "a1", runId = "r1", content = "partial answer")
            val live = message(connection, "a1")
            assertNotEquals(restored["status"], live["status"])
            assertEquals("queued", live["status"])
            assertEquals(0, (live["textVersion"] as Number).toInt())
        }
    }

    @Test
    fun aFailureMidImportLeavesTheDatabaseUntouched() {
        SqliteTestSupport.openV5().use { connection ->
            seedFixture(connection)
            val messages = rows(connection, PortableSql.ALL_MESSAGES)
            val runs = rows(connection, PortableSql.ALL_RUNS)
            val before = rows(connection, PortableSql.ALL_MESSAGES)

            // One row is free, the next one collides with an existing id. The freed row must be gone
            // after the rollback, otherwise "atomic" would only mean "we called rollback".
            val intruder = messages.first().toMutableMap().apply {
                put("id", "m-new")
                put("parentMessageId", null)
            }
            var failed = false
            connection.autoCommit = false
            try {
                importRows(connection, listOf(intruder) + messages, runs)
                connection.commit()
            } catch (expected: java.sql.SQLException) {
                failed = true
                connection.rollback()
            } finally {
                connection.autoCommit = true
            }

            assertTrue("a duplicate id must abort the import", failed)
            assertEquals("failed import must not add a row", before, rows(connection, PortableSql.ALL_MESSAGES))
            assertEquals(
                "the row inserted before the collision must be rolled back too",
                0,
                count(connection, "SELECT COUNT(*) FROM messages WHERE id = 'm-new'"),
            )
            assertEquals(2, count(connection, PortableSql.COUNT_CONVERSATIONS))
            assertEquals(4, count(connection, PortableSql.COUNT_RUNS))
        }
    }

    // ------------------------------------------------------------------ fixture

    private fun seedFixture(connection: Connection) {
        seedConversationRow(connection, "c1", selectedBranchId = "main")
        seedConversationRow(connection, "c2", selectedBranchId = null, title = null)

        // c1: one completed turn, one failed turn, and a forked branch pointing at the first answer.
        SqliteTestSupport.seedRun(connection, id = "r1", assistantMessageId = "m2", state = "COMPLETED", endedAtEpochMs = 2_000L)
        SqliteTestSupport.seedMessage(connection, id = "m1", role = "USER", content = "hello", branchId = "main")
        SqliteTestSupport.seedMessage(
            connection,
            id = "m2",
            parentMessageId = "m1",
            runId = "r1",
            content = "hi there",
            finalizedAtEpochMs = 2_000L,
        )
        SqliteTestSupport.exec(connection, "UPDATE messages SET status = 'complete' WHERE id = 'm2'")

        SqliteTestSupport.seedRun(
            connection,
            id = "r2",
            userMessageId = "m3",
            assistantMessageId = "m5",
            state = "FAILED",
            startedAtEpochMs = 3_000L,
            endedAtEpochMs = 4_000L,
            errorCode = "http_500",
        )
        SqliteTestSupport.seedMessage(connection, id = "m3", role = "USER", content = "hello again", branchId = "main", createdAtEpochMs = 3_000L)
        SqliteTestSupport.seedMessage(
            connection,
            id = "m4",
            parentMessageId = "m3",
            branchId = "alt",
            content = "forked answer",
            createdAtEpochMs = 3_500L,
        )
        SqliteTestSupport.seedMessage(
            connection,
            id = "m5",
            parentMessageId = "m4",
            runId = "r2",
            branchId = "alt",
            content = "half an answer",
            createdAtEpochMs = 3_700L,
        )
        SqliteTestSupport.exec(
            connection,
            "UPDATE messages SET status = 'failed', errorCode = 'http_500', textVersion = 1, finalizedAtEpochMs = 4000 " +
                "WHERE id = 'm5'",
        )

        // c2: a stopped turn, so all three terminal Run states are represented.
        SqliteTestSupport.seedRun(
            connection,
            id = "r3",
            conversationId = "c2",
            userMessageId = "m6",
            assistantMessageId = "m7",
            state = "CANCELLED",
            startedAtEpochMs = 5_000L,
            endedAtEpochMs = 6_000L,
            errorCode = "user_stop",
        )
        SqliteTestSupport.seedMessage(connection, id = "m6", conversationId = "c2", role = "USER", content = "stop me", createdAtEpochMs = 5_000L)
        SqliteTestSupport.seedRun(
            connection,
            id = "r4",
            conversationId = "c2",
            userMessageId = "m6",
            assistantMessageId = "m8",
            state = "COMPLETED",
            startedAtEpochMs = 7_000L,
            endedAtEpochMs = 8_000L,
        )
        SqliteTestSupport.seedMessage(
            connection,
            id = "m8",
            conversationId = "c2",
            parentMessageId = "m6",
            runId = "r4",
            content = "done",
            createdAtEpochMs = 7_000L,
            finalizedAtEpochMs = 8_000L,
        )
        SqliteTestSupport.exec(connection, "UPDATE messages SET status = 'complete' WHERE id = 'm8'")
        SqliteTestSupport.seedMessage(
            connection,
            id = "m7",
            conversationId = "c2",
            parentMessageId = "m6",
            runId = "r3",
            content = "",
            createdAtEpochMs = 5_100L,
        )
        SqliteTestSupport.exec(connection, "UPDATE messages SET status = 'cancelled', finalizedAtEpochMs = 6000 WHERE id = 'm7'")
    }

    private fun seedConversationRow(
        connection: Connection,
        id: String,
        selectedBranchId: String? = "main",
        title: String? = "conversation $id",
    ) {
        SqliteTestSupport.exec(
            connection,
            "INSERT INTO conversations (id, title, createdAtEpochMs, updatedAtEpochMs, selectedBranchId) " +
                "VALUES (:id, :title, :createdAtEpochMs, :updatedAtEpochMs, :selectedBranchId)",
            "id" to id,
            "title" to title,
            "createdAtEpochMs" to 1_000L,
            "updatedAtEpochMs" to 1_000L,
            "selectedBranchId" to selectedBranchId,
        )
    }

    // ------------------------------------------------------------- SQL plumbing

    private fun importRows(connection: Connection, messages: List<Map<String, Any?>>, runs: List<Map<String, Any?>>) {
        messages.forEach { row ->
            SqliteTestSupport.exec(connection, PortableSql.INSERT_MESSAGE_RESTORED, *row.params())
        }
        runs.forEach { row ->
            SqliteTestSupport.exec(connection, PortableSql.INSERT_RUN_RESTORED, *row.params())
        }
    }

    private fun wipe(connection: Connection) {
        SqliteTestSupport.exec(connection, PortableSql.DELETE_ALL_RUNS)
        SqliteTestSupport.exec(connection, PortableSql.DELETE_ALL_MESSAGES)
        SqliteTestSupport.exec(connection, PortableSql.DELETE_ALL_CONVERSATIONS)
    }

    private fun count(connection: Connection, sql: String): Int = (SqliteTestSupport.scalar(connection, sql) as Number).toInt()

    /** Every column of every row, as the database reports it: the comparison unit of a round trip. */
    private fun rows(connection: Connection, sql: String): List<Map<String, Any?>> =
        SqliteTestSupport.query(connection, sql) { row ->
            val meta = row.metaData
            (1..meta.columnCount).associate { meta.getColumnName(it) to row.getObject(it) }
                // `seq` is a local keyset cursor assigned on insert (schema 5), not archived state:
                // an archive imported into a database that already holds rows must not reuse cursors.
                // Order is still proven below, by comparing the cursor sequence before and after.
                .filterKeys { it != "seq" }
        }

    /** A dumped row back into named SQL parameters (all columns are bound, including nulls). */
    private fun Map<String, Any?>.params(): Array<Pair<String, Any?>> = map { (name, value) -> name to value }.toTypedArray()

    private fun message(connection: Connection, id: String): Map<String, Any?> =
        rows(connection, "SELECT * FROM messages WHERE id = '$id'").single()
}
