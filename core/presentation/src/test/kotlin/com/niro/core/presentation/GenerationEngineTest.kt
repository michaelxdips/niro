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
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory RunStore with the same refusal rules the Room implementation must enforce. */
private class FakeStore : RunStore {
    val messages = mutableListOf<Message>()
    val runs = mutableListOf<Run>()
    var finalizedContent: String? = null
    var failureRun: Run? = null
    var interruptedRunsRepaired = 0

    override suspend fun appendUserMessage(message: Message) {
        if (messages.any { it.id == message.id }) return // idempotent: no duplicate user turn
        messages += message
    }

    override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
        runs += run
        messages += assistantPlaceholder
    }

    override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean {
        val run = runs.firstOrNull { it.id == runId } ?: return false
        if (run.state.isTerminal) return false
        val index = messages.indexOfFirst { it.id == messageId }
        if (index < 0) return false
        if (messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning)
        return true
    }

    override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
        val index = messages.indexOfFirst { it.id == run.assistantMessageId }
        if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning, finalizedAtEpochMs = atEpochMs)
        runs[runs.indexOfFirst { it.id == run.id }] = run
        finalizedContent = content
        return true
    }

    override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
        failureRun = run
        runs[runs.indexOfFirst { it.id == run.id }] = run
        val index = messages.indexOfFirst { it.id == run.assistantMessageId }
        if (index >= 0 && messages[index].finalizedAtEpochMs == null) {
            messages[index] = messages[index].copy(finalizedAtEpochMs = atEpochMs)
        }
    }

    override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = interruptedRunsRepaired
}

private class FakeProvider(
    private val events: List<StreamEvent>,
    private val gate: CompletableDeferred<Unit>? = null,
) : LlmProvider {
    override val id = ProviderId("fake")
    override fun knownModels() = listOf(ModelDescriptor(ModelId("fake-model"), "Fake"))
    override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())
    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
        gate?.await()
        events.forEach { emit(it) }
    }
}

class GenerationEngineTest {

