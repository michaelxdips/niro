package com.niro.core.tools

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The driver exists because the engine republishes its overlay. If it were not idempotent, one tool
 * call would run twice and the provider would receive a duplicated round.
 */
class ToolRoundDriverTest {

    private fun driver(vararg tools: FakeTool): Pair<ToolRoundDriver, ToolRegistry> {
        val registry = ToolRegistry().apply { tools.forEach { register(it) } }
        val runner = ToolRoundRunner(
            registry,
            StaticToolAuthorization(tools.associate { it.name to ToolTier.READ_ONLY }),
            ToolExecutor(),
        )
        return ToolRoundDriver(runner) to registry
    }

    @Test
    fun `no calls produce nothing and consume no round`() = runBlocking {
        val (subject, _) = driver(FakeTool("a"))

        assertEquals(ToolRoundOutcome.Ignored, subject.onWaitingForTool("run-1", emptyList()))
        assertEquals(0, subject.roundsFor("run-1"))
    }

    @Test
    fun `the first round executes at index zero`() = runBlocking {
        val tool = FakeTool("a")
        val (subject, _) = driver(tool)

        val outcome = subject.onWaitingForTool("run-1", listOf(call("a")))

        assertTrue(outcome is ToolRoundOutcome.Produced)
        val produced = outcome as ToolRoundOutcome.Produced
        assertEquals(0, produced.roundIndex)
        assertEquals(1, produced.results.size)
        assertEquals(1, tool.executions)
    }

    @Test
    fun `a repeated call set is ignored instead of executed twice`() = runBlocking {
        val tool = FakeTool("a")
        val (subject, _) = driver(tool)
        val calls = listOf(call("a", callId = "c1"))

        val first = subject.onWaitingForTool("run-1", calls)
        val second = subject.onWaitingForTool("run-1", calls)

        assertTrue(first is ToolRoundOutcome.Produced)
        assertEquals(ToolRoundOutcome.Ignored, second)
        assertEquals("the tool must run exactly once", 1, tool.executions)
        assertEquals(1, subject.roundsFor("run-1"))
    }

    @Test
    fun `a genuinely new round is not mistaken for a repeat`() = runBlocking {
        val tool = FakeTool("a")
        val (subject, _) = driver(tool)

        subject.onWaitingForTool("run-1", listOf(call("a", callId = "c1")))
        val second = subject.onWaitingForTool("run-1", listOf(call("a", callId = "c2")))

        val produced = second as ToolRoundOutcome.Produced
        assertEquals(1, produced.roundIndex)
        assertEquals(2, tool.executions)
    }

    @Test
    fun `round counters are per run`() = runBlocking {
        val (subject, _) = driver(FakeTool("a"))

        subject.onWaitingForTool("run-1", listOf(call("a", callId = "c1")))
        val other = subject.onWaitingForTool("run-2", listOf(call("a", callId = "c1")))

        assertEquals(0, (other as ToolRoundOutcome.Produced).roundIndex)
        assertEquals(1, subject.roundsFor("run-1"))
        assertEquals(1, subject.roundsFor("run-2"))
    }

    @Test
    fun `forget drops the history of a settled run`() = runBlocking {
        val (subject, _) = driver(FakeTool("a"))
        val calls = listOf(call("a", callId = "c1"))

        subject.onWaitingForTool("run-1", calls)
        subject.forget("run-1")

        assertEquals(0, subject.roundsFor("run-1"))
        // The same signature is accepted again after the Run's bookkeeping is gone.
        assertTrue(subject.onWaitingForTool("run-1", calls) is ToolRoundOutcome.Produced)
    }

    @Test
    fun `gate refusals reach the caller as results, not as silence`() = runBlocking {
        val registry = ToolRegistry()
        val runner = ToolRoundRunner(registry, StaticToolAuthorization(), ToolExecutor())
        val subject = ToolRoundDriver(runner)

        val outcome = subject.onWaitingForTool("run-1", listOf(call("not_registered"))) as ToolRoundOutcome.Produced

        assertTrue(outcome.results.single().isError)
        assertTrue(outcome.results.single().output.contains("unknown tool"))
    }
}
