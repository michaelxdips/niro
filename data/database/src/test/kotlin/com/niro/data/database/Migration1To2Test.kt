package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Migration 1 → 2 on a database that already contains user data, including a conversation whose
 * assistant message was still streaming when the process died.
 *
 * The database under test is built from the committed `schemas/1.json` (so it is the schema users
 * have), populated with v1-shaped rows, and then upgraded with [Migration1To2.STATEMENTS], the exact
 * SQL [MIGRATION_1_2] runs on device.
 */
class Migration1To2Test {

    @Test
    fun v1BaselineMatchesCommittedSchema() {
        val schema = SchemaJson.load(1)
        assertEquals(1, schema.version)
        assertEquals(listOf("conversations", "messages", "runs"), schema.tableNames)
        SqliteTestSupport.openV1().use { connection ->
            schema.tableNames.forEach { table ->
                assertEquals("v1 columns of $table", schema.fields(table).toSet(), tableInfo(connection, table))
            }
        }
    }

    @Test
    fun migrationPreservesExistingHistoryAndClosesDeadStreamingRuns() {
        SqliteTestSupport.openV1().use { connection ->
            insertV1Conversation(connection)
            insertV1Message(connection, id = "u1", role = "USER", content = "what is 2+2?", finalizedAt = 1_000L)
            insertV1Message(
                connection,
                id = "a1",
                role = "ASSISTANT",
                content = "partial answer",
                parentId = "u1",
                finalizedAt = null,
                runId = "r1",
                createdAt = 1_100L,
            )
            insertV1Message(
                connection,
                id = "a2",
                role = "ASSISTANT",
                content = "finished answer",
                parentId = "u1",
                finalizedAt = 2_000L,
                runId = "r2",
                createdAt = 1_200L,
            )
            insertV1Run(connection, id = "r1", assistantMessageId = "a1", state = "STREAMING", endedAt = null)
            // v1 had no "one live Run" rule, so a corrupt database could contain two.
            insertV1Run(connection, id = "r1b", assistantMessageId = "a1", state = "STREAMING", endedAt = null)
            // The engine now parks a Run in WAITING_FOR_TOOL while a tool round is in flight; a
            // database upgraded mid-tool-call must come back as cancelled, not as "waiting forever".
            insertV1Run(connection, id = "r1c", assistantMessageId = "a1", state = "WAITING_FOR_TOOL", endedAt = null)
            // A v1 terminal Run could still be missing its end time.
            insertV1Run(connection, id = "r2", assistantMessageId = "a2", state = "COMPLETED", endedAt = null)

            SqliteTestSupport.migrateToV2(connection)

            assertEquals(3L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
            val streaming = SqliteTestSupport.message(connection, "a1")
            assertEquals("partial answer", streaming["content"])
            assertEquals("cancelled", streaming["status"])
            assertNotNull("a dead stream must be closed by the migration", streaming["finalizedAtEpochMs"])

            val finished = SqliteTestSupport.message(connection, "a2")
            assertEquals("finished answer", finished["content"])
            assertEquals("complete", finished["status"])
            assertEquals(2_000L, (finished["finalizedAtEpochMs"] as Number).toLong())

            val user = SqliteTestSupport.message(connection, "u1")
            assertEquals("complete", user["status"])

            val cancelled = SqliteTestSupport.run(connection, "r1")
            assertEquals("CANCELLED", cancelled["state"])
            assertEquals("migration_terminalized", cancelled["errorCode"])
            assertNotNull(cancelled["endedAtEpochMs"])
            assertNull(cancelled["activeSlot"])
            assertEquals("CANCELLED", SqliteTestSupport.run(connection, "r1b")["state"])
            val waitingForTool = SqliteTestSupport.run(connection, "r1c")
            assertEquals("a Run parked on a tool round must not survive as non-terminal", "CANCELLED", waitingForTool["state"])
            assertEquals("migration_terminalized", waitingForTool["errorCode"])
            assertNotNull(waitingForTool["endedAtEpochMs"])
            assertNull(waitingForTool["activeSlot"])

            val completed = SqliteTestSupport.run(connection, "r2")
            assertEquals("COMPLETED", completed["state"])
            assertNotNull("terminal Run must have an end time after migration", completed["endedAtEpochMs"])
            assertNull(completed["activeSlot"])

            assertEquals(
                1L,
                SqliteTestSupport.change(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'index_runs_conversationId_activeSlot'",
                ),
            )

            // The slot rule is now enforced by SQLite itself, not by convention.
            SqliteTestSupport.seedRun(connection, id = "r3", state = "PENDING")
            assertEquals(1, (SqliteTestSupport.run(connection, "r3")["activeSlot"] as Number).toInt())
            assertThrows(java.sql.SQLException::class.java) {
                SqliteTestSupport.seedRun(connection, id = "r4", state = "STREAMING")
            }
            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM runs WHERE id = 'r4'"))
        }
    }

    @Test
    fun migratedSchemaMatchesCommittedV2Schema() {
        // Pinned to 2 on purpose: this test owns the 1 → 2 step. The current schema is 3 (attachments),
        // and Migration2To3Test owns the second hop.
        val schema = SchemaJson.load(2)
        assertEquals(2, schema.version)
        SqliteTestSupport.openV2().use { connection ->
            schema.tableNames.forEach { table ->
                assertEquals("v2 columns of $table", schema.fields(table).toSet(), tableInfo(connection, table))
                assertEquals("v2 indices of $table", schema.indices(table).toSet(), indices(connection, table))
            }
        }
    }

    @Test
    fun newMessageColumnsHaveTheDefaultsTheSchemaDeclares() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            connection.createStatement().use { statement ->
                // Deliberately omits the new columns: the schema's DEFAULT must fill them.
                statement.execute(
                    "INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning, " +
                        "finalizedAtEpochMs, createdAtEpochMs, runId) VALUES " +
                        "('legacy', 'c1', NULL, 'main', 'USER', 'hello', NULL, 10, 10, NULL)",
                )
            }
            val row = SqliteTestSupport.message(connection, "legacy")
            assertEquals("complete", row["status"])
            assertEquals(0, (row["textVersion"] as Number).toInt())
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun tableInfo(connection: Connection, table: String): Set<SchemaField> =
        SqliteTestSupport.query(connection, "PRAGMA table_info($table)") { row ->
            SchemaField(
                columnName = row.getString("name"),
                affinity = row.getString("type"),
                notNull = row.getInt("notnull") == 1,
                defaultValue = row.getString("dflt_value"),
            )
        }.toSet()

    private fun indices(connection: Connection, table: String): Set<SchemaIndex> =
        SqliteTestSupport.query(connection, "PRAGMA index_list($table)") { row ->
            val name = row.getString("name")
            SchemaIndex(
                name = name,
                unique = row.getInt("unique") == 1,
                columns = SqliteTestSupport.query(connection, "PRAGMA index_info($name)") { column ->
                    column.getString("name")
                },
            )
        }.filter { it.name.startsWith("index_") }.toSet()

    private fun insertV1Conversation(connection: Connection) {
        SqliteTestSupport.exec(
            connection,
            "INSERT INTO conversations (id, title, createdAtEpochMs, updatedAtEpochMs, selectedBranchId) " +
                "VALUES ('c1', 'math', 1, 1, 'main')",
        )
    }

    private fun insertV1Message(
        connection: Connection,
        id: String,
        role: String,
        content: String,
        parentId: String? = null,
        finalizedAt: Long? = null,
        runId: String? = null,
        createdAt: Long = 1_000L,
    ) {
        SqliteTestSupport.exec(
            connection,
            "INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning, " +
                "finalizedAtEpochMs, createdAtEpochMs, runId) " +
                "VALUES (:id, 'c1', :parent, 'main', :role, :content, NULL, :finalizedAt, :createdAt, :runId)",
            "id" to id,
            "parent" to parentId,
            "role" to role,
            "content" to content,
            "finalizedAt" to finalizedAt,
            "createdAt" to createdAt,
            "runId" to runId,
        )
    }

    private fun insertV1Run(connection: Connection, id: String, assistantMessageId: String, state: String, endedAt: Long?) {
        SqliteTestSupport.exec(
            connection,
            "INSERT INTO runs (id, conversationId, userMessageId, assistantMessageId, providerId, modelId, state, " +
                "startedAtEpochMs, endedAtEpochMs, errorCode) " +
                "VALUES (:id, 'c1', 'u1', :assistant, 'openai', 'gpt-test', :state, 900, :endedAt, NULL)",
            "id" to id,
            "assistant" to assistantMessageId,
            "state" to state,
            "endedAt" to endedAt,
        )
    }
}