    private fun engine(scope: kotlinx.coroutines.CoroutineScope, store: RunStore) =
        GenerationEngine(store, scope, clock = { 1_000L }, newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        })

    /** Invariant 1: every accepted generation gets a fresh Run identity. */
    @Test
    fun `accepted sends mint distinct run ids`() = runTest {
        val store = FakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher)
        val engine = engine(scope, store)
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("a"), StreamEvent.Completed("stop")))
        val conversation = ConversationId("c1")

        val first = engine.send(conversation, "one", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()
        val second = engine.send(conversation, "two", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()

        val firstId = (first as SendResult.Accepted).runId
        val secondId = (second as SendResult.Accepted).runId
        assertNotEquals(firstId, secondId)
    }

    /** Invariant: a blank send and an unconfigured provider are refused before touching storage. */
    @Test
    fun `admission refuses empty text and missing provider`() = runTest {
        val store = FakeStore()
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        assertEquals(SendResult.RejectedEmpty, engine.send(ConversationId("c"), "   ", FakeProvider(emptyList()), ProviderCredential("k"), ModelId("m")))
        assertEquals(SendResult.RejectedNoProvider, engine.send(ConversationId("c"), "hi", null, ProviderCredential("k"), ModelId("m")))
        assertEquals(SendResult.RejectedNoModel, engine.send(ConversationId("c"), "hi", FakeProvider(emptyList()), ProviderCredential("k"), null))
        assertEquals(0, store.messages.size)
    }

    /** Invariant 2 + 4: a late chunk after Stop cannot mutate the Run nor resurrect output. */
    @Test
    fun `late chunks after stop are refused and overlay clears`() = runTest {
        val store = FakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(kotlinx.coroutines.CoroutineScope(dispatcher), store)
        val gate = CompletableDeferred<Unit>()
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("late")), gate)
        val result = engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m")) as SendResult.Accepted
        advanceUntilIdle()

        engine.stop()
        gate.complete(Unit)
        advanceUntilIdle()

        val run = store.runs.first { it.id == result.runId }
        assertEquals(RunState.CANCELLED, run.state)
        assertNull(engine.overlay.value)
        assertEquals("", store.finalizedContent ?: "")
        val assistant = store.messages.first { it.runId == result.runId }
        assertEquals("", assistant.content)
        assertTrue(assistant.finalizedAtEpochMs != null)
    }

    /** Invariant 3: durable content is written by finalization and the overlay disappears. */
    @Test
    fun `completed stream finalizes durably and drops the overlay`() = runTest {
        val store = FakeStore()
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = FakeProvider(
            listOf(
                StreamEvent.ReasoningDelta("think"),
                StreamEvent.TextDelta("hel"),
                StreamEvent.TextDelta("lo"),
                StreamEvent.Completed("stop"),
            ),
        )
        val accepted = engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m")) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals("hello", store.finalizedContent)
        assertEquals(RunState.COMPLETED, store.runs.first { it.id == accepted.runId }.state)
        assertNull(engine.overlay.value)
        val assistant = store.messages.first { it.runId == accepted.runId }
        assertEquals("hello", assistant.content)
        assertEquals("think", assistant.reasoning)
    }

    /** Invariant 9: a refused finalization is surfaced, not swallowed as success. */
    @Test
    fun `refused finalization is reported as failure`() = runTest {
        val store = object : RunStore by FakeStore() {
            override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long) = false
        }
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("x"), StreamEvent.Completed("stop")))
        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()

        assertTrue(engine.lastError.value is GenerationError.Persistence)
    }

    /** Invariant 6: a second send while one is running is refused for that conversation. */
    @Test
    fun `busy conversation refuses a concurrent send`() = runTest {
        val store = FakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(kotlinx.coroutines.CoroutineScope(dispatcher), store)
        val gate = CompletableDeferred<Unit>()
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("x"), StreamEvent.Completed("stop")), gate)
        engine.send(ConversationId("c"), "first", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()

        val second = engine.send(ConversationId("c"), "second", provider, ProviderCredential("k"), ModelId("m"))
        assertEquals(SendResult.RejectedBusy, second)

        gate.complete(Unit)
        advanceUntilIdle()
    }

    /** Invariant 8: regenerate must not append a second user message. */
    @Test
    fun `regenerate does not duplicate the user turn`() = runTest {
        val store = FakeStore()
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("a"), StreamEvent.Completed("stop")))
        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()
        val userMessage = store.messages.first { it.role == com.niro.core.model.MessageRole.USER }
        val userMessagesBefore = store.messages.count { it.role == com.niro.core.model.MessageRole.USER }

        engine.regenerate(userMessage, provider, ProviderCredential("k"), ModelId("m"), store.messages)
        advanceUntilIdle()

        assertEquals(userMessagesBefore, store.messages.count { it.role == com.niro.core.model.MessageRole.USER })
        assertEquals(2, store.runs.size)
    }

    /** Invariant 5: startup recovery cancels runs a dead process left active. */
    @Test
    fun `recovery cancels interrupted runs`() = runTest {
        val store = object : RunStore by FakeStore() {
            override suspend fun cancelInterruptedRuns(atEpochMs: Long) = 3
        }
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        assertEquals(3, engine.recoverInterruptedRuns())
    }

    /** Invariant 7: stream failure is terminal and reported. */
    @Test
    fun `stream failure settles the run and reports the error`() = runTest {
        val store = FakeStore()
        val engine = engine(kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = FakeProvider(listOf(StreamEvent.TextDelta("partial"), StreamEvent.Failed(GenerationError.ServerError(503, "boom"))))
        val accepted = engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m")) as SendResult.Accepted
        advanceUntilIdle()

        val run = store.runs.first { it.id == accepted.runId }
        assertEquals(RunState.FAILED, run.state)
        assertFalse(engine.lastError.value == null)
        assertNull(engine.overlay.value)
    }
}
