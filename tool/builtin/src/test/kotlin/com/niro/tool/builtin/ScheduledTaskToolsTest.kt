package com.niro.tool.builtin

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `task_create` and `task_control` against a fake store. The cases that matter are the refusals: a
 * bad cron must never reach storage, and a missing store must say so instead of returning an id.
 */
class ScheduledTaskToolsTest {

    private class FakeStore : ScheduledTaskPort {
        val created = mutableListOf<ScheduledTaskInput>()
        val tasks = linkedMapOf<String, ScheduledTaskView>()
        var nextRunAtEpochMs: Long = java.time.Instant.parse("2026-01-02T00:00:00Z").toEpochMilli()
        var refuseCreate: String? = null
        var refuseChange = false
        val calls = mutableListOf<String>()

        override suspend fun create(input: ScheduledTaskInput): Result<ScheduledTaskView> {
            calls += "create"
            refuseCreate?.let { return Result.failure(IllegalArgumentException(it)) }
            val id = "task-${tasks.size + 1}"
            created += input
            val view = ScheduledTaskView(
                id = id,
                name = input.name,
                prompt = input.prompt,
                cron = input.cron,
                timezone = input.timezone,
                state = "active",
                nextRunAtEpochMs = nextRunAtEpochMs,
                lastRunAtEpochMs = null,
                lastOutcome = null,
                consecutiveFailures = 0,
            )
            tasks[id] = view
            return Result.success(view)
        }

        override suspend fun list(): List<ScheduledTaskView> = tasks.values.toList()

        override suspend fun find(id: String): ScheduledTaskView? = tasks[id]

        override suspend fun pause(id: String): Boolean {
            calls += "pause:$id"
            return !refuseChange && tasks.containsKey(id)
        }

        override suspend fun resume(id: String): Boolean {
            calls += "resume:$id"
            return !refuseChange && tasks.containsKey(id)
        }

        override suspend fun delete(id: String): Boolean {
            calls += "delete:$id"
            return tasks.remove(id) != null
        }

        override suspend fun runNow(id: String): Boolean {
            calls += "run_now:$id"
            return !refuseChange && tasks.containsKey(id)
        }
    }

    private fun create(store: ScheduledTaskPort?, json: String): String = runBlocking {
        when (val result = TaskCreateTool(store).execute(json)) {
            is com.niro.core.contracts.ToolResult.Success -> "ok: ${result.content}"
            is com.niro.core.contracts.ToolResult.Failure -> "failed: ${result.message}"
            com.niro.core.contracts.ToolResult.Denied -> "denied"
        }
    }

    private fun control(store: ScheduledTaskPort?, json: String): String = runBlocking {
        when (val result = TaskControlTool(store).execute(json)) {
            is com.niro.core.contracts.ToolResult.Success -> "ok: ${result.content}"
            is com.niro.core.contracts.ToolResult.Failure -> "failed: ${result.message}"
            com.niro.core.contracts.ToolResult.Denied -> "denied"
        }
    }

    @Test
    fun `a create stores the task and reports the next run time`() {
        val store = FakeStore()
        val output = create(
            store,
            """{"prompt":"Summarise the notes","cron":"0 7 * * *","timezone":"Asia/Jakarta"}""",
        )
        assertTrue(output, output.startsWith("ok: created task task-1"))
        assertTrue(output, output.contains("next run 2026-01-02T07:00:00+07:00"))
        assertEquals(1, store.created.size)
        with(store.created.single()) {
            assertEquals("Summarise the notes", name)
            assertEquals("0 7 * * *", cron)
            assertEquals("Asia/Jakarta", timezone)
            assertEquals(null, conversationId)
        }
    }

    @Test
    fun `a name defaults to the first line of the prompt`() {
        val store = FakeStore()
        create(store, """{"prompt":"Line one\nline two","cron":"0 7 * * *"}""")
        assertEquals("Line one", store.created.single().name)
    }

    @Test
    fun `a bad cron is refused before anything is stored`() {
        val store = FakeStore()
        val output = create(store, """{"prompt":"x","cron":"0 7 * *"}""")
        assertTrue(output, output.contains("invalid cron"))
        assertTrue(output, output.contains("5 fields"))
        assertTrue("nothing may be stored", store.calls.isEmpty())
    }

    @Test
    fun `an unknown time zone is refused`() {
        val store = FakeStore()
        val output = create(store, """{"prompt":"x","cron":"0 7 * * *","timezone":"Mars/Olympus"}""")
        assertTrue(output, output.contains("unknown time zone"))
        assertTrue(store.calls.isEmpty())
    }

