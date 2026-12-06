package com.niro.chat.approval

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.chat.MainActivity
import com.niro.chat.NiroApplication
import com.niro.chat.R
import com.niro.chat.data.ToolPermissionStore
import com.niro.chat.viewmodel.ChatViewModel
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ApprovalResolution
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.LockscreenApprovals
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolRoundRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator instrumentation tests proving `Allow once` across:
 * 1) Real [MainActivity] + rendered Compose [ToolConfirmDialog] + [ChatViewModel.approveToolCall],
 * 2) Real Android [LockscreenApprovalReceiver.onReceive] broadcast delivery via [LockscreenApprovals.gate],
 * 3) Zero persistent grants written and subsequent calls prompting again.
 */
@RunWith(AndroidJUnit4::class)
class AllowOnceApprovalDeviceTest {

    private val testToolName = "allow_once_device_probe_tool"
    private lateinit var storeFile: File
    private lateinit var store: ToolPermissionStore

    private class CountingTool(override val name: String) : ToolProvider {
        val executions = AtomicInteger(0)
        override val description: String = "device test tool $name"
        override fun parametersSchema(): String = """{"type":"object","properties":{"path":{"type":"string"}}}"""
        override suspend fun execute(argumentsJson: String): ToolResult =
            ToolResult.Success("executed #${executions.incrementAndGet()}")
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        storeFile = File(context.cacheDir, "allow_once_device_test_perms.json").apply { delete() }
        store = ToolPermissionStore(storeFile)
        (context.applicationContext as? NiroApplication)?.container?.toolPermissions?.revoke(testToolName)
    }

