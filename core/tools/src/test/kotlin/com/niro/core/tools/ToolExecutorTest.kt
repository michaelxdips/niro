package com.niro.core.tools

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The executor is the only place a tool's failure becomes data. If any of these leaked as an
 * exception, one badly written tool would take the whole Run down with it.
 */
class ToolExecutorTest {

    @Test
    fun `a throwing tool becomes a failed result, not an exception`() = runBlocking {
        val executor = ToolExecutor()
        val tool = FakeTool("boom") { error("kaboom") }

        val result = executor.execute(tool, call("boom"))

        assertTrue(result.isError)
        assertTrue(result.output.contains("kaboom"))
        assertEquals("call-1", result.callId)
        assertEquals("boom", result.toolName)
    }

    @Test
    fun `a tool that outlives the timeout becomes a failed result`() = runBlocking {
        val executor = ToolExecutor(timeoutMs = 50)
        val tool = FakeTool("slow") {
            delay(5_000)
            ToolResult.Success("never")
        }

        val result = executor.execute(tool, call("slow"))

        assertTrue(result.isError)
        assertTrue(result.output.contains("timed out"))
    }

    @Test
    fun `a denied result is reported as an error with the policy message`() = runBlocking {
        val executor = ToolExecutor()
        val tool = FakeTool("denied") { ToolResult.Denied }

        val result = executor.execute(tool, call("denied"))

        assertTrue(result.isError)
        assertEquals(ToolExecutor.DENIED_OUTPUT, result.output)
    }

    @Test
    fun `oversized output is clamped and says by how much`() = runBlocking {
        val executor = ToolExecutor(maxOutputBytes = 16)
        val tool = FakeTool("big") { ToolResult.Success("a".repeat(100)) }

        val result = executor.execute(tool, call("big"))

        assertFalse(result.isError)
        assertTrue(result.output.startsWith("a".repeat(16)))
        assertTrue(result.output.contains("[truncated 84 bytes]"))
    }

    @Test
    fun `clamping never splits a multi-byte character`() = runBlocking {
        // Each 'é' is two UTF-8 bytes, so a naive byte cut lands mid-sequence and decodes to U+FFFD.
        val executor = ToolExecutor(maxOutputBytes = 17)
        val tool = FakeTool("utf8") { ToolResult.Success("é".repeat(100)) }

        val result = executor.execute(tool, call("utf8"))

        assertFalse("truncation produced a replacement character", result.output.contains('\uFFFD'))
        assertTrue(result.output.startsWith("é".repeat(8)))
    }

    @Test
    fun `output within the limit is returned untouched`() = runBlocking {
        val executor = ToolExecutor(maxOutputBytes = 16)
        val tool = FakeTool("small") { ToolResult.Success("hello") }

        assertEquals("hello", executor.execute(tool, call("small")).output)
    }
}
