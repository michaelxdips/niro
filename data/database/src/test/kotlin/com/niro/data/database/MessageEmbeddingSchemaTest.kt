package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 7 -> 8 embedding table, executed against a real SQLite engine.
 *
 * There is no committed `8.json` yet, so this test cannot diff against a Room schema file the way
 * [Migration6To7Test] does. What it can do, and does, is assert the description Room will compare
 * when it opens a migrated file: every column with its affinity and nullability, the composite
 * primary key, both index names and column lists, and the foreign key with its cascade. It also
 * executes the production DAO SQL, so the upsert, the project-scoped candidate query and the
 * keyword query are exercised as text rather than assumed.
 */
class MessageEmbeddingSchemaTest {

    @Test
    fun `embedding table carries the declared columns and composite key`() {
        withSchema { connection ->
            assertEquals(
                setOf(
                    SchemaField("messageId", "TEXT", notNull = true, defaultValue = null),
                    SchemaField("model", "TEXT", notNull = true, defaultValue = null),
                    SchemaField("projectId", "TEXT", notNull = false, defaultValue = null),
                    SchemaField("conversationId", "TEXT", notNull = true, defaultValue = null),
                    SchemaField("dimension", "INTEGER", notNull = true, defaultValue = null),
                    SchemaField("vector", "BLOB", notNull = true, defaultValue = null),
                    SchemaField("sourceHash", "TEXT", notNull = true, defaultValue = null),
                    SchemaField("embeddedAtEpochMs", "INTEGER", notNull = true, defaultValue = null),
                ),
                SqliteTestSupport.tableFields(connection, EmbeddingsSchema.TABLE),
            )
            assertEquals(
                listOf("messageId", "model"),
                primaryKeyColumns(connection, EmbeddingsSchema.TABLE),
            )
        }
    }

    @Test
    fun `both lookup indices exist with the declared columns`() {
        withSchema { connection ->
            assertEquals(
                setOf(
                    SchemaIndex(
                        name = "index_message_embeddings_projectId_model",
                        unique = false,
                        columns = listOf("projectId", "model"),
                    ),
                    SchemaIndex(
                        name = "index_message_embeddings_conversationId",
                        unique = false,
                        columns = listOf("conversationId"),
                    ),
                ),
                SqliteTestSupport.tableIndices(connection, EmbeddingsSchema.TABLE),
            )
        }
    }

    @Test
    fun `the foreign key points at messages and cascades`() {
        withSchema { connection ->
            val keys = SqliteTestSupport.query(connection, "PRAGMA foreign_key_list(`message_embeddings`)") { row ->
                Triple(row.getString("table"), row.getString("from"), row.getString("on_delete"))
            }
            assertEquals(listOf(Triple("messages", "messageId", "CASCADE")), keys)
        }
    }

    @Test
    fun `deleting a message removes its vectors`() {
        withSchema { connection ->
            seedProjectConversation(connection, conversationId = "c8", projectId = "p8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "hello world")
            upsert(connection, messageId = "m8", model = "embed-a", vector = bytes(1))

            assertEquals(1, count(connection))
            SqliteTestSupport.exec(connection, "DELETE FROM messages WHERE id = 'm8'")
            assertEquals(0, count(connection))
        }
    }

    @Test
    fun `pairing is per message and model and a repeat replaces the vector`() {
        withSchema { connection ->
            seedProjectConversation(connection, conversationId = "c8", projectId = "p8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "hello world")

            upsert(connection, messageId = "m8", model = "embed-a", vector = bytes(1), at = 100L)
            upsert(connection, messageId = "m8", model = "embed-b", vector = bytes(2), at = 110L)
            assertEquals(2, count(connection))

            upsert(connection, messageId = "m8", model = "embed-a", vector = bytes(3), at = 120L)

            assertEquals(2, count(connection))
            val stored = storedVector(connection, "m8", "embed-a")
            assertTrue("the replacement vector must win", stored.contentEquals(bytes(3)))
            assertEquals(
                120L,
                (SqliteTestSupport.scalar(
                    connection,
                    "SELECT embeddedAtEpochMs FROM message_embeddings WHERE messageId = 'm8' AND model = 'embed-a'",
                ) as Number).toLong(),
            )
        }
    }

    @Test
    fun `candidate query is bounded to one project and one model`() {
        withSchema { connection ->
            seedProjectConversation(connection, conversationId = "c8", projectId = "p8")
            seedProjectConversation(connection, conversationId = "c9", projectId = "p9")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "project eight")
            SqliteTestSupport.seedMessage(connection, id = "m9", conversationId = "c9", content = "project nine")

            upsert(connection, messageId = "m8", model = "embed-a", vector = bytes(1), projectId = "p8", conversationId = "c8")
            upsert(connection, messageId = "m8", model = "embed-a", vector = bytes(1), projectId = "p8", conversationId = "c8")
            upsert(connection, messageId = "m9", model = "embed-a", vector = bytes(2), projectId = "p9", conversationId = "c9")

            val rows = SqliteTestSupport.query(
                connection,
                EmbeddingSql.CANDIDATES,
                "projectId" to "p8",
                "model" to "embed-a",
                "hitLimit" to 10,
            ) { row ->
                row.getString("messageId") to row.getString("snippet")
            }

            assertEquals(listOf("m8" to "project eight"), rows)
        }
    }

    @Test
    fun `candidate query honours the limit`() {
        withSchema { connection ->
            seedProjectConversation(connection, conversationId = "c8", projectId = "p8")
            (1..5).forEach { index ->
                SqliteTestSupport.seedMessage(
                    connection,
                    id = "m$index",
                    conversationId = "c8",
                    content = "row $index",
                    createdAtEpochMs = 1_000L + index,
                )
                upsert(connection, messageId = "m$index", model = "embed-a", vector = bytes(index))
            }

            val rows = SqliteTestSupport.query(
                connection,
                EmbeddingSql.CANDIDATES,
                "projectId" to "p8",
                "model" to "embed-a",
                "hitLimit" to 2,
            ) { it.getString("messageId") }

            assertEquals(2, rows.size)
        }
    }

    @Test
    fun `keyword query stays inside one project and matches all supplied terms`() {
        withSchema { connection ->
            seedProjectConversation(connection, conversationId = "c8", projectId = "p8")
            seedProjectConversation(connection, conversationId = "c9", projectId = "p9")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "quarterly budget review")
            SqliteTestSupport.seedMessage(connection, id = "m9", conversationId = "c9", content = "quarterly budget review")
            SqliteTestSupport.seedMessage(connection, id = "m10", conversationId = "c8", content = "quarterly hiring plan")

            val rows = SqliteTestSupport.query(
                connection,
                ProjectKeywordSql.KEYWORD,
                "projectId" to "p8",
                "term1" to "quarterly",
                "term2" to "budget",
                "term3" to null,
                "term4" to null,
                "hitLimit" to 10,
            ) { it.getString("messageId") }

            assertEquals(listOf("m8"), rows)
        }
    }