    @After
    fun tearDown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        (context.applicationContext as? NiroApplication)?.container?.toolPermissions?.revoke(testToolName)
        LockscreenApprovals.gate.pending().forEach { LockscreenApprovals.gate.cancel(it.callId) }
        storeFile.delete()
    }

    @Test
    fun mainActivityDialogAllowOnceApprovesOnceAndPromptsAgainWithoutSavingGrant() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            val vmRef = AtomicReference<ChatViewModel>()
            val appRef = AtomicReference<NiroApplication>()
            scenario.onActivity { activity ->
                vmRef.set(ViewModelProvider(activity)[ChatViewModel::class.java])
                appRef.set(activity.application as NiroApplication)
            }
            val viewModel = vmRef.get()
            val container = appRef.get().container
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val allowOnceLabel = context.getString(R.string.niro_approval_allow_once)
            val scopeOncePrefix = context.getString(R.string.niro_tool_confirm_scope_once, testToolName).take(24)

            val probeTool = CountingTool(testToolName)
            val registry = ToolRegistry().apply { register(probeTool) }
            val runner = ToolRoundRunner(
                registry = registry,
                authorization = container.toolAuthorization,
                executor = ToolExecutor(),
                confirm = { call -> viewModel.toolApprovals.awaitConfirmation(call) },
            )

            // Absolute-looking path ensures CONFIRM even if device test mode is TRUST_WORKSPACE.
            val args = """{"path":"/outside/allow_once_probe.txt"}"""
            val firstJob = async(Dispatchers.Default) {
                runner.run(0, listOf(StreamEvent.ToolCallRequested("dev-ui-1", testToolName, args)))
            }

            // Wait for real Compose ToolConfirmDialog to render in Accessibility hierarchy.
            val allowNode = awaitAccessibilityNode(timeoutMs = 8_000L) { node ->
                node.text?.toString() == allowOnceLabel || node.contentDescription?.toString() == allowOnceLabel
            }
            assertNotNull("Expected Allow once button on rendered ToolConfirmDialog", allowNode)
            val scopeNode = findAccessibilityNode { node ->
                node.text?.toString()?.startsWith(scopeOncePrefix) == true
            }
            assertNotNull("Expected one-shot scope explanation on rendered ToolConfirmDialog", scopeNode)

            clickAccessibilityNode(allowNode!!)

            val firstResults = firstJob.await()
            assertFalse("First call must succeed", firstResults.single().isError)
            assertEquals(1, probeTool.executions.get())
            assertFalse(
                "Allow once must not store an ALWAYS grant",
                container.toolPermissions.isAllowed(testToolName),
            )
            assertTrue(
                "Allow once must not add any grant for probe tool",
                container.toolPermissions.grants().none { it.tool == testToolName },
            )

            // Second call must prompt via ToolConfirmDialog again.
            val secondJob = async(Dispatchers.Default) {
                runner.run(1, listOf(StreamEvent.ToolCallRequested("dev-ui-2", testToolName, args)))
            }
            awaitUntil(timeoutMs = 5_000L) { viewModel.toolConfirm.value?.callId == "dev-ui-2" }

            scenario.onActivity { viewModel.denyToolCall() }
            val secondResults = secondJob.await()
            assertTrue(secondResults.single().isError)
            assertEquals(1, probeTool.executions.get())
            assertFalse(container.toolPermissions.isAllowed(testToolName))
        }
    }

    @Test
    fun notificationReceiverAllowOnceApprovesSingleCallAndWinsSharedGateOverDialog() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val auth = DenyFirstAuthorization(
            grants = { store.grants() },
            mode = { AutonomyMode.ASK },
            conversationId = { "device-conv-notif" },
        )
        val writeTool = CountingTool("file_write")
        val posted = mutableListOf<PendingApproval>()
        val coordinator = ToolApprovalCoordinator(
            gate = LockscreenApprovals.gate,
            authorizationProvider = { auth },
            postNotification = { posted += it },
            cancelNotification = {},
        )
        val runner = ToolRoundRunner(
            registry = ToolRegistry().apply { register(writeTool) },
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { call -> coordinator.awaitConfirmation(call) },
        )

        val callId = "dev-notif-allow-1"
        val job = async(Dispatchers.Default) {
            runner.run(0, listOf(StreamEvent.ToolCallRequested(callId, "file_write", """{"path":"notif.txt"}""")))
        }
        awaitUntil(timeoutMs = 5_000L) {
            coordinator.pending.value?.callId == callId && LockscreenApprovals.gate.isPending(callId)
        }

        LockscreenApprovalReceiver().onReceive(
            context,
            Intent(context, LockscreenApprovalReceiver::class.java)
                .setAction(LockscreenApprovalReceiver.ACTION_ALLOW_ONCE)
                .putExtra(LockscreenApprovalReceiver.EXTRA_CALL_ID, callId),
        )

        // Dialog path racing the same call must lose because notification consumed the gate atomically.
        assertEquals(ApprovalResolution.NothingPending, coordinator.approveOnce())
        val results = job.await()

        assertFalse(results.single().isError)
        assertEquals(1, writeTool.executions.get())
        assertTrue("Notification Allow once must not save any grant", store.grants().isEmpty())
        assertFalse(ToolPermissionStore(storeFile).isAllowed("file_write"))
        assertNull(coordinator.pending.value)
        assertFalse(LockscreenApprovals.gate.isPending(callId))
    }

    @Test
    fun notificationReceiverDenyAndStopRefuseWithoutSavingGrant() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val auth = DenyFirstAuthorization(
            grants = { store.grants() },
            mode = { AutonomyMode.ASK },
            conversationId = { "device-conv-deny" },
        )
        val writeTool = CountingTool("file_write")
        val coordinator = ToolApprovalCoordinator(
            gate = LockscreenApprovals.gate,
            authorizationProvider = { auth },
            postNotification = {},
            cancelNotification = {},
        )
        val runner = ToolRoundRunner(
            registry = ToolRegistry().apply { register(writeTool) },
            authorization = auth,
            executor = ToolExecutor(),
            confirm = { call -> coordinator.awaitConfirmation(call) },
        )

        val denyCallId = "dev-notif-deny"
        val denyJob = async(Dispatchers.Default) {
            runner.run(0, listOf(StreamEvent.ToolCallRequested(denyCallId, "file_write", """{"path":"deny.txt"}""")))
        }
        awaitUntil(timeoutMs = 5_000L) { LockscreenApprovals.gate.isPending(denyCallId) }
        LockscreenApprovalReceiver().onReceive(
            context,
            Intent(context, LockscreenApprovalReceiver::class.java)
                .setAction(LockscreenApprovalReceiver.ACTION_DENY)
                .putExtra(LockscreenApprovalReceiver.EXTRA_CALL_ID, denyCallId),
        )
        assertTrue(denyJob.await().single().isError)
        assertEquals(0, writeTool.executions.get())
        assertTrue(store.grants().isEmpty())

        val stopCallId = "dev-stop-cancel"
        val stopJob = async(Dispatchers.Default) {
            runner.run(1, listOf(StreamEvent.ToolCallRequested(stopCallId, "file_write", """{"path":"stop.txt"}""")))
        }
        awaitUntil(timeoutMs = 5_000L) { coordinator.pending.value?.callId == stopCallId }
        coordinator.cancelPending()
        assertTrue(stopJob.await().single().isError)
        assertEquals(0, writeTool.executions.get())
        assertTrue(store.grants().isEmpty())
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                error("Timed out waiting after ${timeoutMs}ms")
            }
            delay(20)
        }
    }

    private suspend fun awaitAccessibilityNode(
        timeoutMs: Long = 8_000L,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            findAccessibilityNode(predicate)?.let { return it }
            delay(50)
        }
        return null
    }

    private fun findAccessibilityNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        uiAutomation.serviceInfo = uiAutomation.serviceInfo?.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val roots = buildList {
            uiAutomation.rootInActiveWindow?.let(::add)
            uiAutomation.windows.mapNotNull { it.root }.forEach(::add)
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>(roots)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return null
    }

    private fun clickAccessibilityNode(node: AccessibilityNodeInfo) {
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val up = MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(down, true)
        InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(up, true)
        down.recycle()
        up.recycle()
    }
}
