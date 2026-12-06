package com.niro.core.tools

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gate behaviour. The two properties that matter: a tool nobody approved never runs, and one Run
 * cannot loop tools forever.
 */
class ToolRoundRunnerTest {

    private fun registryOf(vararg tools: FakeTool): ToolRegistry =
        ToolRegistry().apply { tools.forEach { register(it) } }

    @Test
    fun `an unknown tool is refused without touching anything`() = runBlocking {
        val runner = ToolRoundRunner(registryOf(), StaticToolAuthorization(), ToolExecutor())

        val results = runner.run(0, listOf(call("delete_everything")))

        assertEquals(1, results.size)
        assertTrue(results.single().isError)
        assertTrue(results.single().output.contains("unknown tool"))
    }

    @Test
    fun `a denied tier never executes the tool`() = runBlocking {
        val tool = FakeTool("shell_exec")
        val runner = ToolRoundRunner(
            registryOf(tool),
            StaticToolAuthorization(mapOf("shell_exec" to ToolTier.DENIED)),
            ToolExecutor(),
        )

        val results = runner.run(0, listOf(call("shell_exec")))

        assertTrue(results.single().isError)
        assertEquals(ToolExecutor.DENIED_OUTPUT, results.single().output)
        assertEquals("the denied tool must not run", 0, tool.executions)
    }

    @Test
    fun `a confirm-tier tool fails closed when nothing can ask the user`() = runBlocking {
        val tool = FakeTool("write_file")
        val runner = ToolRoundRunner(
            registryOf(tool),
            StaticToolAuthorization(mapOf("write_file" to ToolTier.CONFIRM)),
            ToolExecutor(),
        )

        val results = runner.run(0, listOf(call("write_file")))

        assertTrue(results.single().isError)
        assertTrue(results.single().output.contains("confirmation not granted"))
        assertEquals("unapproved tool must not run", 0, tool.executions)
    }

    @Test
    fun `a confirm-tier tool runs once the user approves`() = runBlocking {
        val tool = FakeTool("write_file") { ToolResult.Success("written") }
        val runner = ToolRoundRunner(
            registryOf(tool),
            StaticToolAuthorization(mapOf("write_file" to ToolTier.CONFIRM)),
            ToolExecutor(),
            confirm = { true },
        )

        val results = runner.run(0, listOf(call("write_file")))

        assertFalse(results.single().isError)
        assertEquals("written", results.single().output)
        assertEquals(1, tool.executions)
    }

    @Test
    fun `a read-only tool runs without confirmation`() = runBlocking {
        val tool = FakeTool("list_files") { ToolResult.Success("a.txt") }
        val runner = ToolRoundRunner(
            registryOf(tool),
            StaticToolAuthorization(mapOf("list_files" to ToolTier.READ_ONLY)),
            ToolExecutor(),
            confirm = { error("read-only tools must not ask") },
        )

        val results = runner.run(0, listOf(call("list_files")))

        assertEquals("a.txt", results.single().output)
        assertEquals(1, tool.executions)
    }

    @Test
    fun `the round budget stops a runaway loop`() = runBlocking {
        val tool = FakeTool("noop")
        val runner = ToolRoundRunner(
            registryOf(tool),
            StaticToolAuthorization(mapOf("noop" to ToolTier.READ_ONLY)),
            ToolExecutor(),
            maxRounds = 2,
        )

        assertFalse(runner.run(1, listOf(call("noop"))).single().isError)

        val exhausted = runner.run(2, listOf(call("noop")))

        assertTrue(exhausted.single().isError)
        assertTrue(exhausted.single().output.contains("budget exhausted"))
        assertEquals("budget must be checked before execution", 1, tool.executions)
    }

    @Test
    fun `every requested call gets exactly one result, in order`() = runBlocking {
        val registry = registryOf(FakeTool("a"), FakeTool("b"), FakeTool("c"))
        val runner = ToolRoundRunner(
            registry,
            StaticToolAuthorization(mapOf("a" to ToolTier.READ_ONLY, "b" to ToolTier.READ_ONLY, "c" to ToolTier.READ_ONLY)),
            ToolExecutor(),
        )

        val results = runner.run(
            0,
            listOf(call("a", callId = "1"), call("b", callId = "2"), call("c", callId = "3")),
        )

        assertEquals(listOf("1", "2", "3"), results.map { it.callId })
        assertEquals(listOf("a", "b", "c"), results.map { it.toolName })
    }

    @Test
    fun `no calls means no results, so a caller cannot resume an empty round`() = runBlocking {
        val runner = ToolRoundRunner(registryOf(), StaticToolAuthorization(), ToolExecutor())

        assertEquals(emptyList<Any>(), runner.run(0, emptyList()))
    }
}
