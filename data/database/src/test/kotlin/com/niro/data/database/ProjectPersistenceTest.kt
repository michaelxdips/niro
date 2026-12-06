package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Projects and the conversation relation, proven on a real SQLite engine at schema 5 plus the exact
 * statements `Migration5To6` must run.
 *
 * The SQL under test is [ProjectSql], i.e. the same constants [ProjectDao] compiles, so the table the
 * test builds and the table the DAO queries cannot drift apart. Room cannot be opened off-device on
 * this classpath (see [SqliteTestSupport]), which is why the assertion is against the engine.
 */
class ProjectPersistenceTest {

    private fun migratedV5(): Connection {
        val connection = SqliteTestSupport.openV5()
        connection.createStatement().use { statement ->
            statement.execute(ProjectSql.CREATE_TABLE)
            statement.execute(ProjectSql.CREATE_INDEX_UPDATED_AT)
            statement.execute(ProjectSql.ADD_PROJECT_ID_TO_CONVERSATIONS)
            statement.execute(ProjectSql.CREATE_INDEX_CONVERSATIONS_PROJECT_ID)
        }
        return connection
    }

    private fun insertProject(
        connection: Connection,
        id: String,
        name: String = "Project $id",
        systemInstructions: String = "",
        createdAtEpochMs: Long = 1_000L,
        updatedAtEpochMs: Long = 1_000L,
    ) {
        SqliteTestSupport.exec(
            connection,
            ProjectSql.INSERT,
            "id" to id,
            "name" to name,
            "systemInstructions" to systemInstructions,
            "createdAtEpochMs" to createdAtEpochMs,
            "updatedAtEpochMs" to updatedAtEpochMs,
        )
    }

    @Test
    fun `project columns and indices are the ones Room expects`() {
        migratedV5().use { connection ->
            val columns = SqliteTestSupport.tableFields(connection, "projects")
                .associateBy { it.columnName }
            assertEquals(setOf("id", "name", "systemInstructions", "createdAtEpochMs", "updatedAtEpochMs"), columns.keys)
            assertTrue("id is required", columns.getValue("id").notNull)
            assertTrue("name is required", columns.getValue("name").notNull)
            assertTrue("instructions are required, empty is the empty string", columns.getValue("systemInstructions").notNull)
            assertTrue(columns.getValue("createdAtEpochMs").notNull)
            assertTrue(columns.getValue("updatedAtEpochMs").notNull)

            val indices = SqliteTestSupport.tableIndices(connection, "projects")
            assertTrue(
                "the list order needs index_projects_updatedAtEpochMs",
                indices.contains(SchemaIndex("index_projects_updatedAtEpochMs", unique = false, columns = listOf("updatedAtEpochMs"))),
            )

            val conversationColumns = SqliteTestSupport.tableFields(connection, "conversations").associateBy { it.columnName }
            assertTrue("projectId must be nullable so existing chats stay unfiled", !conversationColumns.getValue("projectId").notNull)
            assertTrue(
                "filtering chats by project needs index_conversations_projectId",
                SqliteTestSupport.tableIndices(connection, "conversations").contains(
                    SchemaIndex("index_conversations_projectId", unique = false, columns = listOf("projectId")),
                ),
            )
        }
    }

    @Test
    fun `project rows round trip and list newest edit first`() {
        migratedV5().use { connection ->
            insertProject(connection, id = "p1", name = "First", updatedAtEpochMs = 1_000L)
            insertProject(connection, id = "p2", name = "Second", updatedAtEpochMs = 2_000L)

            val listed = SqliteTestSupport.query(connection, ProjectSql.ALL) { it.getString("name") }
            assertEquals(listOf("Second", "First"), listed)

            val stored = SqliteTestSupport.query(connection, ProjectSql.BY_ID, "projectId" to "p1") {
                Triple(it.getString("name"), it.getString("systemInstructions"), it.getLong("createdAtEpochMs"))
            }
            assertEquals(listOf(Triple("First", "", 1_000L)), stored)
        }
    }

