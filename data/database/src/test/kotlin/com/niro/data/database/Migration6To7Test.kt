package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.SQLException

/**
 * Schema 6 -> 7 against a real SQLite engine.
 *
 * The first assertion is the one that matters: the hand-written DDL is compared to the committed Room
 * schema for version 7, field by field and index by index. Room validates that same description when
 * it opens a migrated file, so a mismatch fails here rather than on a user's device.
 *
 * The foreign key is part of that comparison, and the cascade is proved by deleting a conversation:
 * a schedule pointing at a deleted chat must disappear with it, because a task that fires into
 * nothing is worse than no task.
 */
class Migration6To7Test {

    private val schema = SchemaJson.load(7)

    @Test
    fun `scheduled tasks table matches the Room declaration`() {
        SqliteTestSupport.openV7().use { connection ->
            assertEquals(
                schema.fields("scheduled_tasks").toSet(),
                SqliteTestSupport.tableFields(connection, "scheduled_tasks"),
            )
            assertEquals(
                schema.indices("scheduled_tasks").toSet(),
                SqliteTestSupport.tableIndices(connection, "scheduled_tasks"),
            )
        }
    }

    @Test
    fun `history survives the migration`() {
        SqliteTestSupport.openV6().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c7")
            SqliteTestSupport.seedMessage(connection, id = "m7", conversationId = "c7", content = "still here")
            val before = SqliteTestSupport.message(connection, "m7")["content"]

            SqliteTestSupport.migrateToV7(connection)

            assertEquals(before, SqliteTestSupport.message(connection, "m7")["content"])
            assertEquals(7, (SqliteTestSupport.scalar(connection, "PRAGMA user_version") as Number).toInt())
        }
    }

    @Test
    fun `a schedule is bound to its conversation and disappears with it`() {
        SqliteTestSupport.openV7().use { connection ->
            SqliteTestSupport.seedConversation(connection, conversationId = "c7")
            insertTask(connection, id = "t1", conversationId = "c7")
            assertEquals(1L, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM scheduled_tasks") as Number).toLong())

            SqliteTestSupport.exec(connection, "DELETE FROM conversations WHERE id = 'c7'")

            assertEquals(0L, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM scheduled_tasks") as Number).toLong())
        }
    }

    @Test
    fun `a schedule with no conversation is legal`() {
        SqliteTestSupport.openV7().use { connection ->
            insertTask(connection, id = "t2", conversationId = null)
            assertEquals(1L, (SqliteTestSupport.scalar(connection, "SELECT COUNT(*) FROM scheduled_tasks") as Number).toLong())
        }
    }

    @Test
    fun `a schedule cannot point at a conversation that does not exist`() {
        SqliteTestSupport.openV7().use { connection ->
            try {
                insertTask(connection, id = "t3", conversationId = "missing")
                throw AssertionError("the foreign key should have refused the row")
            } catch (expected: SQLException) {
                assertTrue(
                    "unexpected failure: ${expected.message}",
                    expected.message.orEmpty().contains("FOREIGN KEY", ignoreCase = true),
                )
            }
        }
    }

    private fun insertTask(connection: java.sql.Connection, id: String, conversationId: String?) {
        SqliteTestSupport.exec(
            connection,
            ScheduledTaskSql.INSERT,
            "id" to id,
            "name" to "nightly summary",
            "prompt" to "summarise the repo",
            "conversationId" to conversationId,
            "cron" to "0 3 * * *",
            "timezone" to "Asia/Jakarta",
            "state" to ScheduledTaskState.ACTIVE,
            "nextRunAtEpochMs" to 1_000L,
            "nowEpochMs" to 1_000L,
        )
    }
}
