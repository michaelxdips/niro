package com.niro.core.tools

import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerRunAuthorizationAndLaneTest {

    @Test
    fun `two concurrent runs honor per-conversation grants independent of active UI chat`() = runBlocking {
        val grants = mutableListOf(
            ToolGrant(tool = "file_write", scope = PermissionScope.CONVERSATION, conversationId = "conv-a"),
        )
        // UI switched away to conv-b, yet auth receives explicit run scope per call.
        var activeUiConversation = "conv-b"
        val auth = DenyFirstAuthorization(
            grants = { grants.toList() },
            mode = { AutonomyMode.ASK },
            conversationId = { activeUiConversation },
        )

        val executionsA = AtomicInteger(0)
        val executionsB = AtomicInteger(0)
        val registryA = ToolRegistry().apply {
            register(object : ToolProvider {
                override val name: String = "file_write"
                override val description: String = "write"
                override val effect: ToolEffect = ToolEffect.MUTATING
                override fun parametersSchema(): String = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    executionsA.incrementAndGet()
                    return ToolResult.Success("ok-a")
                }
            })
        }
        val registryB = ToolRegistry().apply {
            register(object : ToolProvider {
                override val name: String = "file_write"
                override val description: String = "write"
                override val effect: ToolEffect = ToolEffect.MUTATING
                override fun parametersSchema(): String = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    executionsB.incrementAndGet()
                    return ToolResult.Success("ok-b")
                }
            })
        }

        val runnerA = ToolRoundRunner(
            registry = registryA,
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { false },
        )
        val runnerB = ToolRoundRunner(
            registry = registryB,
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { false },
        )

        val resA = async {
            runnerA.run(
                roundIndex = 0,
                calls = listOf(StreamEvent.ToolCallRequested("call-a", "file_write", """{"path":"a.txt","content":"hi"}""")),
                scope = ToolExecutionScope(runId = "run-a", conversationId = "conv-a"),
            )
        }
        val resB = async {
            runnerB.run(
                roundIndex = 0,
                calls = listOf(StreamEvent.ToolCallRequested("call-b", "file_write", """{"path":"b.txt","content":"hi"}""")),
                scope = ToolExecutionScope(runId = "run-b", conversationId = "conv-b"),
            )
        }

        val outA = resA.await().single()
        val outB = resB.await().single()
        assertFalse("conv-a should use its own conversation grant even while UI shows conv-b", outA.isError)
        assertTrue("conv-b has no grant and default confirm denies", outB.isError)
        assertEquals(1, executionsA.get())
        assertEquals(0, executionsB.get())

        // Revoking grant takes effect on the next call in conv-a.
        grants.clear()
        val afterRevoke = runnerA.run(
            roundIndex = 1,
            calls = listOf(StreamEvent.ToolCallRequested("call-a2", "file_write", """{"path":"a.txt","content":"hi2"}""")),
            scope = ToolExecutionScope(runId = "run-a", conversationId = "conv-a"),
        ).single()
        assertTrue("revoked grant must force confirmation/refusal on next call", afterRevoke.isError)
        assertEquals(1, executionsA.get())
    }

    @Test
    fun `auto-allowed mutating tool runs sequentially after read lane and never overlaps in parallel`() = runBlocking {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val mutatingRanWhileReadBlocked = AtomicInteger(0)
        val events = mutableListOf<String>()

        val auth = DenyFirstAuthorization(
            mode = { AutonomyMode.SMART },
            unattended = setOf("file_read"),
        )
        val registry = ToolRegistry().apply {
            register(object : ToolProvider {
                override val name: String = "file_read"
                override val description: String = "read"
                override val effect: ToolEffect = ToolEffect.READ_ONLY
                override fun parametersSchema(): String = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    events += "read-start"
                    readEntered.complete(Unit)
                    releaseRead.await()
                    events += "read-end"
                    return ToolResult.Success("read-ok")
                }
            })
            register(object : ToolProvider {
                override val name: String = "file_write"
                override val description: String = "write"
                override val effect: ToolEffect = ToolEffect.MUTATING
                override fun parametersSchema(): String = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    if (!releaseRead.isCompleted) {
                        mutatingRanWhileReadBlocked.incrementAndGet()
                    }
                    events += "write"
                    return ToolResult.Success("write-ok")
                }
            })
        }

        val runner = ToolRoundRunner(
            registry = registry,
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { false },
        )

        val roundJob = async(Dispatchers.Default) {
            runner.run(
                roundIndex = 0,
                calls = listOf(
                    StreamEvent.ToolCallRequested("c1", "file_read", """{"path":"x.txt"}"""),
                    StreamEvent.ToolCallRequested("c2", "file_write", """{"path":"x.txt","content":"y"}"""),
                ),
                scope = ToolExecutionScope(runId = "run-lane", conversationId = "conv-lane"),
            )
        }

        readEntered.await()
        delay(80)
        assertEquals(
            "auto-allowed mutating tool must wait or stay strictly isolated from the parallel read lane",
            0,
            mutatingRanWhileReadBlocked.get(),
        )
        releaseRead.complete(Unit)
        val results = roundJob.await()
        assertEquals(2, results.size)
        assertFalse(results[0].isError)
        assertFalse(results[1].isError)
        assertTrue(events.contains("write"))
    }
}
