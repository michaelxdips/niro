package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.SQLException

/**
 * Schema 7 -> 8 against a real SQLite engine.
 *
 * The first assertion is the one that matters: the hand-written DDL is compared to the committed Room
 * schema for version 8, field by field and index by index. Room validates that same description when
 * it opens a migrated file, so a mismatch fails here instead of on a user's device.
 *
 * The vector column is opaque bytes, so what is proved about it is its shape: it is NOT NULL, it is a
 * BLOB, and its declared dimension travels beside it. Cosine similarity itself is proved in the app
 * module, where the math lives.
 */
class Migration7To8Test {

    private val schema = SchemaJson.load(8)

    @Test
    fun `embedding table matches the Room declaration`() {
        SqliteTestSupport.openV8().use { connection ->
            assertEquals(
                schema.fields("message_embeddings").toSet(),
                SqliteTestSupport.tableFields(connection, "message_embeddings"),
            )
            assertEquals(
                schema.indices("message_embeddings").toSet(),
                SqliteTestSupport.tableIndices(connection, "message_embeddings"),
            )
        }
    }

    @Test
    fun `history survives the migration`() {
        SqliteTestSupport.openV7().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8", content = "keep me too")
            val before = SqliteTestSupport.message(connection, "m8")["content"]

            SqliteTestSupport.migrateToV8(connection)

            assertEquals(before, SqliteTestSupport.message(connection, "m8")["content"])
            assertEquals(8, (SqliteTestSupport.scalar(connection, "PRAGMA user_version") as Number).toInt())
        }
    }

    @Test
    fun `an embedding is bound to its message and disappears with it`() {
        SqliteTestSupport.openV8().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8")
            insertEmbedding(connection, messageId = "m8")
            assertEquals(
                1L,
                (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM message_embeddings") as Number).toLong(),
            )

            SqliteTestSupport.exec(connection, "DELETE FROM messages WHERE id = 'm8'")

            assertEquals(
                0L,
                (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM message_embeddings") as Number).toLong(),
            )
        }
    }

    @Test
    fun `an embedding cannot outlive its message`() {
        SqliteTestSupport.openV8().use { connection ->
            try {
                insertEmbedding(connection, messageId = "missing")
                throw AssertionError("the foreign key should have refused the row")
            } catch (expected: SQLException) {
                assertTrue(
                    "unexpected failure: ${expected.message}",
                    expected.message.orEmpty().contains("FOREIGN KEY", ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun `one message holds one vector per model`() {
        SqliteTestSupport.openV8().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c8")
            SqliteTestSupport.seedMessage(connection, id = "m8", conversationId = "c8")
            insertEmbedding(connection, messageId = "m8", model = "small")
            insertEmbedding(connection, messageId = "m8", model = "large")
            assertEquals(
                2L,
                (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM message_embeddings") as Number).toLong(),
            )
        }
    }

    private fun insertEmbedding(
        connection: java.sql.Connection,
        messageId: String,
        model: String = "small",
    ) {
        SqliteTestSupport.exec(
            connection,
            EmbeddingSql.UPSERT,
            "messageId" to messageId,
            "model" to model,
            "projectId" to null,
            "conversationId" to "c8",
            "dimension" to 2,
            "vector" to byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
            "sourceHash" to "hash",
            "embeddedAtEpochMs" to 1_000L,
        )
    }
}
