package com.niro.core.presentation

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory store with the same refusal rules the Room implementation must enforce. */
private class RuntimeFakeStore : RunStore {
    val messages = mutableListOf<Message>()
    val runs = mutableListOf<Run>()
    val finalized = mutableMapOf<MessageId, String>()
    var waitingRun: Run? = null

    override suspend fun appendUserMessage(message: Message) {
        if (messages.any { it.id == message.id }) return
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
        if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning)
        return true
    }

    override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
        val index = messages.indexOfFirst { it.id == run.assistantMessageId }
        if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
        messages[index] = messages[index].copy(content = content, reasoning = reasoning, finalizedAtEpochMs = atEpochMs)
        runs[runs.indexOfFirst { it.id == run.id }] = run
        finalized[run.assistantMessageId] = content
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

    override suspend fun markWaitingForTool(run: Run) {
        waitingRun = run
        runs[runs.indexOfFirst { it.id == run.id }] = run
    }

    override suspend fun findRun(runId: RunId): Run? = runs.firstOrNull { it.id == runId }

    override suspend fun findMessage(messageId: MessageId): Message? = messages.firstOrNull { it.id == messageId }
}

private class ScriptedProvider(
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

class GenerationEngineConcurrencyTest {

    private val credential = ProviderCredential("k")
    private val model = ModelId("m")

    private fun engine(scope: CoroutineScope, store: RunStore = RuntimeFakeStore()) =
        GenerationEngine(store, scope, clock = { 1_000L }, newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        })

    @Test
    fun `two conversations stream concurrently with independent overlays`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val gateOne = CompletableDeferred<Unit>()
        val gateTwo = CompletableDeferred<Unit>()
        val one = ScriptedProvider(
            listOf(listOf(StreamEvent.TextDelta("one"), StreamEvent.Completed("stop"))),
            mapOf(0 to gateOne),
        )
        val two = ScriptedProvider(
            listOf(listOf(StreamEvent.TextDelta("two"), StreamEvent.Completed("stop"))),
            mapOf(0 to gateTwo),
        )
        val c1 = ConversationId("c1")
        val c2 = ConversationId("c2")

        val first = engine.send(c1, "hi one", one, credential, model) as SendResult.Accepted
        val second = engine.send(c2, "hi two", two, credential, model) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals(RunState.STREAMING, engine.overlayFor(c1).value?.state)
        assertEquals(RunState.STREAMING, engine.overlayFor(c2).value?.state)
        assertNotNull(engine.activeRunIdFor(c1))
        assertNotNull(engine.activeRunIdFor(c2))
        assertEquals(second.runId.value, engine.overlay.value?.runId)

        gateTwo.complete(Unit)
        advanceUntilIdle()
        assertEquals(RunState.COMPLETED, store.runs.first { it.id == second.runId }.state)
        assertNull(engine.overlayFor(c2).value)
        assertEquals(RunState.STREAMING, engine.overlayFor(c1).value?.state)

        gateOne.complete(Unit)
        advanceUntilIdle()
        assertEquals(RunState.COMPLETED, store.runs.first { it.id == first.runId }.state)
        assertNull(engine.overlayFor(c1).value)
        assertNull(engine.activeRunIdFor(c1))
        assertEquals("one", store.messages.first { it.runId == first.runId }.content)
    }

    @Test
    fun `busy refusal and stop are scoped to one conversation`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val gateOne = CompletableDeferred<Unit>()
        val gateTwo = CompletableDeferred<Unit>()
        val one = ScriptedProvider(
            listOf(listOf(StreamEvent.TextDelta("one"), StreamEvent.Completed("stop"))),
            mapOf(0 to gateOne),
        )
        val two = ScriptedProvider(
            listOf(listOf(StreamEvent.TextDelta("two"), StreamEvent.Completed("stop"))),
            mapOf(0 to gateTwo),
        )
        val c1 = ConversationId("c1")
        val c2 = ConversationId("c2")

        val first = engine.send(c1, "one", one, credential, model) as SendResult.Accepted
        engine.send(c2, "two", two, credential, model)
        advanceUntilIdle()

        assertEquals(SendResult.RejectedBusy, engine.send(c1, "again", one, credential, model))

        engine.stop(c1)
        advanceUntilIdle()
        assertEquals(RunState.CANCELLED, store.runs.first { it.id == first.runId }.state)
        assertEquals(RunState.STREAMING, engine.overlayFor(c2).value?.state)

        gateTwo.complete(Unit)
        advanceUntilIdle()
        assertNull(engine.overlayFor(c2).value)
    }

    @Test
    fun `queued sends persist nothing until the active run settles then drain in order`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val gate = CompletableDeferred<Unit>()
        val provider = ScriptedProvider(
            listOf(listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop"))),
            mapOf(0 to gate),
        )
        val conversation = ConversationId("c")

        val first = engine.sendOrQueue(conversation, "first", provider, credential, model)
        assertTrue(first is SendAdmission.Direct)
        advanceUntilIdle()
        assertEquals(2, store.messages.size)

        val second = engine.sendOrQueue(conversation, "second", provider, credential, model, queueIfBusy = true)
        val third = engine.sendOrQueue(conversation, "third", provider, credential, model, queueIfBusy = true)
        assertEquals(SendAdmission.Queued(1), second)
        assertEquals(SendAdmission.Queued(2), third)
        assertEquals(2, store.messages.size)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("first", "second", "third"), store.messages.filter { it.role == MessageRole.USER }.map { it.content })
        assertEquals(3, store.runs.size)
    }

    @Test
    fun `retry reuses the durable user message`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val provider = ScriptedProvider(
            listOf(
                listOf(StreamEvent.TextDelta("one"), StreamEvent.Completed("stop")),
                listOf(StreamEvent.TextDelta("two"), StreamEvent.Completed("stop")),
            ),
        )
        val conversation = ConversationId("c")
        val first = engine.send(conversation, "hi", provider, credential, model) as SendResult.Accepted
        advanceUntilIdle()

        val retried = engine.retry(
            runId = first.runId,
            provider = provider,
            credential = credential,
            modelId = model,
            history = store.messages,
        ) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals(1, store.messages.count { it.role == MessageRole.USER })
        assertEquals(2, store.runs.size)
        assertEquals(first.userMessageId, store.runs.first { it.id == retried.runId }.userMessageId)
        assertEquals("two", store.messages.first { it.runId == retried.runId }.content)
    }

    @Test
    fun `retry by run id alone reuses the cached provider configuration`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val provider = ScriptedProvider(
            listOf(
                listOf(StreamEvent.TextDelta("one"), StreamEvent.Completed("stop")),
                listOf(StreamEvent.TextDelta("two"), StreamEvent.Completed("stop")),
            ),
        )
        val first = engine.send(ConversationId("c"), "hi", provider, credential, model) as SendResult.Accepted
        advanceUntilIdle()

        val retried = engine.retry(first.runId) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals(1, store.messages.count { it.role == MessageRole.USER })
        assertEquals(2, store.runs.size)
        assertEquals("two", store.messages.first { it.runId == retried.runId }.content)
    }

    @Test
    fun `retry returns null when the run cannot be resolved`() = runTest {
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)))
        assertNull(
            engine.retry(
                runId = RunId("missing"),
                provider = ScriptedProvider(emptyList()),
                credential = credential,
                modelId = model,
            ),
        )
    }

    @Test
    fun `tool round holds the run waiting then continues with results`() = runTest {
        val store = RuntimeFakeStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = engine(CoroutineScope(dispatcher), store)
        val provider = ScriptedProvider(
            listOf(
                listOf(
                    StreamEvent.TextDelta("checking "),
                    StreamEvent.ToolCallRequested("call_1", "search", "{\"q\":\"x\"}"),
                    StreamEvent.Completed("tool_calls"),
                ),
                listOf(StreamEvent.TextDelta("done"), StreamEvent.Completed("stop")),
            ),
        )
        val conversation = ConversationId("c")
        val accepted = engine.send(conversation, "find it", provider, credential, model) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals(RunState.WAITING_FOR_TOOL, engine.overlayFor(conversation).value?.state)
        assertEquals(RunState.WAITING_FOR_TOOL, store.waitingRun?.state)
        assertNotNull(engine.activeRunIdFor(conversation))
        assertTrue(store.messages.first { it.runId == accepted.runId }.finalizedAtEpochMs == null)
        assertEquals(ToolContinuation.UNKNOWN_RUN, engine.continueWithToolResults(RunId("other"), emptyList()))

        val result = ToolRoundResult("call_1", "search", "{\"q\":\"x\"}", "found")
        assertEquals(ToolContinuation.ACCEPTED, engine.continueWithToolResults(accepted.runId, listOf(result)))
        advanceUntilIdle()

        assertEquals(listOf(result), provider.requests[1].toolResults)
        assertEquals(2, provider.requests.size)
        assertEquals("checking done", store.messages.first { it.runId == accepted.runId }.content)
        assertEquals(RunState.COMPLETED, store.runs.first { it.id == accepted.runId }.state)
        assertNull(engine.overlayFor(conversation).value)
        assertEquals(ToolContinuation.UNKNOWN_RUN, engine.continueWithToolResults(accepted.runId, listOf(result)))
    }

    @Test
    fun `unknown and empty tool continuations are refused without starting a request`() = runTest {
        val store = RuntimeFakeStore()
        val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler)), store)
        val provider = ScriptedProvider(emptyList())

        assertEquals(
            ToolContinuation.UNKNOWN_RUN,
            engine.continueWithToolResults(RunId("nope"), listOf(ToolRoundResult("c", "t", "{}", "r"))),
        )
        assertTrue(provider.requests.isEmpty())
    }
}
