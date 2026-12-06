package com.niro.chat.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.chat.AppContainer
import com.niro.chat.MainActivity
import com.niro.chat.NiroApplication
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.data.KnownModel
import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.chat.ui.components.AttachmentUriOpener
import com.niro.chat.ui.components.AttachmentUriOpenerOverride
import com.niro.chat.ui.components.OpenedAttachmentUri
import com.niro.chat.viewmodel.ChatViewModel
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Collections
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
 * Emulator instrumentation proofs for Wave 1 runtime fixes (Fix 1: draft ack, Fix 2: attachment
 * ownership across blocked SAF + switch/recreate + delete cleanup, Fix 3: per-run usage
 * attribution & HUD isolation).
 */
@RunWith(AndroidJUnit4::class)
class Wave1RuntimeRegressionsDeviceTest {

    private class DualChunkLoopbackServer(
        private val firstUsagePrompt: Int,
        private val firstUsageCompletion: Int,
        private val secondUsagePrompt: Int? = null,
        private val secondUsageCompletion: Int? = null,
        private val holdBeforeSecondUsage: Boolean = false,
    ) : Closeable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val firstChunkSent = CountDownLatch(1)
        val finished = CountDownLatch(1)
        private val releaseHold = CountDownLatch(1)
        private val closed = AtomicBoolean(false)
        val requestBodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