    @Test
    fun `a missing prompt is refused`() {
        assertTrue(create(FakeStore(), """{"cron":"0 7 * * *"}""").contains("missing required argument: prompt"))
    }

    @Test
    fun `an overlong prompt is refused`() {
        val output = create(FakeStore(), """{"prompt":"${"x".repeat(8_001)}","cron":"0 7 * * *"}""")
        assertTrue(output, output.contains("longer than 8000"))
    }

    @Test
    fun `a build without a task store says so`() {
        val output = create(null, """{"prompt":"x","cron":"0 7 * * *"}""")
        assertTrue(output, output.contains("no task store is wired"))
    }

    @Test
    fun `a store refusal is passed through instead of being reported as success`() {
        val store = FakeStore().apply { refuseCreate = "the schedule table is unavailable" }
        val output = create(store, """{"prompt":"x","cron":"0 7 * * *"}""")
        assertTrue(output, output.contains("the schedule table is unavailable"))
    }

    @Test
    fun `list renders one line per task`() = runBlocking {
        val store = FakeStore()
        TaskCreateTool(store).execute("""{"prompt":"a","cron":"0 7 * * *"}""")
        TaskCreateTool(store).execute("""{"prompt":"b","cron":"0 8 * * *"}""")
        val result = TaskControlTool(store).execute("""{"action":"list"}""")
        val text = (result as com.niro.core.contracts.ToolResult.Success).content
        assertEquals(2, text.lines().count { it.startsWith("- task-") })
    }

    @Test
    fun `list on an empty store says so instead of returning nothing`() {
        assertTrue(control(FakeStore(), """{"action":"list"}""").contains("(no scheduled tasks)"))
    }

    @Test
    fun `pause resumes and delete each call the store once`() = runBlocking {
        val store = FakeStore()
        TaskCreateTool(store).execute("""{"prompt":"a","cron":"0 7 * * *"}""")
        assertTrue(control(store, """{"action":"pause","id":"task-1"}""").contains("is paused"))
        assertTrue(control(store, """{"action":"resume","id":"task-1"}""").contains("active again"))
        assertTrue(control(store, """{"action":"run_now","id":"task-1"}""").contains("queued to run now"))
        assertTrue(control(store, """{"action":"delete","id":"task-1"}""").contains("deleted"))
        assertEquals(listOf("pause:task-1", "resume:task-1", "run_now:task-1", "delete:task-1"), store.calls.drop(1))
    }

    @Test
    fun `show describes the task`() {
        val store = FakeStore()
        runBlocking { TaskCreateTool(store).execute("""{"prompt":"a","cron":"0 7 * * *"}""") }
        val text = control(store, """{"action":"show","id":"task-1"}""")
        assertTrue(text, text.contains("cron: 0 7 * * *"))
        assertTrue(text, text.contains("state: active"))
    }

    @Test
    fun `an unknown id is refused without touching other tasks`() {
        assertTrue(control(FakeStore(), """{"action":"pause","id":"nope"}""").contains("no task with id nope"))
    }

    @Test
    fun `every action except list needs an id`() {
        val store = FakeStore()
        for (action in listOf("show", "pause", "resume", "run_now", "delete")) {
            val output = control(store, """{"action":"$action"}""")
            assertTrue("$action: $output", output.contains("needs an id"))
        }
    }

    @Test
    fun `a refused change is reported as a failure`() {
        val store = FakeStore().apply { refuseChange = true }
        runBlocking { TaskCreateTool(store).execute("""{"prompt":"a","cron":"0 7 * * *"}""") }
        assertTrue(control(store, """{"action":"pause","id":"task-1"}""").contains("already paused"))
        assertTrue(control(store, """{"action":"resume","id":"task-1"}""").contains("nothing to resume"))
        assertTrue(control(store, """{"action":"run_now","id":"task-1"}""").contains("must be resumed first"))
    }

    @Test
    fun `an unknown action lists the supported ones`() {
        val output = control(FakeStore(), """{"action":"explode","id":"task-1"}""")
        assertTrue(output, output.contains("unknown action: explode"))
        assertTrue(output, output.contains("run_now"))
    }

    @Test
    fun `a control build without a task store says so`() {
        assertTrue(control(null, """{"action":"list"}""").contains("no task store is wired"))
    }
}
