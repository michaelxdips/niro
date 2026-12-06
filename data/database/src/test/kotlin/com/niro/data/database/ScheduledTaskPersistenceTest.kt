package com.niro.data.database

import java.sql.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `scheduled_tasks` DDL and every state rule in [ScheduledTaskSql], on a real SQLite engine over the
 * committed v6 schema. The integrator composes [ScheduledTasksSchema.STATEMENTS] into Migration6To7,
 * so this file is the executable form of that contract: columns, indices, the foreign key, and the
 * conditional updates the DAO relies on.
 */
class ScheduledTaskPersistenceTest {

    private fun migrated(): Connection = SqliteTestSupport.openV6().apply {
        createStatement().use { statement -> ScheduledTasksSchema.STATEMENTS.forEach(statement::execute) }
        // SQLite defaults foreign keys off per connection; Room turns them on. The cascade test needs
        // the same setting the app will run with.
        createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
    }

    private fun Connection.seedTask(
        id: String = "task-1",
        name: String = "Morning brief",
        prompt: String = "Summarise yesterday's notes",
        conversationId: String? = null,
        cron: String = "0 7 * * *",
        state: String = ScheduledTaskState.ACTIVE,
        nextRunAtEpochMs: Long? = 1_000L,
        nowEpochMs: Long = 900L,
    ): Int = SqliteTestSupport.exec(
        this,
        ScheduledTaskSql.INSERT,
        "id" to id,
        "name" to name,
        "prompt" to prompt,
        "conversationId" to conversationId,
        "cron" to cron,
        "timezone" to "Asia/Jakarta",
        "state" to state,
        "nextRunAtEpochMs" to nextRunAtEpochMs,
        "nowEpochMs" to nowEpochMs,
    )

    private fun Connection.column(id: String, name: String): Any? =
        SqliteTestSupport.scalar(this, "SELECT `$name` FROM scheduled_tasks WHERE id = :id", "id" to id)

    /** SQLite hands integers back as Integer or Long depending on magnitude; compare as Long. */
    private fun Connection.longColumn(id: String, name: String): Long? = (column(id, name) as? Number)?.toLong()

    /**
     * Runs an UPDATE and returns the rows it wrote. `SqliteTestSupport.change` is for a SELECT that
     * returns one number; an UPDATE needs `executeUpdate`, or the driver rejects it as a query.
     */
    private fun Connection.update(sql: String, vararg values: Pair<String, Any?>): Int =
        SqliteTestSupport.exec(this, sql, *values)

    @Test
    fun `the table has the columns the entity declares`() {
        migrated().use { connection ->
            val expected = setOf(
                SchemaField("id", "TEXT", notNull = true, defaultValue = null),
                SchemaField("name", "TEXT", notNull = true, defaultValue = null),
                SchemaField("prompt", "TEXT", notNull = true, defaultValue = null),
                SchemaField("conversationId", "TEXT", notNull = false, defaultValue = null),
                SchemaField("cron", "TEXT", notNull = true, defaultValue = null),
                SchemaField("timezone", "TEXT", notNull = true, defaultValue = null),
                SchemaField("state", "TEXT", notNull = true, defaultValue = null),
                SchemaField("nextRunAtEpochMs", "INTEGER", notNull = false, defaultValue = null),
                SchemaField("lastRunAtEpochMs", "INTEGER", notNull = false, defaultValue = null),
                SchemaField("lastOutcome", "TEXT", notNull = false, defaultValue = null),
                SchemaField("lastRunId", "TEXT", notNull = false, defaultValue = null),
                SchemaField("consecutiveFailures", "INTEGER", notNull = true, defaultValue = null),
                SchemaField("createdAtEpochMs", "INTEGER", notNull = true, defaultValue = null),
                SchemaField("updatedAtEpochMs", "INTEGER", notNull = true, defaultValue = null),
            )
            assertEquals(expected, SqliteTestSupport.tableFields(connection, "scheduled_tasks"))
        }
    }

    @Test
    fun `both declared indices exist and are not unique`() {
        migrated().use { connection ->
            val indices = SqliteTestSupport.tableIndices(connection, "scheduled_tasks")
            assertEquals(
                setOf(
                    SchemaIndex(
                        name = "index_scheduled_tasks_state_nextRunAtEpochMs",
                        unique = false,
                        columns = listOf("state", "nextRunAtEpochMs"),
                    ),
                    SchemaIndex(
                        name = "index_scheduled_tasks_conversationId",
                        unique = false,
                        columns = listOf("conversationId"),
                    ),
                ),
                indices,
            )
        }
    }

    @Test
    fun `the conversation reference is a cascade delete foreign key`() {
        migrated().use { connection ->
            val rows = SqliteTestSupport.query(
                connection,
                "PRAGMA foreign_key_list(`scheduled_tasks`)",
            ) { row ->
                listOf(
                    row.getString("table"),
                    row.getString("from"),
                    row.getString("to"),
                    row.getString("on_delete"),
                )
            }
            assertEquals(listOf(listOf("conversations", "conversationId", "id", "CASCADE")), rows)
        }
    }

    @Test
    fun `the migration is additive and leaves existing conversations readable`() = migrated().use { connection ->
        SqliteTestSupport.seedConversation(connection)
        val title = SqliteTestSupport.scalar(connection, "SELECT title FROM conversations WHERE id = :id", "id" to "c1")
        assertEquals("conversation c1", title)
    }