        fun releaseSecondChunk() {
            releaseHold.countDown()
        }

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
                        requestBodies.add(String(buf, 0, read))
                    }
                    val out = client.getOutputStream()
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray(StandardCharsets.UTF_8))
                    out.write(
                        ("data: {\"id\":\"cmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Part1 \"},\"finish_reason\":null}],\"usage\":{\"prompt_tokens\":$firstUsagePrompt,\"completion_tokens\":$firstUsageCompletion}}\n\n")
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    out.flush()
                    firstChunkSent.countDown()
                    if (holdBeforeSecondUsage) {
                        releaseHold.await(15, TimeUnit.SECONDS)
                    }
                    if (secondUsagePrompt != null && secondUsageCompletion != null) {
                        out.write(
                            ("data: {\"id\":\"cmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Part2\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":$secondUsagePrompt,\"completion_tokens\":$secondUsageCompletion}}\n\n")
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    } else {
                        out.write(
                            ("data: {\"id\":\"cmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    out.write("data: [DONE]\n\n".toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    finished.countDown()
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

    @Test
    fun fix1_queuedAndRejectedAndOutOfOrderSendRespectsDraftRevisionInMainActivity() = runBlocking {
        val serverA = DualChunkLoopbackServer(4, 2, 1, 1, holdBeforeSecondUsage = true)
        val providerId = "loopback-f1-${UUID.randomUUID()}"
        val modelId = "fixture-model-f1"
        val convA = UUID.randomUUID().toString()
        val convB = UUID.randomUUID().toString()

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NiroApplication
        val container = app.container
        val prevSettings = container.settings.settings.first()

        try {
            configureProvider(container, providerId, modelId, serverA.port)
            val now = System.currentTimeMillis()
            container.chat.createConversation(convA, "Fix1 A", now)
            container.chat.createConversation(convB, "Fix1 B", now + 1)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                val vmRef = AtomicReference<ChatViewModel>()
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                val vm = vmRef.get()

                // Send in A while server holds stream open, then queue a second turn in A -> clears draft once.
                scenario.onActivity {
                    vm.selectConversation(convA)
                    vm.updateDraftText("First turn A")
                }
                awaitUntil { vm.activeConversationId.value == convA && vm.activeDraft.value.text == "First turn A" }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, emptyList()) }
                assertTrue(serverA.firstChunkSent.await(8, TimeUnit.SECONDS))
                awaitUntil { vm.activeDraft.value.text.isEmpty() }

                // Queue turn 2 on busy A, then type post-queue text immediately.
                scenario.onActivity {
                    vm.updateDraftText("Queued turn A")
                }
                awaitUntil { vm.activeDraft.value.text == "Queued turn A" }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, emptyList()) }
                awaitUntil { vm.activeDraft.value.text.isEmpty() }

                // Rejected send in B when provider is temporarily cleared must keep text & attachment chip.
                container.settings.updateSettings { it.copy(activeProviderId = null, activeModelId = null) }
                val stagedB = StagedAttachment(
                    kind = AttachmentKind.DOCUMENT,
                    token = "tok-b",
                    mimeType = "text/plain",
                    byteSize = 5L,
                    sha256 = "tok-b",
                    storedName = "tok-b.txt",
                    displayName = "keep-b.txt",
                    sandboxPath = "inbox/tok-b-keep-b.txt",
                )
                scenario.onActivity {
                    vm.selectConversation(convB)
                    vm.updateDraftText("Keep B after reject")
                    vm.stageDraftAttachments(listOf(stagedB))
                }
                awaitUntil { vm.activeConversationId.value == convB && vm.activeDraft.value.staged.size == 1 }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, vm.activeDraft.value.staged) }
                awaitUntil { vm.errorText.value != null }
                assertTrue(vm.activeDraft.value.text.startsWith("Keep B after reject"))
                assertTrue(vm.activeDraft.value.text.contains("inbox/tok-b-keep-b.txt"))
                assertEquals(1, vm.activeDraft.value.staged.size)
            }
        } finally {
            serverA.close()
            restoreTestState(container, prevSettings, listOf(providerId), listOf(convA, convB))
        }
    }

    @Test
    fun fix2_blockedSafIntakeRoutesOnlyToOriginChatAcrossSwitchRecreateAndCleansOnDelete() = runBlocking {
        val serverB = DualChunkLoopbackServer(3, 2, holdBeforeSecondUsage = false)
        val providerId = "loopback-f2-${UUID.randomUUID()}"
        val modelId = "fixture-model-f2"
        val convA = UUID.randomUUID().toString()
        val convB = UUID.randomUUID().toString()
        val safStarted = CountDownLatch(1)
        val releaseSaf = CountDownLatch(1)

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NiroApplication
        val container = app.container
        val prevSettings = container.settings.settings.first()
        val uniqueContent = "fixture-secret-only-for-chat-A-${UUID.randomUUID()}"
        val secretUri = Uri.parse("content://niro.fixture.saf/secret-a.txt")

        AttachmentUriOpenerOverride.factory = {
            AttachmentUriOpener { uri ->
                if (uri == secretUri) {
                    safStarted.countDown()
                    releaseSaf.await(10, TimeUnit.SECONDS)
                    OpenedAttachmentUri(
                        displayName = "secret-a.txt",
                        mimeType = "text/plain",
                        openStream = { ByteArrayInputStream(uniqueContent.toByteArray(StandardCharsets.UTF_8)) },
                    )
                } else {
                    OpenedAttachmentUri(null, null) { null }
                }
            }
        }

        try {
            configureProvider(container, providerId, modelId, serverB.port)
            val now = System.currentTimeMillis()
            container.chat.createConversation(convA, "Owner A", now)
            container.chat.createConversation(convB, "Target B", now + 1)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                val vmRef = AtomicReference<ChatViewModel>()
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                var vm = vmRef.get()

                // Open Chat A and initiate SAF intake via production SharedIntake -> ComposerBar.
                scenario.onActivity {
                    vm.selectConversation(convA)
                }
                awaitUntil { vm.activeConversationId.value == convA }

                scenario.onActivity { activity ->
                    val launchIntent = activity.intent
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, secretUri)
                    }
                    InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, shareIntent)
                    activity.intent = launchIntent
                }
                assertTrue("Expected blocking SAF opener to begin reading", safStarted.await(8, TimeUnit.SECONDS))

                // Switch to Chat B AND recreate Activity (layout resize) while SAF read is still blocked.
                scenario.onActivity { vm.selectConversation(convB) }
                awaitUntil { vm.activeConversationId.value == convB }
                scenario.recreate()
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                vm = vmRef.get()
                awaitUntil { vm.activeConversationId.value == convB }

                // Release SAF read now that Chat B is active after recreate.
                releaseSaf.countDown()
                awaitUntil(timeoutMs = 8_000L) {
                    vm.draftStore.draftFor(convA).staged.size == 1
                }

                // Verify ONLY A holds secret-a.txt, B has 0 chips, and B send payload excludes secret-a.txt.
                assertEquals(listOf("secret-a.txt"), vm.draftStore.draftFor(convA).staged.map { it.displayName })
                val stagedA = vm.draftStore.draftFor(convA).staged.single()
                assertTrue("Chat B draft must have zero chips from A", vm.activeDraft.value.staged.isEmpty())

                scenario.onActivity { vm.updateDraftText("Prompt strictly for B") }
                awaitUntil { vm.activeDraft.value.text == "Prompt strictly for B" }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, vm.activeDraft.value.staged) }
                assertTrue(serverB.finished.await(8, TimeUnit.SECONDS))
                val payloadB = serverB.requestBodies.joinToString("\n")
                assertFalse("Payload for B must not reference secret-a.txt", payloadB.contains("secret-a.txt"))
                assertFalse("Payload for B must not contain A's sandbox path", payloadB.contains(stagedA.sandboxPath ?: "MISSING"))

                // Delete Chat A and verify staged sandbox & stored file are cleaned from disk.
                scenario.onActivity { vm.deleteConversation(convA) }
                val sandboxFile = File(container.appContext.filesDir, "tool-sandbox/${stagedA.sandboxPath}")
                val storedFile = File(container.appContext.filesDir, "attachments/${stagedA.storedName}")
                awaitUntil(timeoutMs = 8_000L) { !sandboxFile.exists() && !storedFile.exists() }
                assertFalse("Deleted conversation sandbox file must be removed", sandboxFile.exists())
                assertFalse("Deleted conversation attachment store file must be removed", storedFile.exists())
            }
        } finally {
            releaseSaf.countDown()
            AttachmentUriOpenerOverride.factory = null
            serverB.close()
            restoreTestState(container, prevSettings, listOf(providerId), listOf(convA, convB))
        }
    }

    @Test
    fun fix3_interleavedStreamsBindRunIdProviderModelAndIsolateHudAndHistory() = runBlocking {
        val serverA = DualChunkLoopbackServer(
            firstUsagePrompt = 6,
            firstUsageCompletion = 4,
            secondUsagePrompt = 7,
            secondUsageCompletion = 4,
            holdBeforeSecondUsage = true,
        )
        val serverB = DualChunkLoopbackServer(
            firstUsagePrompt = 5,
            firstUsageCompletion = 2,
            holdBeforeSecondUsage = false,
        )
        val provA = "loopback-a-${UUID.randomUUID()}"
        val provB = "loopback-b-${UUID.randomUUID()}"
        val modelA = "model-a"
        val modelB = "model-b"
        val convA = UUID.randomUUID().toString()
        val convB = UUID.randomUUID().toString()

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NiroApplication
        val container = app.container
        val prevSettings = container.settings.settings.first()
        val historyCountBefore = container.usageHistory.records().size

        try {
            configureProvider(container, provA, modelA, serverA.port)
            configureProvider(container, provB, modelB, serverB.port)
            val now = System.currentTimeMillis()
            container.chat.createConversation(convA, "Stream A", now)
            container.chat.createConversation(convB, "Stream B", now + 1)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                val vmRef = AtomicReference<ChatViewModel>()
                scenario.onActivity { vmRef.set(ViewModelProvider(it)[ChatViewModel::class.java]) }
                val vm = vmRef.get()

                // Start A (provider A / model A) -> receives first 10 tokens and holds before 11 late tokens.
                container.settings.updateSettings { it.copy(activeProviderId = provA, activeModelId = modelA) }
                scenario.onActivity {
                    vm.selectConversation(convA)
                    vm.updateDraftText("Question A")
                }
                awaitUntil { vm.activeConversationId.value == convA && vm.activeDraft.value.text == "Question A" }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, emptyList()) }
                assertTrue(serverA.firstChunkSent.await(8, TimeUnit.SECONDS))
                awaitUntil { vm.usage.value?.runTotalTokens == 10 }

                // Switch active provider/model and active chat to B -> send B (7 tokens).
                container.settings.updateSettings { it.copy(activeProviderId = provB, activeModelId = modelB) }
                scenario.onActivity {
                    vm.selectConversation(convB)
                    vm.updateDraftText("Question B")
                }
                awaitUntil { vm.activeConversationId.value == convB && vm.activeDraft.value.text == "Question B" }
                scenario.onActivity { vm.send(vm.activeDraft.value.text, emptyList()) }
                assertTrue(serverB.finished.await(8, TimeUnit.SECONDS))
                awaitUntil { vm.usage.value?.runTotalTokens == 7 }

                // Release A's late 11 tokens while B is on screen!
                serverA.releaseSecondChunk()
                assertTrue(serverA.finished.await(8, TimeUnit.SECONDS))
                awaitUntil { container.usageHistory.records().size >= historyCountBefore + 3 }

                // Chat B HUD must remain strictly at 7 (5 in / 2 out, 1 request).
                val hudB = vm.usage.value
                assertNotNull(hudB)
                assertEquals(7, hudB!!.runTotalTokens)
                assertEquals(1, hudB.requests)
                val hudNodeB = awaitAccessibilityTextContaining("5", "2")
                assertNotNull("Expected Chat B HUD to display 5 in / 2 out", hudNodeB)

                // Switch back to Chat A -> HUD shows 21 (7 in / 4 out last request, Run: 21 · 2 requests).
                scenario.onActivity { vm.selectConversation(convA) }
                awaitUntil { vm.activeConversationId.value == convA && vm.usage.value?.runTotalTokens == 21 }
                val hudA = vm.usage.value!!
                assertEquals(21, hudA.runTotalTokens)
                assertEquals(13, hudA.runInputTokens)
                assertEquals(8, hudA.runOutputTokens)
                assertEquals(2, hudA.requests)
                val hudNodeA = awaitAccessibilityTextContaining("21")
                assertNotNull("Expected Chat A HUD to display cumulative 21 tokens", hudNodeA)

                val newRecords = container.usageHistory.records().drop(historyCountBefore)
                assertEquals(3, newRecords.size)
                val recA = newRecords.filter { it.providerId == provA }
                val recB = newRecords.filter { it.providerId == provB }
                assertEquals(2, recA.size)
                assertEquals(1, recB.size)
                assertEquals(listOf(10, 11), recA.map { it.totalTokens })
                assertEquals(listOf(modelA, modelA), recA.map { it.modelId })
                assertEquals(1, recA.mapNotNull { it.runId }.distinct().size)
                assertEquals(listOf(7), recB.map { it.totalTokens })
                assertEquals(listOf(modelB), recB.map { it.modelId })
                assertEquals(1, recB.mapNotNull { it.runId }.distinct().size)
            }
        } finally {
            serverA.close()
            serverB.close()
            restoreTestState(container, prevSettings, listOf(provA, provB), listOf(convA, convB))
        }
    }

    private suspend fun configureProvider(
        container: AppContainer,
        providerId: String,
        modelId: String,
        port: Int,
    ) {
        container.credentials.put(providerId, "sk-fixture-$providerId")
        container.saveCustomProvider(
            CustomProviderConfig(
                id = providerId,
                displayName = "Fixture $providerId",
                baseUrl = "http://127.0.0.1:$port/v1",
                apiFormat = CustomProviderConfig.ApiFormat.OPENAI,
            ),
        )
        container.saveModels(
            providerId,
            listOf(KnownModel(providerId, modelId, "Fixture $modelId", contextWindowTokens = 8192)),
        )
        container.settings.updateSettings {
            it.copy(activeProviderId = providerId, activeModelId = modelId)
        }
    }

    private suspend fun restoreTestState(
        container: AppContainer,
        prevSettings: com.niro.chat.data.AppSettings,
        providerIds: List<String>,
        conversationIds: List<String>,
    ) {
        container.settings.updateSettings {
            it.copy(activeProviderId = prevSettings.activeProviderId, activeModelId = prevSettings.activeModelId)
        }
        providerIds.forEach { id -> runCatching { container.removeProvider(id) } }
        conversationIds.forEach { id -> runCatching { container.chat.deleteConversation(id) } }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                error("Timed out after ${timeoutMs}ms")
            }
            delay(25)
        }
    }

    private suspend fun awaitAccessibilityTextContaining(
        vararg needles: String,
        timeoutMs: Long = 5_000L,
    ): String? {
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        uiAutomation.serviceInfo = uiAutomation.serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val roots = buildList {
                uiAutomation.rootInActiveWindow?.let(::add)
                uiAutomation.windows.mapNotNull { it.root }.forEach(::add)
            }
            val queue = ArrayDeque(roots)
            while (queue.isNotEmpty()) {
                val node: AccessibilityNodeInfo = queue.removeFirst()
                val text = node.text?.toString().orEmpty()
                if (needles.all { needle -> text.contains(needle) }) {
                    return text
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let(queue::addLast)
                }
            }
            delay(50)
        }
        return null
    }
}