    @Test
    fun `renaming and editing instructions bump only the updated timestamp`() {
        migratedV5().use { connection ->
            insertProject(connection, id = "p1", name = "Old", createdAtEpochMs = 500L, updatedAtEpochMs = 500L)

            assertEquals(
                1,
                SqliteTestSupport.exec(connection, ProjectSql.RENAME, "projectId" to "p1", "name" to "New", "nowEpochMs" to 900L),
            )
            assertEquals(
                1,
                SqliteTestSupport.exec(
                    connection,
                    ProjectSql.SET_SYSTEM_INSTRUCTIONS,
                    "projectId" to "p1",
                    "systemInstructions" to "Answer in short sentences.",
                    "nowEpochMs" to 1_200L,
                ),
            )

            val row = SqliteTestSupport.query(connection, ProjectSql.BY_ID, "projectId" to "p1") {
                listOf(it.getString("name"), it.getString("systemInstructions"), it.getLong("createdAtEpochMs"), it.getLong("updatedAtEpochMs"))
            }.single()
            assertEquals(listOf("New", "Answer in short sentences.", 500L, 1_200L), row)

            assertEquals(
                "an unknown id changes nothing",
                0,
                SqliteTestSupport.exec(connection, ProjectSql.RENAME, "projectId" to "missing", "name" to "x", "nowEpochMs" to 1L),
            )
        }
    }

    @Test
    fun `a conversation is unfiled until it is assigned and can be unfiled again`() {
        migratedV5().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c1")
            insertProject(connection, id = "p1", systemInstructions = "Answer in short sentences.")

            assertNull(
                "migrated chats belong to no project",
                SqliteTestSupport.query(connection, "SELECT projectId FROM conversations WHERE id = :id", "id" to "c1") {
                    it.getString("projectId")
                }.single(),
            )

            assertEquals(
                1,
                SqliteTestSupport.exec(connection, ProjectSql.ASSIGN_CONVERSATION, "conversationId" to "c1", "projectId" to "p1"),
            )
            assertEquals(
                listOf("c1"),
                SqliteTestSupport.query(connection, ProjectSql.CONVERSATIONS_IN_PROJECT, "projectId" to "p1") { it.getString("id") },
            )
            assertEquals(1L, SqliteTestSupport.change(connection, ProjectSql.CONVERSATION_COUNT, "projectId" to "p1"))
            assertEquals(
                listOf("Answer in short sentences."),
                SqliteTestSupport.query(
                    connection,
                    ProjectSql.SYSTEM_INSTRUCTIONS_FOR_CONVERSATION,
                    "conversationId" to "c1",
                ) { it.getString("systemInstructions") },
            )

            assertEquals(
                1,
                SqliteTestSupport.exec(connection, ProjectSql.ASSIGN_CONVERSATION, "conversationId" to "c1", "projectId" to null),
            )
            assertEquals(0L, SqliteTestSupport.change(connection, ProjectSql.CONVERSATION_COUNT, "projectId" to "p1"))
        }
    }

    @Test
    fun `deleting a project detaches its chats and deletes nothing else`() {
        migratedV5().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c1")
            SqliteTestSupport.seedConversation(connection, conversationId = "c2")
            insertProject(connection, id = "p1")
            insertProject(connection, id = "p2")
            SqliteTestSupport.exec(connection, ProjectSql.ASSIGN_CONVERSATION, "conversationId" to "c1", "projectId" to "p1")
            SqliteTestSupport.exec(connection, ProjectSql.ASSIGN_CONVERSATION, "conversationId" to "c2", "projectId" to "p2")

            // The DAO transaction, statement for statement.
            SqliteTestSupport.exec(connection, ProjectSql.CLEAR_CONVERSATION_REFERENCES, "projectId" to "p1")
            SqliteTestSupport.exec(connection, ProjectSql.DELETE, "projectId" to "p1")

            assertEquals(2L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM conversations"))
            assertEquals(listOf("p2"), SqliteTestSupport.query(connection, ProjectSql.ALL) { it.getString("id") })
            assertEquals(
                listOf("c1"),
                SqliteTestSupport.query(
                    connection,
                    "SELECT id FROM conversations WHERE projectId IS NULL ORDER BY id",
                ) { it.getString("id") },
            )
            assertEquals(1L, SqliteTestSupport.change(connection, ProjectSql.CONVERSATION_COUNT, "projectId" to "p2"))
        }
    }
}
