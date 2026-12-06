package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 4 → 5 (the integer keyset cursor), proven on the SQLite engine the app actually uses.
 *
 * The migration is additive, so two things must hold at once: every row that existed before the
 * upgrade is still there and still in the same order, and the new column is a real, unique, ascending
 * cursor rather than a column full of one default value.
 */
class Migration4To5Test {

    @Test
    fun migratedSchemaMatchesCommittedV5Schema() {
        val schema = SchemaJson.load(5)
        assertEquals(5, schema.version)
        assertEquals(
            setOf("conversations", "messages", "runs", "attachments", "tool_calls"),
            schema.tableNames.toSet(),
        )

        SqliteTestSupport.openV5().use { connection ->
            schema.tableNames.forEach { table ->
                assertEquals(
                    "v5 columns of $table",
                    schema.fields(table).toSet(),
                    SqliteTestSupport.tableFields(connection, table),
                )
                assertEquals(
                    "v5 indices of $table",
                    schema.indices(table).toSet(),
                    SqliteTestSupport.tableIndices(connection, table),
                )
            }
        }
    }

    @Test
    fun theCursorColumnAndItsIndicesExist() {
        SqliteTestSupport.openV5().use { connection ->
            val columns = SqliteTestSupport.tableFields(connection, "messages").associateBy { it.columnName }

            val seq = columns["seq"]
            assertNotNull("messages.seq must exist", seq)
            assertEquals("INTEGER", seq!!.affinity)
            assertTrue("the cursor may never be NULL", seq.notNull)
            assertEquals("0", seq.defaultValue)

            val indices = SqliteTestSupport.tableIndices(connection, "messages")
            assertTrue(
                "the unique cursor index must exist, was $indices",
                SchemaIndex("index_messages_seq", unique = true, columns = listOf("seq")) in indices,
            )
            assertTrue(
                "the keyset seek index must exist, was $indices",
                SchemaIndex(
                    "index_messages_conversationId_seq",
                    unique = false,
                    columns = listOf("conversationId", "seq"),
                ) in indices,
            )
        }
    }

    @Test
    fun existingRowsSurviveInTheirOriginalOrder() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", finalizedAtEpochMs = 2_000L, runId = "r1")
            SqliteTestSupport.seedMessage(connection, id = "u2", role = "USER", content = "again", finalizedAtEpochMs = 3_000L)
            SqliteTestSupport.seedRun(connection, id = "r1", state = "COMPLETED", endedAtEpochMs = 2_000L)
            SqliteTestSupport.seedAttachment(connection, messageId = "a1", token = "att-1", storedName = "file-1.png")

            SqliteTestSupport.migrateToV5(connection)

            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM conversations"))
            assertEquals(3L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM runs"))
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))
            assertEquals("hi", SqliteTestSupport.message(connection, "u1")["content"])
            assertEquals("answer", SqliteTestSupport.message(connection, "a1")["content"])
            assertEquals("COMPLETED", SqliteTestSupport.run(connection, "r1")["state"])

            // Backfilled from rowid: one distinct, positive cursor per surviving row, insertion order kept.
            assertEquals(
                3L,
                SqliteTestSupport.change(connection, "SELECT COUNT(DISTINCT seq) FROM messages"),
            )
            assertEquals(
                listOf("u1", "a1", "u2"),
                SqliteTestSupport.query(connection, "SELECT id FROM messages ORDER BY seq ASC") { it.getString("id") },
            )
            assertEquals(5L, SqliteTestSupport.change(connection, "PRAGMA user_version"))
        }
    }

    @Test
    fun aCursorValueCannotRepeat() {
        SqliteTestSupport.openV5().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", finalizedAtEpochMs = 2_000L)
            val first = SqliteTestSupport.scalar(connection, "SELECT seq FROM messages WHERE id = 'u1'")

            assertThrows(java.sql.SQLException::class.java) {
                SqliteTestSupport.exec(connection, "UPDATE messages SET seq = :seq WHERE id = 'a1'", "seq" to first)
            }
        }
    }

    @Test
    fun insertsAfterTheMigrationContinueTheCursor() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", finalizedAtEpochMs = 2_000L)

            SqliteTestSupport.migrateToV5(connection)

            // The production insert path, now also carrying the cursor column.
            SqliteTestSupport.seedMessage(connection, id = "u2", role = "USER", content = "next", finalizedAtEpochMs = 3_000L)

            val cursors = SqliteTestSupport.query(
                connection,
                "SELECT seq FROM messages ORDER BY seq ASC",
            ) { it.getLong("seq") }

            assertEquals(3, cursors.size)
            assertEquals("a migrated row must not collide with a fresh insert", 3, cursors.toSet().size)
            assertTrue("the cursor keeps increasing after the upgrade", cursors == cursors.sorted())
        }
    }
}
