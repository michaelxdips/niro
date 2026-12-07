package com.niro.chat.approval

import com.niro.chat.data.ToolPermissionStore
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ApprovalResolution
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.PendingApprovalGate
import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolRoundRunner
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Production-boundary regression tests for the `Allow once` approval path.
 *
 * Exercises [ToolApprovalCoordinator] (the exact production state/callback owner behind
 * `ChatViewModel.approveToolCall`, `denyToolCall`, and `stop`) together with
 * [LockscreenApprovalReceiver.dispatchAction], [ToolRoundRunner], [DenyFirstAuthorization], and
 * [ToolPermissionStore] backed by real storage.
 */
class AllowOnceRegressionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class CountingTool(override val name: String) : ToolProvider {
        val executions = AtomicInteger(0)
        override val description: String = "test tool $name"
        override fun parametersSchema(): String = """{"type":"object","properties":{"path":{"type":"string"}}}"""
        override suspend fun execute(argumentsJson: String): ToolResult {
            val count = executions.incrementAndGet()
            return ToolResult.Success("executed #$count")
        }
    }

    private fun fixture(
        storeFile: File = File(tmp.root, "tool-permissions.json"),
        confirmTimeoutMs: Long = ToolRoundRunner.DEFAULT_CONFIRM_TIMEOUT_MS,
        mode: AutonomyMode = AutonomyMode.ASK,
        activeConversationId: () -> String? = { "conv-a" },
    ): TestFixture {
        val store = ToolPermissionStore(storeFile)
        val auth = DenyFirstAuthorization(
            grants = { store.grants() },
            mode = { mode },
            conversationId = activeConversationId,
        )
        val gate = PendingApprovalGate()
        val posted = CopyOnWriteArrayList<PendingApproval>()
        val cancelled = CopyOnWriteArrayList<String>()
        val refused = CopyOnWriteArrayList<Pair<String, String>>()
        val coordinator = ToolApprovalCoordinator(
            gate = gate,
            authorizationProvider = { auth },
            postNotification = { posted += it },
            cancelNotification = { cancelled += it },
        )
        val writeTool = CountingTool("file_write")
        val readTool = CountingTool("file_read")
        val sshTool = CountingTool("ssh_exec")
        val registry = ToolRegistry().apply {
            register(writeTool)
            register(readTool)
            register(sshTool)
        }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = auth,
            executor = ToolExecutor(),
            confirmTimeoutMs = confirmTimeoutMs,
            confirm = { call -> coordinator.awaitConfirmation(call) },
        )
        return TestFixture(
            storeFile = storeFile,
            store = store,
            gate = gate,
            coordinator = coordinator,
            runner = runner,
            writeTool = writeTool,
            readTool = readTool,
            sshTool = sshTool,
            posted = posted,
            cancelled = cancelled,
            refused = refused,
        )
    }

    private data class TestFixture(
        val storeFile: File,
        val store: ToolPermissionStore,
        val gate: PendingApprovalGate,
        val coordinator: ToolApprovalCoordinator,
        val runner: ToolRoundRunner,
        val writeTool: CountingTool,
        val readTool: CountingTool,
        val sshTool: CountingTool,
        val posted: MutableList<PendingApproval>,
        val cancelled: MutableList<String>,
        val refused: MutableList<Pair<String, String>>,
    ) {
        fun dispatchNotification(action: String, callId: String): ApprovalResolution? =
            LockscreenApprovalReceiver.dispatchAction(
                action = action,
                callId = callId,
                gate = gate,
                onCancel = { cancelled += it },
                onRefused = { id, reason -> refused += id to reason },
            )
    }

    @Test
    fun `dialog allow once executes once without saving an ALWAYS grant and next call asks again`() = runBlocking {
        val fx = fixture()

        val firstJob = async(Dispatchers.Default) {
            fx.runner.run(0, listOf(StreamEvent.ToolCallRequested("call-1", "file_write", """{"path":"a.txt"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "call-1" }

        assertEquals(ApprovalResolution.Approved, fx.coordinator.approveOnce())
        val firstResults = firstJob.await()

        assertFalse(firstResults.single().isError)
        assertEquals(1, fx.writeTool.executions.get())
        assertNull(fx.coordinator.pending.value)
        assertTrue("dialog Allow once must not record any grant", fx.store.grants().isEmpty())
        assertFalse(fx.store.isAllowed("file_write"))
        assertFalse(ToolPermissionStore(fx.storeFile).isAllowed("file_write"))
        assertTrue(fx.cancelled.contains("call-1"))

        val secondJob = async(Dispatchers.Default) {
            fx.runner.run(1, listOf(StreamEvent.ToolCallRequested("call-2", "file_write", """{"path":"b.txt"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "call-2" }
        assertNotNull("second call must prompt again", fx.coordinator.pending.value)

        assertEquals(ApprovalResolution.Denied, fx.coordinator.deny())
        val secondResults = secondJob.await()
        assertTrue(secondResults.single().isError)
        assertEquals(1, fx.writeTool.executions.get())
        assertTrue(fx.store.grants().isEmpty())
    }

    @Test
    fun `notification allow once executes once without saving an ALWAYS grant and next call asks again`() = runBlocking {
        val fx = fixture()

        val firstJob = async(Dispatchers.Default) {
            fx.runner.run(0, listOf(StreamEvent.ToolCallRequested("call-notif-1", "file_write", """{"path":"a.txt"}""")))
        }
        awaitUntil { fx.posted.any { it.callId == "call-notif-1" } }

        val resolution = fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_ALLOW_ONCE, "call-notif-1")
        assertEquals(ApprovalResolution.Approved, resolution)
        val firstResults = firstJob.await()

        assertFalse(firstResults.single().isError)
        assertEquals(1, fx.writeTool.executions.get())
        assertNull(fx.coordinator.pending.value)
        assertTrue("notification Allow once must not record any grant", fx.store.grants().isEmpty())
        assertFalse(fx.store.isAllowed("file_write"))
        assertTrue(fx.cancelled.contains("call-notif-1"))

        val secondJob = async(Dispatchers.Default) {
            fx.runner.run(1, listOf(StreamEvent.ToolCallRequested("call-notif-2", "file_write", """{"path":"b.txt"}""")))
        }
        awaitUntil { fx.posted.any { it.callId == "call-notif-2" } }
        assertEquals(ApprovalResolution.Denied, fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_DENY, "call-notif-2"))
        val secondResults = secondJob.await()

        assertTrue(secondResults.single().isError)
        assertEquals(1, fx.writeTool.executions.get())
        assertTrue(fx.store.grants().isEmpty())
    }

    @Test
    fun `dialog and notification racing on the same call yield exactly one winner and zero grants`() = runBlocking {
        val fx = fixture()

        val toolJob = async(Dispatchers.Default) {
            fx.runner.run(0, listOf(StreamEvent.ToolCallRequested("call-race", "file_write", """{"path":"race.txt"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "call-race" && fx.posted.any { it.callId == "call-race" } }

        val barrier = CompletableDeferred<Unit>()
        val dialogAttempt = async(Dispatchers.Default) {
            barrier.await()
            fx.coordinator.approveOnce()
        }
        val notifAttempt = async(Dispatchers.Default) {
            barrier.await()
            fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_ALLOW_ONCE, "call-race")
        }
        barrier.complete(Unit)

        val outcomes = awaitAll(dialogAttempt, notifAttempt)
        val approvedCount = outcomes.count { it == ApprovalResolution.Approved }
        val nothingCount = outcomes.count { it == ApprovalResolution.NothingPending }
        assertEquals("exactly one channel must win the shared gate", 1, approvedCount)
        assertEquals("the losing channel must observe NothingPending", 1, nothingCount)

        val results = toolJob.await()
        assertFalse(results.single().isError)
        assertEquals(1, fx.writeTool.executions.get())
        assertTrue(fx.store.grants().isEmpty())
        assertNull(fx.coordinator.pending.value)
    }

    @Test
    fun `notification deny refuses call without recording a grant`() = runBlocking {
        val fx = fixture()
        val toolJob = async(Dispatchers.Default) {
            fx.runner.run(0, listOf(StreamEvent.ToolCallRequested("call-deny", "file_write", """{"path":"x.txt"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "call-deny" }

        val resolution = fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_DENY, "call-deny")
        assertEquals(ApprovalResolution.Denied, resolution)
        val results = toolJob.await()

        assertTrue(results.single().isError)
        assertEquals(0, fx.writeTool.executions.get())
        assertTrue(fx.store.grants().isEmpty())
        assertNull(fx.coordinator.pending.value)
    }

    @Test
    fun `approval timeout refuses call, clears dialog and notification, and leaves no grant`() = runBlocking {
        val fx = fixture(confirmTimeoutMs = 60L)
        val results = fx.runner.run(
            0,
            listOf(StreamEvent.ToolCallRequested("call-timeout", "file_write", """{"path":"slow.txt"}""")),
        )

        assertTrue(results.single().isError)
        assertEquals(0, fx.writeTool.executions.get())
        assertNull(fx.coordinator.pending.value)
        assertFalse(fx.gate.isPending("call-timeout"))
        assertTrue(fx.cancelled.contains("call-timeout"))
        assertTrue(fx.store.grants().isEmpty())
        assertEquals(ApprovalResolution.NothingPending, fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_ALLOW_ONCE, "call-timeout"))
    }

    @Test
    fun `stop cancels pending approval cleanly with zero execution and zero saved grant`() = runBlocking {
        val fx = fixture()
        val toolJob = async(Dispatchers.Default) {
            fx.runner.run(0, listOf(StreamEvent.ToolCallRequested("call-stop", "file_write", """{"path":"stop.txt"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "call-stop" }

        fx.coordinator.cancelPending()
        val results = toolJob.await()

        assertTrue(results.single().isError)
        assertEquals(0, fx.writeTool.executions.get())
        assertNull(fx.coordinator.pending.value)
        assertFalse(fx.gate.isPending("call-stop"))
        assertTrue(fx.cancelled.contains("call-stop"))
        assertTrue(fx.store.grants().isEmpty())
        assertEquals(ApprovalResolution.NothingPending, fx.dispatchNotification(LockscreenApprovalReceiver.ACTION_ALLOW_ONCE, "call-stop"))
    }

    @Test
    fun `intentional read grants still function according to scope while allow once never promotes`() = runBlocking {
        var currentConversation = "conv-a"
        val fx = fixture(activeConversationId = { currentConversation })

        // Intentional conversation read grant in conv-a works without prompting.
        fx.store.grant("file_read", PermissionScope.CONVERSATION, conversationId = "conv-a")
        val convAResults = fx.runner.run(
            0,
            listOf(StreamEvent.ToolCallRequested("read-a", "file_read", """{"path":"readme.md"}""")),
        )
        assertFalse(convAResults.single().isError)
        assertEquals(1, fx.readTool.executions.get())
        assertTrue("conv-a grant must not open confirmation UI", fx.posted.isEmpty())

        // In conv-b, the conv-a read grant must not apply; Allow once runs once and still leaves conv-b ungranted.
        currentConversation = "conv-b"
        val convBJob1 = async(Dispatchers.Default) {
            fx.runner.run(1, listOf(StreamEvent.ToolCallRequested("read-b-1", "file_read", """{"path":"readme.md"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "read-b-1" }
        assertEquals(ApprovalResolution.Approved, fx.coordinator.approveOnce())
        assertFalse(convBJob1.await().single().isError)
        assertEquals(2, fx.readTool.executions.get())
        assertFalse("Allow once in conv-b must not persist a grant for conv-b", fx.store.isAllowed("file_read", "conv-b"))
        assertFalse(fx.store.isAllowed("file_read"))

        val convBJob2 = async(Dispatchers.Default) {
            fx.runner.run(2, listOf(StreamEvent.ToolCallRequested("read-b-2", "file_read", """{"path":"readme.md"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "read-b-2" }
        assertEquals(ApprovalResolution.Denied, fx.coordinator.deny())
        assertTrue(convBJob2.await().single().isError)

        // Intentional ALWAYS read grant allows file_read across conversations, while file_write still prompts.
        fx.store.grant("file_read", PermissionScope.ALWAYS)
        val alwaysReadResults = fx.runner.run(
            3,
            listOf(StreamEvent.ToolCallRequested("read-b-3", "file_read", """{"path":"readme.md"}""")),
        )
        assertFalse(alwaysReadResults.single().isError)
        assertEquals(3, fx.readTool.executions.get())
        assertFalse(fx.store.isAllowed("file_write"))

        // Even if a legacy grant exists for an always-confirm tool, removing the bypass means it still confirms.
        fx.store.allow("ssh_exec")
        val sshJob = async(Dispatchers.Default) {
            fx.runner.run(4, listOf(StreamEvent.ToolCallRequested("ssh-1", "ssh_exec", """{"command":"ls"}""")))
        }
        awaitUntil { fx.coordinator.pending.value?.callId == "ssh-1" }
        assertEquals(ApprovalResolution.Denied, fx.coordinator.deny())
        assertTrue(sshJob.await().single().isError)
        assertEquals(0, fx.sshTool.executions.get())
    }

    private suspend fun awaitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                error("Timed out waiting for condition within ${timeoutMs}ms")
            }
            delay(10)
        }
    }
}
