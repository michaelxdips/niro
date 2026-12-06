package com.niro.chat.viewmodel

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.tool.builtin.BuiltinTools
import com.niro.tool.builtin.DelegateTaskTool
import com.niro.tool.builtin.SubagentCall
import com.niro.tool.builtin.SubagentCard
import com.niro.tool.builtin.SubagentModel
import com.niro.tool.builtin.SubagentReply
import com.niro.tool.builtin.SubagentRuntime
import com.niro.tool.builtin.SubagentTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The observed `delegate_task` must be the builtin one plus reporting: identical arguments, identical
 * refusals, identical text handed back to the model. Anything else would mean the swap that makes the
 * card possible also changed what the agent sees.
 */
class ChatSubagentToolTest {

    private val task = "find where the cache is keyed"

    @Test
    fun `a completed subagent returns the same text as the builtin and publishes its card`() = runBlocking {
        var published: SubagentCard? = null
        val builtin = DelegateTaskTool(SubagentRuntime(FinalModel("the cache is keyed by run id"), ToolRegistry()))
        val observed = ObservedDelegateTaskTool(
            runtime = SubagentRuntime(FinalModel("the cache is keyed by run id"), ToolRegistry()),
            conversationId = { "c1" },
            onCard = { conversationId, card ->
                assertEquals("c1", conversationId)
                published = card
            },
        )
        val arguments = """{"task":"$task"}"""

        val expected = builtin.execute(arguments)
        val actual = observed.execute(arguments)

        assertEquals(expected, actual)
        assertNotNull(published)
        val card = published!!
        assertEquals("completed", card.status)
        assertEquals(task, card.title)
        assertEquals(1, card.stepsUsed)
        assertEquals(SubagentRuntime.DEFAULT_BUDGET_STEPS, card.budget)
        assertEquals("the cache is keyed by run id", card.answer)
    }

    @Test
    fun `an exhausted budget reports every step and the same failure as the builtin`() = runBlocking {
        var published: SubagentCard? = null
        val observed = ObservedDelegateTaskTool(
            runtime = SubagentRuntime(AlwaysCallsModel(), registryWithReadTool()),
            conversationId = { "c1" },
            onCard = { _, card -> published = card },
        )
        val builtin = DelegateTaskTool(SubagentRuntime(AlwaysCallsModel(), registryWithReadTool()))
        val arguments = """{"task":"$task"}"""

        val expected = builtin.execute(arguments)
        val actual = observed.execute(arguments)

        assertEquals(expected, actual)
        assertNotNull(published)
        val card = published!!
        assertEquals("budget_exhausted", card.status)
        assertEquals(SubagentRuntime.DEFAULT_BUDGET_STEPS, card.stepsUsed)
        assertEquals(SubagentRuntime.DEFAULT_BUDGET_STEPS, card.steps.size)
        assertTrue(card.steps.all { it.toolName == BuiltinTools.READ_FILE && !it.isError })
    }

    @Test
    fun `a failing subagent still gets a card`() = runBlocking {
        var published: SubagentCard? = null
        val observed = ObservedDelegateTaskTool(
            runtime = SubagentRuntime(ThrowingModel(), ToolRegistry()),
            conversationId = { "c1" },
            onCard = { _, card -> published = card },
        )

        val result = observed.execute("""{"task":"$task"}""")

        assertTrue(result is ToolResult.Failure)
        assertNotNull(published)
        assertEquals("failed", published!!.status)
    }

    @Test
    fun `a nested depth is refused before any card exists`() = runBlocking {
        var published: SubagentCard? = null
        val observed = ObservedDelegateTaskTool(
            runtime = SubagentRuntime(FinalModel("unused"), ToolRegistry()),
            conversationId = { "c1" },
            onCard = { _, card -> published = card },
        )

        val result = observed.execute("""{"task":"$task","depth":2}""")

        assertEquals(
            ToolResult.Failure("only a depth-1 subagent is allowed; depth=2 was refused"),
            result,
        )
        assertNull(published)
    }

    @Test
    fun `a blank task and a non-object argument list are refused with the builtin's words`() = runBlocking {
        val observed = ObservedDelegateTaskTool(
            runtime = SubagentRuntime(FinalModel("unused"), ToolRegistry()),
            conversationId = { "c1" },
            onCard = { _, _ -> },
        )

        assertEquals(ToolResult.Failure("missing required argument: task"), observed.execute("""{"task":"  "}"""))
        assertEquals(ToolResult.Failure("arguments are not a JSON object"), observed.execute("[]"))
    }

    private fun registryWithReadTool(): ToolRegistry = ToolRegistry().apply {
        register(object : ToolProvider {
            override val name: String = BuiltinTools.READ_FILE
            override val description: String = "test file reader"
            override fun parametersSchema(): String = """{"type":"object"}"""
            override suspend fun execute(argumentsJson: String): ToolResult = ToolResult.Success("ok")
        })
    }

    private class FinalModel(private val answer: String) : SubagentModel {
        override suspend fun respond(turn: SubagentTurn): SubagentReply = SubagentReply.Final(answer)
    }

    private class AlwaysCallsModel : SubagentModel {
        override suspend fun respond(turn: SubagentTurn): SubagentReply =
            SubagentReply.Actions(listOf(SubagentCall("call-${turn.step}", BuiltinTools.READ_FILE, "{}")))
    }

    private class ThrowingModel : SubagentModel {
        override suspend fun respond(turn: SubagentTurn): SubagentReply = throw IllegalStateException("boom")
    }
}
