package com.niro.core.presentation

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory store that also keeps the optional durable queue, as the Room store must. */
private class QueueFakeStore : RunStore {
    val messages = mutableListOf<Message>()
    val runs = mutableListOf<Run>()
    val queued = mutableListOf<QueuedTurnRecord>()

    override suspend fun appendUserMessage(message: Message) {
        if (messages.any { it.id == message.id }) return
        messages += message
    }

    override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
        runs += run
        messages += assistantPlaceholder
    }

    override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean {
        if (runs.firstOrNull { it.id == runId }?.state?.isTerminal != false) return false
        val index = messages.indexOfFirst { it.id == messageId }
        if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning)
        return true
    }

    override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
        val index = messages.indexOfFirst { it.id == run.assistantMessageId }
        if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning, finalizedAtEpochMs = atEpochMs)
        runs[runs.indexOfFirst { it.id == run.id }] = run
        return true
    }

    override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
        runs[runs.indexOfFirst { it.id == run.id }] = run
        val index = messages.indexOfFirst { it.id == run.assistantMessageId }
        if (index >= 0 && messages[index].finalizedAtEpochMs == null) {
            messages[index] = messages[index].copy(finalizedAtEpochMs = atEpochMs)
        }
    }

    override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0

    override suspend fun persistQueuedTurn(turn: QueuedTurnRecord) {
        if (queued.none { it.clientId == turn.clientId }) queued += turn
    }

    override suspend fun queuedTurns(conversationId: ConversationId): List<QueuedTurnRecord> =
        queued.filter { it.conversationId == conversationId }

    override suspend fun removeQueuedTurn(clientId: String) {
        queued.removeAll { it.clientId == clientId }
    }
}

private class QueueProvider(
    private val scripts: List<List<StreamEvent>>,
    private val gates: Map<Int, CompletableDeferred<Unit>> = emptyMap(),
) : LlmProvider {
    override val id = ProviderId("fake")
    val requests = mutableListOf<GenerationRequest>()
    private var callIndex = 0

    override fun knownModels() = listOf(ModelDescriptor(ModelId("m"), "M"))
    override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
        val index = callIndex++
        requests += request
        gates[index]?.await()
        scripts.getOrElse(index) { emptyList() }.forEach { emit(it) }
    }
}

class QueuedSendStateTest {

    private val credential = ProviderCredential("k")
    private val model = ModelId("m")

    private fun engine(scope: CoroutineScope, store: RunStore) =
        GenerationEngine(store, scope, clock = { 1_000L }, newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        })

    private fun finished(text: String) =
        listOf(StreamEvent.TextDelta(text), StreamEvent.Completed("stop"))

    @Test
    fun `queue admission exposes phase and position and persists nothing as a message`() = runTest {
        val store = QueueFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val gate = CompletableDeferred<Unit>()
        val provider = QueueProvider(listOf(finished("one"), finished("two")), mapOf(0 to gate))
        val conversation = ConversationId("c")

        assertTrue(engine.sendOrQueue(conversation, "first", provider, credential, model) is SendAdmission.Direct)
        advanceUntilIdle()
        val queuedAdmission = engine.sendOrQueue(conversation, "second", provider, credential, model, queueIfBusy = true)

        assertEquals(SendAdmission.Queued(position = 1), queuedAdmission)
        assertEquals(SendPhase.QUEUED, engine.sendStateFor(conversation).value.phase)
        assertEquals(listOf(1), engine.sendStateFor(conversation).value.queuePositions)
        assertEquals(listOf("second"), engine.queuedTurnsFor(conversation).map { it.text })
        assertEquals(1, store.queued.size)
        assertEquals(1, store.messages.count { it.role == MessageRole.USER })

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("first", "second"), store.messages.filter { it.role == MessageRole.USER }.map { it.content })
        assertEquals(SendPhase.COMPLETED, engine.sendStateFor(conversation).value.phase)
        assertTrue(engine.sendStateFor(conversation).value.queued.isEmpty())
        assertTrue(store.queued.isEmpty())
    }

    @Test
    fun `queued turns survive process restart and drain in original FIFO order`() = runTest {
        val store = QueueFakeStore()
        store.messages += Message(
            id = MessageId("u1"),
            conversationId = ConversationId("c"),
            parentMessageId = null,
            branchId = com.niro.core.model.BranchId("b1"),
            role = MessageRole.USER,
            content = "one",
            createdAtEpochMs = 1,
        )
        store.messages += Message(
            id = MessageId("a1"),
            conversationId = ConversationId("c"),
            parentMessageId = MessageId("u1"),
            branchId = com.niro.core.model.BranchId("b1"),
            role = MessageRole.ASSISTANT,
            content = "answer one",
            createdAtEpochMs = 2,
        )
        store.queued += QueuedTurnRecord("q1", ConversationId("c"), "queued-a", MessageId("a1"), 3)
        store.queued += QueuedTurnRecord("q2", ConversationId("c"), "queued-b", MessageId("a1"), 4)

        val dispatcher = StandardTestDispatcher(testScheduler)
        // A fresh engine: nothing from the previous process is in memory.
        val provider = QueueProvider(listOf(finished("a"), finished("b"), finished("c")))
        val engine = engine(CoroutineScope(dispatcher), store)

        val restored = engine.restoreQueuedTurns(
            conversationId = ConversationId("c"),
            provider = provider,
            credential = credential,
            modelId = model,
            historyFor = { store.messages.toList() },
        )
        advanceUntilIdle()

        assertEquals(2, restored)
        assertEquals(
            listOf("one", "queued-a", "queued-b"),
            store.messages.filter { it.role == MessageRole.USER }.map { it.content },
        )
        // Only the two queued turns were admitted after restart; "one" was already durable.
        assertEquals(2, store.runs.size)
        assertEquals(2, provider.requests.size)
        assertEquals("queued-a", provider.requests.first().messages.last().content)
        // The second queued turn sees the first one's turn and answer, despite both being restored
        // from the store at the same moment.
        assertEquals(
            listOf("one", "answer one", "queued-a", "a", "queued-b"),
            provider.requests[1].messages.map { it.content },
        )
        assertTrue(store.queued.isEmpty())
        assertTrue(engine.sendStateFor(ConversationId("c")).value.queued.isEmpty())
    }

    @Test
    fun `stop cancels every queued turn so nothing starts afterwards`() = runTest {
        val store = QueueFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val gate = CompletableDeferred<Unit>()
        val provider = QueueProvider(listOf(finished("one"), finished("two"), finished("three")), mapOf(0 to gate))
        val conversation = ConversationId("c")

        engine.sendOrQueue(conversation, "first", provider, credential, model)
        advanceUntilIdle()
        engine.sendOrQueue(conversation, "second", provider, credential, model, queueIfBusy = true)
        engine.sendOrQueue(conversation, "third", provider, credential, model, queueIfBusy = true)

        engine.stop(conversation)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("first"), store.messages.filter { it.role == MessageRole.USER }.map { it.content })
        assertEquals(1, store.runs.size)
        assertEquals(SendPhase.STOPPED, engine.sendStateFor(conversation).value.phase)
        assertTrue(engine.queuedTurnsFor(conversation).isEmpty())
        assertTrue(store.queued.isEmpty())
    }
}
