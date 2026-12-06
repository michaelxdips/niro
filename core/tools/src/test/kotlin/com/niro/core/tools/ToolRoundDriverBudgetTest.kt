package com.niro.core.tools

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The turn budget is the outer loop gate and must stop the round before any tool runs. */
class ToolRoundDriverBudgetTest {

    private fun driver(
        tool: FakeTool,
        budget: IterationBudget?,
    ): ToolRoundDriver {
        val runner = ToolRoundRunner(
            ToolRegistry().apply { register(tool) },
            StaticToolAuthorization(mapOf(tool.name to ToolTier.READ_ONLY)),
            ToolExecutor(),
        )
        return ToolRoundDriver(runner, budgetFor = { budget })
    }

    @Test
    fun `a spent budget refuses the round without executing anything`() = runBlocking {
        val tool = FakeTool("web_search") { ToolResult.Success("should not run") }
        val budget = IterationBudget(1)
        assertTrue(budget.tryConsume())

        val outcome = driver(tool, budget).onWaitingForTool("run-1", listOf(call("web_search")))

        val produced = outcome as ToolRoundOutcome.Produced
        assertEquals(1, produced.results.size)
        assertTrue(produced.results.single().isError)
        assertEquals(ToolRoundDriver.BUDGET_EXHAUSTED_OUTPUT, produced.results.single().output)
        assertEquals("exhaustion must be checked before execution", 0, tool.executions)
    }

    @Test
    fun `an unexhausted budget runs the round normally`() = runBlocking {
        val tool = FakeTool("web_search") { ToolResult.Success("results") }

        val outcome = driver(tool, IterationBudget()).onWaitingForTool("run-1", listOf(call("web_search")))

        assertEquals("results", (outcome as ToolRoundOutcome.Produced).results.single().output)
        assertEquals(1, tool.executions)
    }

    @Test
    fun `a driver without a shared budget keeps its old behaviour`() = runBlocking {
        val tool = FakeTool("web_search") { ToolResult.Success("results") }
        val runner = ToolRoundRunner(
            ToolRegistry().apply { register(tool) },
            StaticToolAuthorization(mapOf("web_search" to ToolTier.READ_ONLY)),
            ToolExecutor(),
        )

        val outcome = ToolRoundDriver(runner).onWaitingForTool("run-1", listOf(call("web_search")))

        assertEquals("results", (outcome as ToolRoundOutcome.Produced).results.single().output)
    }
}
