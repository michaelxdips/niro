package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Schema 3 → 4 (executed tool calls), proven on the SQLite engine the app actually uses.
 *
 * Two things must hold at once: the hand-written migration must produce exactly the schema Room
 * declares (column order, indices, foreign key), and every row that existed before the upgrade must
 * still be there afterwards, the upgrade is additive, never a rewrite.
 */
class Migration3To4Test {

    @Test
    fun migratedSchemaMatchesCommittedV4Schema() {
        val schema = SchemaJson.load(4)
        assertEquals(4, schema.version)
        assertEquals(
            setOf("conversations", "messages", "runs", "attachments", "tool_calls"),
            schema.tableNames.toSet(),
        )

        SqliteTestSupport.openV4().use { connection ->
            schema.tableNames.forEach { table ->
                assertEquals(
                    "v4 columns of $table",
                    schema.fields(table).toSet(),
                    SqliteTestSupport.tableFields(connection, table),
                )
                assertEquals(
                    "v4 indices of $table",
                    schema.indices(table).toSet(),
                    SqliteTestSupport.tableIndices(connection, table),
                )
            }
        }
    }

    @Test
    fun toolCallsCarriesTheDeclaredColumnsAndIndices() {
        SqliteTestSupport.openV4().use { connection ->
            val columns = SqliteTestSupport.tableFields(connection, "tool_calls").map { it.columnName }.toSet()
            assertEquals(
                setOf(
                    "id",
                    "runId",
                    "messageId",
                    "callId",
                    "toolName",
                    "arguments",
                    "output",
                    "isError",
                    "startedAtEpochMs",
                    "endedAtEpochMs",
                ),
                columns,
            )
            assertEquals(
                setOf(
                    SchemaIndex("index_tool_calls_runId", unique = false, columns = listOf("runId")),
                    SchemaIndex("index_tool_calls_messageId", unique = false, columns = listOf("messageId")),
                    SchemaIndex("index_tool_calls_runId_callId", unique = true, columns = listOf("runId", "callId")),
                ),
                SqliteTestSupport.tableIndices(connection, "tool_calls"),
            )
        }
    }

    @Test
    fun migrationPreservesHistoryAndStartsWithNoToolCalls() {
        SqliteTestSupport.openV3().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", finalizedAtEpochMs = 2_000L, runId = "r1")
            SqliteTestSupport.seedRun(connection, id = "r1", state = "COMPLETED", endedAtEpochMs = 2_000L)
            SqliteTestSupport.seedAttachment(connection, messageId = "a1", token = "att-1", storedName = "file-1.png")

            SqliteTestSupport.migrateToV4(connection)

            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM conversations"))
            assertEquals(2L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM runs"))
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))
            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls"))
            assertEquals("hi", SqliteTestSupport.message(connection, "u1")["content"])
            assertEquals("COMPLETED", SqliteTestSupport.run(connection, "r1")["state"])
            assertEquals(4L, SqliteTestSupport.change(connection, "PRAGMA user_version"))
        }
    }

    @Test
    fun migratedDatabaseAcceptsAToolCallForAnExistingRun() {
        SqliteTestSupport.openV4().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi")
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", runId = "r1")
            SqliteTestSupport.seedRun(connection, id = "r1")

            SqliteTestSupport.seedToolCall(connection, runId = "r1", callId = "c1")

            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM tool_calls"))
        }
    }
}