    @Test
    fun `the migration statements are additive only`() {
        assertEquals(3, EmbeddingsSchema.STATEMENTS.size)
        EmbeddingsSchema.STATEMENTS.forEach { statement ->
            val upper = statement.uppercase()
            assertFalse("a migration must not drop a table: $statement", upper.contains("DROP TABLE"))
            assertFalse("a migration must not rewrite a table: $statement", upper.contains("ALTER TABLE"))
            assertFalse("a migration must not delete rows: $statement", upper.contains("DELETE FROM"))
            assertTrue("every statement must create something: $statement", upper.contains("CREATE"))
        }
    }

    @Test
    fun `applying the statements leaves existing history intact`() {
        SqliteTestSupport.openV6().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "still here")

            EmbeddingsSchema.STATEMENTS.forEach { statement ->
                connection.createStatement().use { it.execute(statement) }
            }

            assertEquals("still here", SqliteTestSupport.message(connection, "m8")["content"])
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun withSchema(block: (Connection) -> Unit) {
        SqliteTestSupport.openV7().use { connection ->
            connection.createStatement().use { statement ->
                EmbeddingsSchema.STATEMENTS.forEach { statement.execute(it) }
                // Room enables foreign keys for a database that declares one; without this the
                // cascade assertions would pass on a connection where no cascade ever runs.
                statement.execute("PRAGMA foreign_keys = ON")
            }
            block(connection)
        }
    }

    private fun seedProjectConversation(connection: Connection, conversationId: String, projectId: String) {
        SqliteTestSupport.seedConversation(connection, conversationId = conversationId)
        SqliteTestSupport.exec(
            connection,
            "UPDATE conversations SET projectId = :projectId WHERE id = :id",
            "projectId" to projectId,
            "id" to conversationId,
        )
    }

    private fun upsert(
        connection: Connection,
        messageId: String,
        model: String,
        vector: ByteArray,
        projectId: String = "p8",
        conversationId: String = "c8",
        at: Long = 1_000L,
    ) {
        SqliteTestSupport.exec(
            connection,
            EmbeddingSql.UPSERT,
            "messageId" to messageId,
            "model" to model,
            "projectId" to projectId,
            "conversationId" to conversationId,
            "dimension" to vector.size / 4,
            "vector" to vector,
            "sourceHash" to "hash-$messageId",
            "embeddedAtEpochMs" to at,
        )
    }

    private fun storedVector(connection: Connection, messageId: String, model: String): ByteArray =
        SqliteTestSupport.query(
            connection,
            "SELECT vector FROM message_embeddings WHERE messageId = :messageId AND model = :model",
            "messageId" to messageId,
            "model" to model,
        ) { it.getBytes("vector") }.single()

    private fun count(connection: Connection): Int =
        (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM message_embeddings") as Number).toInt()

    private fun primaryKeyColumns(connection: Connection, table: String): List<String> =
        SqliteTestSupport.query(connection, "PRAGMA table_info(`$table`)") { row ->
            row.getInt("pk") to row.getString("name")
        }
            .filter { (pk, _) -> pk > 0 }
            .sortedBy { (pk, _) -> pk }
            .map { (_, name) -> name }

    /** Eight bytes, two float32 values, little endian; the values are irrelevant to SQLite. */
    private fun bytes(seed: Int): ByteArray = byteArrayOf(
        0,
        0,
        0x80.toByte(),
        0x3F,
        (seed and 0xFF).toByte(),
        (seed shr 8 and 0xFF).toByte(),
        0,
        0x40,
    )
}
