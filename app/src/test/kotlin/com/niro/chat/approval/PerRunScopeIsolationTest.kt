package com.niro.chat.approval

import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.PendingApprovalGate
import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolGrant
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolRoundRunner
import com.niro.tool.builtin.FileEditTool
import com.niro.tool.builtin.FileReadJournal
import com.niro.tool.builtin.FileReadTool
import com.niro.tool.builtin.Sandbox
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PerRunScopeIsolationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `run A file_read does not authorize run B file_edit on the same file`() = runBlocking {
        val sandbox = Sandbox.under(tmp.root)
        File(sandbox.root, "shared.txt").writeText("hello world\n")

        val journal = FileReadJournal()
        val auth = DenyFirstAuthorization(
            grants = { listOf(ToolGrant("file_edit", PermissionScope.ALWAYS)) },
            mode = { AutonomyMode.SMART },
            unattended = setOf("file_read"),
        )
        val registry = ToolRegistry().apply {
            register(FileReadTool(sandbox = sandbox, journal = journal))
            register(FileEditTool(sandbox = sandbox, journal = journal))
        }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { false },
        )

        val readRes = runner.run(
            roundIndex = 0,
            calls = listOf(StreamEvent.ToolCallRequested("r-a", "file_read", """{"path":"shared.txt"}""")),
            scope = ToolExecutionScope(runId = "run-a", conversationId = "conv-a"),
        ).single()
        assertFalse(readRes.isError)

        val editFromB = runner.run(
            roundIndex = 0,
            calls = listOf(
                StreamEvent.ToolCallRequested(
                    "e-b",
                    "file_edit",
                    """{"path":"shared.txt","old_string":"hello","new_string":"hi"}""",
                ),
            ),
            scope = ToolExecutionScope(runId = "run-b", conversationId = "conv-b"),
        ).single()
        assertTrue("run-b never read shared.txt so edit must be refused", editFromB.isError)
        assertTrue(editFromB.output.contains("file_read first"))
        assertEquals("hello world\n", File(sandbox.root, "shared.txt").readText())

        // Clearing run-a leaves unrelated runs untouched and enforces re-read on run-a.
        journal.clearRun("run-a")
        val editFromAAfterClear = runner.run(
            roundIndex = 1,
            calls = listOf(
                StreamEvent.ToolCallRequested(
                    "e-a",
                    "file_edit",
                    """{"path":"shared.txt","old_string":"hello","new_string":"hi"}""",
                ),
            ),
            scope = ToolExecutionScope(runId = "run-a", conversationId = "conv-a"),
        ).single()
        assertTrue(editFromAAfterClear.isError)
    }

    @Test
    fun `cancelling run A cancels only run A approval while run B stays pending and can approve`() = runBlocking {
        val gate = PendingApprovalGate()
        val auth = DenyFirstAuthorization(mode = { AutonomyMode.ASK })
        val posted = mutableListOf<PendingApproval>()
        val cancelled = mutableListOf<String>()
        val coordinator = ToolApprovalCoordinator(
            gate = gate,
            authorizationProvider = { auth },
            postNotification = { posted += it },
            cancelNotification = { cancelled += it },
        )

        val runner = ToolRoundRunner(
            registry = ToolRegistry().apply {
                register(object : com.niro.core.contracts.ToolProvider {
                    override val name = "file_write"
                    override val description = "write"
                    override fun parametersSchema() = "{}"
                    override suspend fun execute(argumentsJson: String) =
                        com.niro.core.contracts.ToolResult.Success("ok")
                })
            },
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { call -> coordinator.awaitConfirmation(call) },
        )

        val jobA = async {
            runner.run(
                roundIndex = 0,
                calls = listOf(StreamEvent.ToolCallRequested("call-a", "file_write", """{"path":"a.txt"}""")),
                scope = ToolExecutionScope(runId = "run-a", conversationId = "conv-a"),
            ).single()
        }
        val jobB = async {
            runner.run(
                roundIndex = 0,
                calls = listOf(StreamEvent.ToolCallRequested("call-b", "file_write", """{"path":"b.txt"}""")),
                scope = ToolExecutionScope(runId = "run-b", conversationId = "conv-b"),
            ).single()
        }

        repeat(40) {
            if (posted.size >= 2) return@repeat
            delay(10)
        }
        assertEquals(2, posted.size)

        coordinator.cancelRun("run-a")
        val resA = jobA.await()
        assertTrue("stopping run-a must refuse call-a", resA.isError)
        assertEquals(setOf("call-a"), cancelled.toSet())
        assertTrue("run-b confirmation must remain active", gate.isPending("call-b"))

        // Active pending confirmation switches to call-b and succeeds when approved once.
        assertEquals("call-b", coordinator.pending.value?.callId)
        coordinator.approveOnce()
        val resB = jobB.await()
        assertFalse("run-b must succeed after approveOnce", resB.isError)
    }
}
