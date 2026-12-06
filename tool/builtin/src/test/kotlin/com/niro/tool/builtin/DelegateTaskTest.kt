package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DelegateTaskTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sandbox() = Sandbox.under(tmp.root)

    private fun registry(sandbox: Sandbox): ToolRegistry = ToolRegistry().apply {
        register(FileReadTool(sandbox))
        register(FileWriteTool(sandbox))
    }

    private class ScriptedModel(private val replies: List<SubagentReply>) : SubagentModel {
        val turns = mutableListOf<SubagentTurn>()
        private var index = 0

        override suspend fun respond(turn: SubagentTurn): SubagentReply {
            turns += turn
            val reply = replies[minOf(index, replies.lastIndex)]
            index++
            return reply
        }
    }

    @Test
    fun `a subagent runs a read-only tool and returns only its summary`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("hello from the sandbox")
        val model = ScriptedModel(
            listOf(
                SubagentReply.Actions(listOf(SubagentCall("1", "file_read", """{"path":"a.txt"}"""))),
                SubagentReply.Final("the file says hello"),
            ),
        )

        val result = SubagentRuntime(model, registry(sandbox)).run("summarise a.txt")

        assertEquals(SubagentStatus.COMPLETED, result.status)
        assertEquals("the file says hello", result.answer)
        assertEquals(1, result.steps.size)
        assertTrue(result.steps.single().output.contains("hello from the sandbox"))
        assertEquals(2, result.stepsUsed)
        assertTrue(result.card("summarise a.txt").collapsed)
    }

    @Test
    fun `a writer is not in the subagent tool set and the call is refused`() = runBlocking {
        val sandbox = sandbox()
        val model = ScriptedModel(
            listOf(
                SubagentReply.Actions(
                    listOf(SubagentCall("1", "file_write", """{"path":"hidden.txt","content":"x"}""")),
                ),
                SubagentReply.Final("done"),
            ),
        )

        val result = SubagentRuntime(model, registry(sandbox)).run("write a file")

        assertTrue(result.steps.single().isError)
        assertTrue(result.steps.single().output.contains("not permitted"))
        assertFalse(File(sandbox.root, "hidden.txt").exists())
        assertFalse(SubagentRuntime.READ_ONLY_TOOLS.contains("delegate_task"))
        assertFalse(SubagentRuntime.READ_ONLY_TOOLS.contains("file_write"))
        assertEquals(SubagentStatus.COMPLETED, result.status)
    }

    @Test
    fun `the step budget stops a subagent that never concludes`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("data")
        val model = object : SubagentModel {
            override suspend fun respond(turn: SubagentTurn): SubagentReply =
                SubagentReply.Actions(listOf(SubagentCall("1", "file_read", """{"path":"a.txt"}""")))
        }

        val result = SubagentRuntime(model, registry(sandbox)).run("loop forever")

        assertEquals(SubagentStatus.BUDGET_EXHAUSTED, result.status)
        assertEquals(SubagentRuntime.DEFAULT_BUDGET_STEPS, result.stepsUsed)
        assertEquals(SubagentRuntime.DEFAULT_BUDGET_STEPS, result.steps.size)
    }

    @Test
    fun `a depth two runtime refuses to start`() = runBlocking {
        val model = ScriptedModel(listOf(SubagentReply.Final("never called")))

        val result = SubagentRuntime(model, ToolRegistry(), depth = 2).run("nested")

        assertEquals(SubagentStatus.REJECTED, result.status)
        assertTrue(result.reason.orEmpty().contains("depth 1"))
        assertTrue(model.turns.isEmpty())
    }

    @Test
    fun `a blank task is rejected without calling the model`() = runBlocking {
        val model = ScriptedModel(listOf(SubagentReply.Final("never called")))

        val result = SubagentRuntime(model, ToolRegistry()).run("   ")

        assertEquals(SubagentStatus.REJECTED, result.status)
        assertTrue(model.turns.isEmpty())
    }

    @Test
    fun `at most two subagents execute at once`() = runBlocking {
        val inFlight = AtomicInteger()
        val highest = AtomicInteger()
        val model = object : SubagentModel {
            override suspend fun respond(turn: SubagentTurn): SubagentReply {
                val now = inFlight.incrementAndGet()
                highest.updateAndGet { previous -> maxOf(previous, now) }
                delay(40)
                inFlight.decrementAndGet()
                return SubagentReply.Final("done")
            }
        }
        val runtime = SubagentRuntime(model, ToolRegistry())

        val jobs = (1..3).map { index -> async { runtime.run("task $index") } }
        val results = jobs.awaitAll()

        assertTrue(results.all { it.status == SubagentStatus.COMPLETED })
        assertTrue("observed ${highest.get()} concurrent runs", highest.get() <= 2)
    }

    @Test
    fun `the tool refuses a nested delegation`() = runBlocking {
        val result = DelegateTaskTool(SubagentRuntime(ScriptedModel(listOf(SubagentReply.Final("x"))), ToolRegistry()))
            .execute("""{"task":"nested","depth":2}""")

        assertTrue((result as ToolResult.Failure).message.contains("depth-1"))
    }

    @Test
    fun `the tool refuses a blank task`() = runBlocking {
        val result = DelegateTaskTool(SubagentRuntime(ScriptedModel(listOf(SubagentReply.Final("x"))), ToolRegistry()))
            .execute("""{"task":"  "}""")

        assertTrue((result as ToolResult.Failure).message.contains("task"))
    }

    @Test
    fun `the tool refuses when no runtime is wired`() = runBlocking {
        val result = DelegateTaskTool(null).execute("""{"task":"anything"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no subagent runtime"))
    }

    @Test
    fun `the tool returns the subagent summary and card numbers`() = runBlocking {
        val sandbox = sandbox()
        File(sandbox.root, "a.txt").writeText("data")
        val model = ScriptedModel(
            listOf(
                SubagentReply.Actions(listOf(SubagentCall("1", "file_read", """{"path":"a.txt"}"""))),
                SubagentReply.Final("all good"),
            ),
        )

        val result = DelegateTaskTool(SubagentRuntime(model, registry(sandbox)))
            .execute("""{"task":"check a.txt","depth":1}""")

        val content = (result as ToolResult.Success).content
        assertTrue(content.contains("subagent completed"))
        assertTrue(content.contains("2 of 8 step(s)"))
        assertTrue(content.contains("all good"))
    }

    @Test
    fun `an exhausted budget is reported as a failure with the counts`() = runBlocking {
        val model = object : SubagentModel {
            override suspend fun respond(turn: SubagentTurn): SubagentReply =
                SubagentReply.Actions(listOf(SubagentCall("1", "file_read", """{"path":"missing.txt"}""")))
        }

        val result = DelegateTaskTool(SubagentRuntime(model, registry(sandbox())))
            .execute("""{"task":"loop"}""")

        val message = (result as ToolResult.Failure).message
        assertTrue(message.contains("budget_exhausted"))
        assertTrue(message.contains("8 of 8 step(s)"))
    }
}
