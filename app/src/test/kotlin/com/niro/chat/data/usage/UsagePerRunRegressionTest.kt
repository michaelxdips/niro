package com.niro.chat.data.usage

import com.niro.chat.data.analytics.UsageHistoryStore
import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.presentation.GenerationEngine
import com.niro.core.presentation.RunStore
import com.niro.core.presentation.SendAdmission
import com.niro.core.presentation.SendResult
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Fix 3 (GAP-028) regression tests:
 * Verifies runId + effective provider/model binding before first usage event, isolation under
 * interleaved A(10)->B(7)->A(11) streams, HUD switching, routing, queued turns, regenerate,
 * and background cron sharing the same UsageLedger.
 */
class UsagePerRunRegressionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class MemoryRunStore : RunStore {
        val runs = mutableMapOf<RunId, Run>()
        val messages = mutableMapOf<MessageId, Message>()

        override suspend fun appendUserMessage(message: Message) {
            messages[message.id] = message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            runs[run.id] = run
            messages[assistantPlaceholder.id] = assistantPlaceholder
        }

        override suspend fun writeChunk(
            messageId: MessageId,
            runId: RunId,
            content: String,
            reasoning: String?,
        ): Boolean = true

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
            runs[run.id] = run
            val existing = messages[run.assistantMessageId]
            if (existing != null) {
                messages[run.assistantMessageId] = existing.copy(content = content, finalizedAtEpochMs = atEpochMs)
            }
            return true
        }

        override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
            runs[run.id] = run
        }

        override suspend fun recordAbandonedToolResults(run: Run, results: List<ToolRoundResult>) = Unit
        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0
        override suspend fun findRun(runId: RunId): Run? = runs[runId]
        override suspend fun findMessage(messageId: MessageId): Message? = messages[messageId]
    }

    private class ScriptedProvider(
        id: String,
        private val streamBlock: suspend (GenerationRequest) -> List<StreamEvent> = { emptyList() },
        private val customFlow: ((GenerationRequest) -> Flow<StreamEvent>)? = null,
    ) : LlmProvider {
        override val id = ProviderId(id)
        override fun capabilities(): ProviderCapabilities = ProviderCapabilities()
        override fun knownModels(): List<ModelDescriptor> = emptyList()
        override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
            Result.success(emptyList())
        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> =
            customFlow?.invoke(request) ?: flow {
                streamBlock(request).forEach { emit(it) }
            }
    }

    private lateinit var scope: CoroutineScope
    private lateinit var store: MemoryRunStore
    private lateinit var historyFile: File
    private lateinit var history: UsageHistoryStore
    private lateinit var ledger: UsageLedger
    private val seq = AtomicLong(0L)

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        store = MemoryRunStore()
        historyFile = File(temp.newFolder("usage"), "usage-history.jsonl")
        history = UsageHistoryStore(historyFile, clock = { 10_000L })
        ledger = UsageLedger(clock = { 10_000L }, history = history.asSink())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun newEngine(): GenerationEngine = GenerationEngine(
        store = store,
        scope = scope,
        clock = { 10_000L },
        newId = { "id-${seq.incrementAndGet()}" },
        onRunStarted = { run ->
            ledger.beginRun(
                runId = run.id.value,
                conversationId = run.conversationId.value,
                providerId = run.providerId.value,
                modelId = run.modelId.value,
            )
        },
        onUsage = { runId, usage -> ledger.recordForRun(runId, usage) },
    )

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) error("Timed out after ${timeoutMs}ms")
            delay(10)
        }
    }

    @Test
    fun `interleaved streams keep A at 21 and B at 7 with exact provider, model, runId, and HUD per chat`() = runBlocking {
        val engine = newEngine()
        val firstChunkA = CompletableDeferred<Unit>()
        val releaseLateA = CompletableDeferred<Unit>()

        val providerA = ScriptedProvider(
            id = "provider-a",
            customFlow = {
                flow {
                    emit(StreamEvent.TextDelta("Part 1 "))
                    emit(StreamEvent.Usage(inputTokens = 6, outputTokens = 4))
                    firstChunkA.complete(Unit)
                    releaseLateA.await()
                    emit(StreamEvent.TextDelta("Part 2"))
                    emit(StreamEvent.Usage(inputTokens = 7, outputTokens = 4))
                    emit(StreamEvent.Completed("stop"))
                }
            },
        )
        val providerB = ScriptedProvider(
            id = "provider-b",
            streamBlock = {
                listOf(
                    StreamEvent.TextDelta("Reply B"),
                    StreamEvent.Usage(inputTokens = 5, outputTokens = 2),
                    StreamEvent.Completed("stop"),
                )
            },
        )

        val admA = engine.sendOrQueue(
            conversationId = ConversationId("conv-a"),
            text = "Hello A",
            provider = providerA,
            credential = ProviderCredential("sk-a"),
            modelId = ModelId("model-a"),
        ) as SendAdmission.Direct
        firstChunkA.await()
        assertEquals(10, ledger.snapshotForRun(admA.runId.value)?.runTotalTokens)

        val admB = engine.sendOrQueue(
            conversationId = ConversationId("conv-b"),
            text = "Hello B",
            provider = providerB,
            credential = ProviderCredential("sk-b"),
            modelId = ModelId("model-b"),
        ) as SendAdmission.Direct
        awaitUntil { ledger.snapshotForRun(admB.runId.value)?.runTotalTokens == 7 }

        // User is viewing Chat B when late 11 tokens arrive from A.
        assertEquals(7, ledger.observeConversation("conv-b").first()?.runTotalTokens)
        releaseLateA.complete(Unit)
        awaitUntil { ledger.snapshotForRun(admA.runId.value)?.runTotalTokens == 21 }

        // HUD on Chat B stays at 7; switching to Chat A shows 21 (13 in, 8 out, 2 requests).
        val hudB = ledger.observeConversation("conv-b").first()!!
        assertEquals(7, hudB.runTotalTokens)
        assertEquals(1, hudB.requests)

        val hudA = ledger.observeConversation("conv-a").first()!!
        assertEquals(21, hudA.runTotalTokens)
        assertEquals(13, hudA.runInputTokens)
        assertEquals(8, hudA.runOutputTokens)
        assertEquals(2, hudA.requests)

        val records = history.records()
        assertEquals(3, records.size)
        assertEquals(admA.runId.value, records[0].runId)
        assertEquals("provider-a", records[0].providerId)
        assertEquals("model-a", records[0].modelId)
        assertEquals(10, records[0].totalTokens)

        assertEquals(admB.runId.value, records[1].runId)
        assertEquals("provider-b", records[1].providerId)
        assertEquals("model-b", records[1].modelId)
        assertEquals(7, records[1].totalTokens)

        assertEquals(admA.runId.value, records[2].runId)
        assertEquals("provider-a", records[2].providerId)
        assertEquals("model-a", records[2].modelId)
        assertEquals(11, records[2].totalTokens)
    }

    @Test
    fun `effective routed model, queued turn, regenerate, and cron bind runId before first usage event`() = runBlocking {
        val engine = newEngine()
        val firstRunGate = CompletableDeferred<Unit>()
        val firstRunStarted = CompletableDeferred<Unit>()

        val routedProvider = ScriptedProvider(
            id = "provider-routed",
            customFlow = { req ->
                flow {
                    // Emit immediately with zero suspension on turn text checks.
                    if (req.messages.last().content == "first-routed") {
                        emit(StreamEvent.TextDelta("one"))
                        emit(StreamEvent.Usage(3, 2))
                        firstRunStarted.complete(Unit)
                        firstRunGate.await()
                        emit(StreamEvent.Completed("stop"))
                    } else {
                        emit(StreamEvent.TextDelta("two"))
                        emit(StreamEvent.Usage(8, 3))
                        emit(StreamEvent.Completed("stop"))
                    }
                }
            },
        )
        val regenProvider = ScriptedProvider(
            id = "provider-regen",
            streamBlock = {
                listOf(StreamEvent.TextDelta("regen"), StreamEvent.Usage(4, 5), StreamEvent.Completed("stop"))
            },
        )
        val cronProvider = ScriptedProvider(
            id = "provider-cron",
            streamBlock = {
                listOf(StreamEvent.TextDelta("cron"), StreamEvent.Usage(9, 1), StreamEvent.Completed("stop"))
            },
        )

        // 1. Direct routed turn + 2. Queued turn behind it on conv-a.
        val admFirst = engine.sendOrQueue(
            conversationId = ConversationId("conv-a"),
            text = "first-routed",
            provider = routedProvider,
            credential = ProviderCredential("sk"),
            modelId = ModelId("model-routed-1"),
            queueIfBusy = true,
        ) as SendAdmission.Direct
        firstRunStarted.await()

        val queued = engine.sendOrQueue(
            conversationId = ConversationId("conv-a"),
            text = "queued-routed",
            provider = routedProvider,
            credential = ProviderCredential("sk"),
            modelId = ModelId("model-routed-2"),
            queueIfBusy = true,
        )
        assertTrue(queued is SendAdmission.Queued)

        // 3. Cron turn runs concurrently in its own conversation, sharing the same ledger.
        val admCron = engine.sendOrQueue(
            conversationId = ConversationId("conv-cron"),
            text = "cron tick",
            provider = cronProvider,
            credential = ProviderCredential("sk-c"),
            modelId = ModelId("model-cron"),
            queueIfBusy = false,
        ) as SendAdmission.Direct
        awaitUntil { ledger.snapshotForRun(admCron.runId.value)?.runTotalTokens == 10 }

        // Releasing first run drains queued turn.
        firstRunGate.complete(Unit)
        awaitUntil { history.records().size >= 3 }

        // 4. Regenerate on conv-a picks yet another provider/model.
        val userMsg = store.findMessage(admFirst.userMessageId)!!
        val regenRes = engine.regenerate(
            previousUserMessage = userMsg,
            provider = regenProvider,
            credential = ProviderCredential("sk-r"),
            modelId = ModelId("model-regen"),
            history = listOf(userMsg),
        ) as SendResult.Accepted
        awaitUntil { ledger.snapshotForRun(regenRes.runId.value)?.runTotalTokens == 9 }

        val recs = history.records()
        assertEquals(4, recs.size)
        assertTrue(recs.any { it.runId == admFirst.runId.value && it.providerId == "provider-routed" && it.modelId == "model-routed-1" && it.totalTokens == 5 })
        assertTrue(recs.any { it.runId == admCron.runId.value && it.providerId == "provider-cron" && it.modelId == "model-cron" && it.totalTokens == 10 })
        assertTrue(recs.any { it.providerId == "provider-routed" && it.modelId == "model-routed-2" && it.totalTokens == 11 })
        assertTrue(recs.any { it.runId == regenRes.runId.value && it.providerId == "provider-regen" && it.modelId == "model-regen" && it.totalTokens == 9 })

        // Cron and regenerate runs never corrupted conv-a's earlier run or conv-cron's run.
        assertEquals(5, ledger.snapshotForRun(admFirst.runId.value)?.runTotalTokens)
        assertEquals(10, ledger.observeConversation("conv-cron").first()?.runTotalTokens)
        assertEquals(9, ledger.observeConversation("conv-a").first()?.runTotalTokens)
    }
}