    @Test
    fun `creating the same id twice leaves one row`() = migrated().use { connection ->
        connection.seedTask()
        connection.seedTask()
        assertEquals(1L, SqliteTestSupport.change(connection, "SELECT COUNT(*) FROM scheduled_tasks"))
    }

    @Test
    fun `a due task is claimable exactly once`() = migrated().use { connection ->
        connection.seedTask(nextRunAtEpochMs = 1_000L)
        assertEquals(1, connection.update(ScheduledTaskSql.CLAIM, "id" to "task-1", "nowEpochMs" to 1_000L))
        assertEquals(ScheduledTaskState.RUNNING, connection.column("task-1", "state"))
        assertEquals(1_000L, connection.longColumn("task-1", "lastRunAtEpochMs"))
        // A second scheduler tick must not run the same task twice.
        assertEquals(0, connection.update(ScheduledTaskSql.CLAIM, "id" to "task-1", "nowEpochMs" to 1_000L))
    }

    @Test
    fun `a task whose time has not come is not claimable`() = migrated().use { connection ->
        connection.seedTask(nextRunAtEpochMs = 5_000L)
        assertEquals(0, connection.update(ScheduledTaskSql.CLAIM, "id" to "task-1", "nowEpochMs" to 4_999L))
        assertEquals(ScheduledTaskState.ACTIVE, connection.column("task-1", "state"))
    }

    @Test
    fun `a paused task never appears as due`() = migrated().use { connection ->
        connection.seedTask()
        assertEquals(1, connection.update(ScheduledTaskSql.PAUSE, "id" to "task-1", "nowEpochMs" to 1_000L))
        assertNull(connection.column("task-1", "nextRunAtEpochMs"))
        val due = SqliteTestSupport.query(connection, ScheduledTaskSql.DUE, "nowEpochMs" to 9_999L, "limit" to 10) { it.getString("id") }
        assertTrue("paused task was due: $due", due.isEmpty())
    }

    @Test
    fun `only a claimed task can be finished`() = migrated().use { connection ->
        connection.seedTask()
        val beforeClaim = connection.update(ScheduledTaskSql.FINISH,
            "id" to "task-1",
            "state" to ScheduledTaskState.ACTIVE,
            "outcome" to ScheduledTaskOutcome.OK,
            "lastRunId" to "run-1",
            "nextRunAtEpochMs" to 86_400_000L,
            "consecutiveFailures" to 0,
            "nowEpochMs" to 2_000L,
        )
        assertEquals("an unclaimed task must not accept a result", 0, beforeClaim)

        assertEquals(1, connection.update(ScheduledTaskSql.CLAIM, "id" to "task-1", "nowEpochMs" to 1_000L))
        val afterClaim = connection.update(ScheduledTaskSql.FINISH,
            "id" to "task-1",
            "state" to ScheduledTaskState.ACTIVE,
            "outcome" to ScheduledTaskOutcome.OK,
            "lastRunId" to "run-1",
            "nextRunAtEpochMs" to 86_400_000L,
            "consecutiveFailures" to 0,
            "nowEpochMs" to 2_000L,
        )
        assertEquals(1, afterClaim)
        assertEquals(ScheduledTaskState.ACTIVE, connection.column("task-1", "state"))
        assertEquals(86_400_000L, connection.longColumn("task-1", "nextRunAtEpochMs"))
        assertEquals("run-1", connection.column("task-1", "lastRunId"))
    }

    @Test
    fun `resume is refused unless the task is paused`() = migrated().use { connection ->
        connection.seedTask()
        assertEquals(
            "an active task has nothing to resume",
            0,
            connection.update(ScheduledTaskSql.RESUME, "id" to "task-1", "nextRunAtEpochMs" to 5_000L, "nowEpochMs" to 1_000L),
        )
        connection.update(ScheduledTaskSql.PAUSE, "id" to "task-1", "nowEpochMs" to 1_000L)
        assertEquals(
            1,
            connection.update(ScheduledTaskSql.RESUME, "id" to "task-1", "nextRunAtEpochMs" to 5_000L, "nowEpochMs" to 1_000L),
        )
        assertEquals(5_000L, connection.longColumn("task-1", "nextRunAtEpochMs"))
        assertEquals(ScheduledTaskState.ACTIVE, connection.column("task-1", "state"))
    }

    @Test
    fun `an interrupted run is returned to active on boot`() = migrated().use { connection ->
        connection.seedTask(state = ScheduledTaskState.RUNNING, nextRunAtEpochMs = null)
        assertEquals(1, connection.update(ScheduledTaskSql.RESET_RUNNING, "nowEpochMs" to 5_000L))
        assertEquals(ScheduledTaskState.ACTIVE, connection.column("task-1", "state"))
        assertEquals(ScheduledTaskOutcome.INTERRUPTED, connection.column("task-1", "lastOutcome"))
    }

    @Test
    fun `deleting a conversation deletes its tasks and keeps unattached ones`() = migrated().use { connection ->
        SqliteTestSupport.seedConversation(connection, conversationId = "c1")
        connection.seedTask(id = "attached", conversationId = "c1")
        connection.seedTask(id = "floating", conversationId = null)
        SqliteTestSupport.exec(connection, "DELETE FROM conversations WHERE id = :id", "id" to "c1")
        assertNull(connection.column("attached", "id"))
        assertNotNull(connection.column("floating", "id"))
    }

    @Test
    fun `a task pointing at a missing conversation is refused`() = migrated().use { connection ->
        val failed = runCatching { connection.seedTask(conversationId = "nope") }
        assertTrue("the foreign key must refuse an orphan reference", failed.isFailure)
    }
}
