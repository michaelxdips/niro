package com.niro.chat.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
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
import com.niro.chat.AppContainer
import com.niro.chat.MainActivity
import com.niro.chat.NiroApplication
import com.niro.chat.R
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.data.KnownModel
import com.niro.chat.viewmodel.ChatViewModel
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator instrumentation proofs for §14.3.5:
 * - Fix 1: per-conversation draft & staged attachment survival across recreate, Chat A/B isolation,
 *   rejected send preservation, and accepted send clearing via loopback SSE fixture.
 * - Fix 3: slow-streaming loopback fixture demonstrating visible Send -> Stop transition & halt.
 */
@RunWith(AndroidJUnit4::class)
class DesignRegressionsDeviceTest {

    private class LoopbackOpenAiServer(
        private val holdAfterFirstChunk: Boolean,
    ) : Closeable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val firstChunkSent = CountDownLatch(1)
        private val releaseHold = CountDownLatch(1)
        private val closed = AtomicBoolean(false)

        private val worker = Thread {
            while (!closed.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                try {
                    val input = client.getInputStream().bufferedReader(StandardCharsets.UTF_8)
                    var contentLength = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = input.read(buf, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                    }
                    val out = client.getOutputStream()
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray(StandardCharsets.UTF_8))
                    out.write(
                        ("data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Fixture reply\"},\"finish_reason\":null}]}\n\n")
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    out.flush()
                    firstChunkSent.countDown()
                    if (holdAfterFirstChunk) {
                        releaseHold.await(15, TimeUnit.SECONDS)
                    }
                    out.write(
                        ("data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":8,\"completion_tokens\":3}}\n\n" +
                            "data: [DONE]\n\n")
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    out.flush()
                } catch (_: Exception) {
                } finally {
                    runCatching { client.close() }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            closed.set(true)
            releaseHold.countDown()
            runCatching { socket.close() }
            runCatching { worker.join(500) }
        }
    }

    private fun testPngBytes(): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.GREEN)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun fix1DraftAndAttachmentSurviveRecreateIsolateChatsAndHandleRejectAccept() = runBlocking {
        val server = LoopbackOpenAiServer(holdAfterFirstChunk = false)
        val providerId = "loopback-${UUID.randomUUID()}"
        val modelId = "fixture-chat-model"
        val convA = UUID.randomUUID().toString()
        val convB = UUID.randomUUID().toString()

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NiroApplication
        val container = app.container
        val prevSettings = container.settings.settings.first()

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                val vmRef = AtomicReference<ChatViewModel>()
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                val vm = vmRef.get()

                val now = System.currentTimeMillis()
                container.chat.createConversation(convA, "Chat A", now)
                container.chat.createConversation(convB, "Chat B", now + 1)

                val staged = container.attachments.stage(testPngBytes(), "fixture.png", "image/png").getOrThrow()

                scenario.onActivity {
                    vm.selectConversation(convA)
                    vm.updateDraftText("Draf A 360")
                    vm.stageDraftAttachments(listOf(staged))
                }
                awaitUntil {
                    vm.activeConversationId.value == convA &&
                        vm.activeDraft.value.text == "Draf A 360" &&
                        vm.activeDraft.value.staged.size == 1
                }

                // Recreating Activity preserves ChatDraftStore across layout/configuration shifts.
                scenario.recreate()
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                val vmAfter = vmRef.get()
                assertEquals(convA, vmAfter.activeConversationId.value)
                assertEquals("Draf A 360", vmAfter.activeDraft.value.text)
                assertEquals(1, vmAfter.activeDraft.value.staged.size)

                // Edit A, then isolate against Chat B.
                scenario.onActivity {
                    vmAfter.updateDraftText("Draf A 360 edit 660")
                    vmAfter.selectConversation(convB)
                }
                awaitUntil { vmAfter.activeConversationId.value == convB }
                scenario.onActivity { vmAfter.updateDraftText("Draf B") }
                awaitUntil { vmAfter.activeDraft.value.text == "Draf B" }
                assertTrue(vmAfter.activeDraft.value.staged.isEmpty())

                scenario.onActivity { vmAfter.selectConversation(convA) }
                awaitUntil { vmAfter.activeConversationId.value == convA }
                assertEquals("Draf A 360 edit 660", vmAfter.activeDraft.value.text)
                assertEquals(1, vmAfter.activeDraft.value.staged.size)

                // Rejected send (no provider selected): draft text & attachment chip must remain intact.
                container.settings.updateSettings { it.copy(activeProviderId = null, activeModelId = null) }
                scenario.onActivity {
                    vmAfter.send(vmAfter.activeDraft.value.text, vmAfter.activeDraft.value.staged)
                }
                awaitUntil { vmAfter.errorText.value != null }
                assertEquals("Draf A 360 edit 660", vmAfter.activeDraft.value.text)
                assertEquals(1, vmAfter.activeDraft.value.staged.size)

                // Accepted send (loopback provider): clears ONLY Chat A draft & chip; Chat B stays intact.
                configureLoopbackProvider(container, providerId, modelId, server.port)
                scenario.onActivity {
                    vmAfter.send(vmAfter.activeDraft.value.text, vmAfter.activeDraft.value.staged)
                }
                awaitUntil(timeoutMs = 8_000L) {
                    vmAfter.activeDraft.value.text.isEmpty() && vmAfter.activeDraft.value.staged.isEmpty()
                }
                scenario.onActivity { vmAfter.selectConversation(convB) }
                awaitUntil { vmAfter.activeConversationId.value == convB }
                assertEquals("Draf B", vmAfter.activeDraft.value.text)
            }
        } finally {
            server.close()
            restoreTestState(container, prevSettings, providerId, listOf(convA, convB))
        }
    }

    @Test
    fun fix3SlowLoopbackFixtureShowsStopButtonAndStopsCleanly() = runBlocking {
        val server = LoopbackOpenAiServer(holdAfterFirstChunk = true)
        val providerId = "loopback-slow-${UUID.randomUUID()}"
        val modelId = "fixture-slow-model"
        val convId = UUID.randomUUID().toString()

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NiroApplication
        val container = app.container
        val prevSettings = container.settings.settings.first()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stopDesc = context.getString(R.string.niro_composer_stop_generating)

        try {
            configureLoopbackProvider(container, providerId, modelId, server.port)
            container.chat.createConversation(convId, "Slow Loopback Test", System.currentTimeMillis())

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                val vmRef = AtomicReference<ChatViewModel>()
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                val vm = vmRef.get()

                scenario.onActivity {
                    vm.selectConversation(convId)
                    vm.updateDraftText("Stream slowly for stop check")
                }
                awaitUntil { vm.activeConversationId.value == convId && vm.activeDraft.value.text.isNotEmpty() }

                scenario.onActivity {
                    vm.send(vm.activeDraft.value.text, emptyList())
                }
                assertTrue("Expected loopback server to send first chunk", server.firstChunkSent.await(8, TimeUnit.SECONDS))

                val stopNode = awaitAccessibilityNode(timeoutMs = 6_000L) { node ->
                    node.contentDescription?.toString() == stopDesc || node.text?.toString() == stopDesc
                }
                assertNotNull("Expected Stop control while fixture is streaming", stopNode)
                clickAccessibilityNode(stopNode!!)

                awaitUntil(timeoutMs = 6_000L) {
                    vm.overlay.value == null
                }
                assertFalse("After Stop, overlay must clear", vm.overlay.value != null)
            }
        } finally {
            server.close()
            restoreTestState(container, prevSettings, providerId, listOf(convId))
        }
    }

    private suspend fun configureLoopbackProvider(
        container: AppContainer,
        providerId: String,
        modelId: String,
        port: Int,
    ) {
        container.credentials.put(providerId, "sk-loopback-fixture")
        container.saveCustomProvider(
            CustomProviderConfig(
                id = providerId,
                displayName = "Loopback Fixture",
                baseUrl = "http://127.0.0.1:$port/v1",
                apiFormat = CustomProviderConfig.ApiFormat.OPENAI,
            ),
        )
        container.saveModels(
            providerId,
            listOf(KnownModel(providerId, modelId, "Loopback Model", contextWindowTokens = 8192)),
        )
        container.settings.updateSettings {
            it.copy(activeProviderId = providerId, activeModelId = modelId)
        }
    }

    private suspend fun restoreTestState(
        container: AppContainer,
        prevSettings: com.niro.chat.data.AppSettings,
        providerId: String,
        conversationIds: List<String>,
    ) {
        container.settings.updateSettings {
            it.copy(activeProviderId = prevSettings.activeProviderId, activeModelId = prevSettings.activeModelId)
        }
        runCatching { container.removeProvider(providerId) }
        conversationIds.forEach { id -> runCatching { container.chat.deleteConversation(id) } }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                error("Timed out waiting after ${timeoutMs}ms")
            }
            delay(25)
        }
    }

    private suspend fun awaitAccessibilityNode(
        timeoutMs: Long = 6_000L,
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
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val roots = buildList {
            uiAutomation.rootInActiveWindow?.let(::add)
            uiAutomation.windows.mapNotNull { it.root }.forEach(::add)
        }
        val queue = ArrayDeque(roots)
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
