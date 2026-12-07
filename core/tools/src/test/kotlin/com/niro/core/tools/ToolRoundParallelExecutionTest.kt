package com.niro.core.tools

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The read lane must overlap, the mutation lane must not, and neither may reorder the transcript.
 */
class ToolRoundParallelExecutionTest {

    private fun registryOf(vararg tools: FakeTool): ToolRegistry =
        ToolRegistry().apply { tools.forEach { register(it) } }

    @Test
    fun `read only calls run in parallel but keep call order`() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        fun readTool(name: String, delayMs: Long) = FakeTool(name, effect = ToolEffect.READ_ONLY) {
            val now = active.incrementAndGet()
            peak.accumulateAndGet(now) { left, right -> maxOf(left, right) }
            try {
                delay(delayMs)
                ToolResult.Success("$name done")
            } finally {
                active.decrementAndGet()
            }
        }
        val slow = readTool("slow_read", 150)
        val fast = readTool("fast_read", 10)
        val runner = ToolRoundRunner(
            registryOf(slow, fast),
            StaticToolAuthorization(mapOf("slow_read" to ToolTier.READ_ONLY, "fast_read" to ToolTier.READ_ONLY)),
            ToolExecutor(),
            confirm = { error("read-only tools must not ask") },
        )

        val results = runner.run(
            0,
            listOf(call("slow_read", callId = "1"), call("fast_read", callId = "2")),
        )

        assertTrue("read-only calls must overlap, peak concurrency was ${peak.get()}", peak.get() > 1)
        assertEquals("results keep the model's call order", listOf("1", "2"), results.map { it.callId })
        assertEquals(listOf("slow_read done", "fast_read done"), results.map { it.output })
    }

    @Test
    fun `mutating calls stay strictly sequential`() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val started = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun writeTool(name: String) = FakeTool(name) {
            started += name
            val now = active.incrementAndGet()
            peak.accumulateAndGet(now) { left, right -> maxOf(left, right) }
            try {
                delay(40)
                ToolResult.Success("$name written")
            } finally {
                active.decrementAndGet()
            }
        }
        val first = writeTool("write_a")
        val second = writeTool("write_b")
        val runner = ToolRoundRunner(
            registryOf(first, second),
            StaticToolAuthorization(mapOf("write_a" to ToolTier.CONFIRM, "write_b" to ToolTier.CONFIRM)),
            ToolExecutor(),
            confirm = { true },
        )

        val results = runner.run(
            0,
            listOf(call("write_a", callId = "1"), call("write_b", callId = "2")),
        )

        assertEquals("a mutation may never overlap another, peak was ${peak.get()}", 1, peak.get())
        assertEquals(listOf("write_a", "write_b"), started)
        assertEquals(listOf("1", "2"), results.map { it.callId })
    }

    @Test
    fun `a mixed round still returns one result per call in order`() = runBlocking {
        val reader = FakeTool("read") { ToolResult.Success("read ok") }
        val writer = FakeTool("write") { ToolResult.Success("write ok") }
        val denied = FakeTool("shell") { error("must never execute") }
        val runner = ToolRoundRunner(
            registryOf(reader, writer, denied),
            StaticToolAuthorization(
                mapOf(
                    "read" to ToolTier.READ_ONLY,
                    "write" to ToolTier.CONFIRM,
                    "shell" to ToolTier.DENIED,
                ),
            ),
            ToolExecutor(),
            confirm = { true },
        )

        val results = runner.run(
            0,
            listOf(call("read", callId = "1"), call("write", callId = "2"), call("shell", callId = "3")),
        )

        assertEquals(listOf("1", "2", "3"), results.map { it.callId })
        assertEquals(listOf(false, false, true), results.map { it.isError })
        assertEquals(ToolExecutor.DENIED_OUTPUT, results[2].output)
        assertEquals(0, denied.executions)
    }
}
