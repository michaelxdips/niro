package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 2 → 3 (attachment references), proven on the SQLite engine the app actually uses.
 *
 * Two things must hold at once: the hand-written migration must produce exactly the schema Room
 * declares (column order, indices, foreign key), and the reference lifecycle must be enforced by the
 * database, a message deletion drops its attachment rows, so "referenced" cannot go stale.
 */
class Migration2To3Test {

    @Test
    fun migratedSchemaMatchesCommittedV3Schema() {
        val schema = SchemaJson.load(3)
        assertEquals(3, schema.version)
        assertEquals(
            setOf("conversations", "messages", "runs", "attachments"),
            schema.tableNames.toSet(),
        )

        SqliteTestSupport.openV3().use { connection ->
            schema.tableNames.forEach { table ->
                assertEquals(
                    "v3 columns of $table",
                    schema.fields(table).toSet(),
                    SqliteTestSupport.tableFields(connection, table),
                )
                assertEquals(
                    "v3 indices of $table",
                    schema.indices(table).toSet(),
                    SqliteTestSupport.tableIndices(connection, table),
                )
            }
        }
    }

    @Test
    fun migrationPreservesHistoryAndStartsWithNoReferences() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "u1", role = "USER", content = "hi", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a1", role = "ASSISTANT", content = "answer", finalizedAtEpochMs = 2_000L)

            SqliteTestSupport.migrateToV3(connection)

            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM conversations"))
            assertEquals(2L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM messages"))
            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))
            assertEquals("hi", SqliteTestSupport.message(connection, "u1")["content"])
        }
    }

    @Test
    fun deletingAMessageDropsItsReferenceRows() {
        SqliteTestSupport.openV3().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "answer", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedAttachment(connection, messageId = "a1", token = "att-1", storedName = "file-1.png")
            assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))

            SqliteTestSupport.exec(connection, ChatSql.DELETE_MESSAGE, "messageId" to "a1")

            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))
        }
    }

    @Test
    fun referenceQueriesAnswerWhatTheSweeperNeeds() {
        SqliteTestSupport.openV3().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "one", finalizedAtEpochMs = 1_000L)
            SqliteTestSupport.seedMessage(connection, id = "a2", content = "two", finalizedAtEpochMs = 1_000L)
            // Two messages share one stored file (identical content); a third file is referenced once.
            SqliteTestSupport.seedAttachment(connection, messageId = "a1", token = "att-1", storedName = "shared.png")
            SqliteTestSupport.seedAttachment(connection, messageId = "a2", token = "att-1", storedName = "shared.png")
            SqliteTestSupport.seedAttachment(connection, messageId = "a2", token = "att-2", storedName = "single.png")

            val referenced = SqliteTestSupport.query(connection, AttachmentSql.REFERENCED_STORED_NAMES) { it.getString(1) }
            assertEquals(setOf("shared.png", "single.png"), referenced.toSet())
            assertEquals(
                2L,
                SqliteTestSupport.change(connection, AttachmentSql.REFERENCE_COUNT, "storedName" to "shared.png"),
            )
            assertEquals(
                0L,
                SqliteTestSupport.change(connection, AttachmentSql.REFERENCE_COUNT, "storedName" to "gone.png"),
            )

            // Deleting one owner must not free a file the other owner still references.
            assertEquals(1, SqliteTestSupport.exec(connection, AttachmentSql.DELETE_FOR_MESSAGE, "messageId" to "a1"))
            assertEquals(
                1L,
                SqliteTestSupport.change(connection, AttachmentSql.REFERENCE_COUNT, "storedName" to "shared.png"),
            )
        }
    }

    @Test
    fun finalizingAMessageMarksItsReferencesOnce() {
        SqliteTestSupport.openV3().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            SqliteTestSupport.seedConversation(connection)
            SqliteTestSupport.seedMessage(connection, id = "a1", content = "", finalizedAtEpochMs = null)
            SqliteTestSupport.seedAttachment(connection, messageId = "a1", storedName = "one.png")

            assertEquals(1, SqliteTestSupport.exec(connection, AttachmentSql.MARK_FINALIZED, "messageId" to "a1", "finalizedAtEpochMs" to 5_000L))
            // Idempotent: the WHERE clause only touches rows that are still open.
            assertEquals(0, SqliteTestSupport.exec(connection, AttachmentSql.MARK_FINALIZED, "messageId" to "a1", "finalizedAtEpochMs" to 9_000L))

            val finalized = SqliteTestSupport.query(connection, AttachmentSql.FOR_MESSAGE, "messageId" to "a1") {
                it.getLong("finalizedAtEpochMs")
            }
            assertEquals(listOf(5_000L), finalized)
        }
    }

    @Test
    fun aReferenceCannotPointAtAMissingMessage() {
        SqliteTestSupport.openV3().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA foreign_keys = ON")
            val thrown = runCatching {
                SqliteTestSupport.seedAttachment(connection, messageId = "missing", storedName = "orphan.png")
            }.isFailure
            assertTrue("the FK must reject a row whose message does not exist", thrown)
            assertEquals(0L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM attachments"))
        }
    }
}
