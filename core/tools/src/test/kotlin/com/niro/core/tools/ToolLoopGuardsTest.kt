package com.niro.core.tools

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two stops a round budget cannot provide: a model repeating itself, and a run whose output has
 * already outgrown the window.
 */
class ToolLoopGuardsTest {

    private fun driver(
        tool: FakeTool,
        maxIdenticalRounds: Int = 3,
        maxOutputBytesPerRun: Int = 400_000,
    ): ToolRoundDriver {
        val registry = ToolRegistry().apply { register(tool) }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = StaticToolAuthorization(mapOf(tool.name to ToolTier.READ_ONLY)),
            executor = ToolExecutor(),
        )
        return ToolRoundDriver(runner, maxIdenticalRounds, maxOutputBytesPerRun)
    }

    private fun echo(id: String, args: String = "{}") = call(name = "echo", argumentsJson = args, callId = id)

    @Test
    fun `the same call with a fresh id is refused after the limit, without executing`() = runBlocking {
        val tool = FakeTool("echo")
        val subject = driver(tool, maxIdenticalRounds = 3)

        val first = subject.onWaitingForTool("run", listOf(echo("c1"))) as ToolRoundOutcome.Produced
        assertEquals(false, first.results.single().isError)
        subject.onWaitingForTool("run", listOf(echo("c2")))
        subject.onWaitingForTool("run", listOf(echo("c3")))
        val fourth = subject.onWaitingForTool("run", listOf(echo("c4"))) as ToolRoundOutcome.Produced

        assertEquals("three real executions, the fourth refused", 3, tool.executions)
        assertTrue(fourth.results.single().isError)
        assertTrue(fourth.results.single().output.contains("repeated"))
    }

    @Test
    fun `different arguments are progress, not repetition`() = runBlocking {
        val tool = FakeTool("echo")
        val subject = driver(tool, maxIdenticalRounds = 2)

        repeat(5) { index ->
            val outcome = subject.onWaitingForTool("run", listOf(echo("c$index", """{"step":$index}""")))
                as ToolRoundOutcome.Produced
            assertEquals("step $index is a new call", false, outcome.results.single().isError)
        }

        assertEquals(5, tool.executions)
    }

    @Test
    fun `a refusal still consumes a round so the guard cannot be bypassed`() = runBlocking {
        val tool = FakeTool("echo")
        val subject = driver(tool, maxIdenticalRounds = 1)

        subject.onWaitingForTool("run", listOf(echo("c1")))
        subject.onWaitingForTool("run", listOf(echo("c2")))
        val third = subject.onWaitingForTool("run", listOf(echo("c3"))) as ToolRoundOutcome.Produced

        assertTrue(third.results.single().isError)
        assertEquals("only the first call executed", 1, tool.executions)
        assertEquals(3, subject.roundsFor("run"))
    }

    @Test
    fun `an exhausted output budget refuses further rounds`() = runBlocking {
        val tool = FakeTool("echo") { ToolResult.Success("x".repeat(500)) }
        // One 500-byte result already exceeds this budget, so the NEXT round must be refused.
        val subject = driver(tool, maxOutputBytesPerRun = 400)

        val first = subject.onWaitingForTool("run", listOf(echo("c1", """{"i":1}"""))) as ToolRoundOutcome.Produced
        assertEquals(false, first.results.single().isError)

        val second = subject.onWaitingForTool("run", listOf(echo("c2", """{"i":2}"""))) as ToolRoundOutcome.Produced

        assertTrue(second.results.single().isError)
        assertTrue(second.results.single().output.contains("budget"))
        assertEquals("the second call never ran", 1, tool.executions)
    }

    @Test
    fun `the output counter accumulates across rounds`() = runBlocking {
        val tool = FakeTool("echo") { ToolResult.Success("x".repeat(100)) }
        val subject = driver(tool, maxOutputBytesPerRun = 1_000_000)

        subject.onWaitingForTool("run", listOf(echo("c1", """{"i":1}""")))
        subject.onWaitingForTool("run", listOf(echo("c2", """{"i":2}""")))

        assertEquals(200, subject.outputBytesFor("run"))
    }

    @Test
    fun `forget clears every counter for a settled run`() = runBlocking {
        val tool = FakeTool("echo") { ToolResult.Success("x".repeat(100)) }
        val subject = driver(tool, maxIdenticalRounds = 1)
        subject.onWaitingForTool("run", listOf(echo("c1")))

        subject.forget("run")

        assertEquals(0, subject.roundsFor("run"))
        assertEquals(0, subject.outputBytesFor("run"))
        // The same call is fresh again, which is correct for a genuinely new Run with a reused id.
        val again = subject.onWaitingForTool("run", listOf(echo("c1"))) as ToolRoundOutcome.Produced
        assertEquals(false, again.results.single().isError)
    }

    @Test
    fun `a duplicate call id set is ignored rather than double counted`() = runBlocking {
        val tool = FakeTool("echo")
        val subject = driver(tool)

        val calls = listOf(echo("c1"))
        subject.onWaitingForTool("run", calls)
        val repeat = subject.onWaitingForTool("run", calls)

        assertEquals(ToolRoundOutcome.Ignored, repeat)
        assertEquals(1, tool.executions)
        assertEquals(1, subject.roundsFor("run"))
    }
}
