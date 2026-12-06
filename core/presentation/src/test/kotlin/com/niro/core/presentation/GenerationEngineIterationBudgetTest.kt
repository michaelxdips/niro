package com.niro.core.presentation

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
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
import com.niro.core.model.RunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Snapshot of fake persisted state; mirrors the refusal rules the Room store enforces. */
private class BudgetFakeStore : RunStore {
    val messages = mutableListOf<Message>()
    val runs = mutableListOf<Run>()
    var lastWaitingRun: Run? = null
    var abandoned: List<ToolRoundResult> = emptyList()
    var abandonedRun: Run? = null

    override suspend fun appendUserMessage(message: Message) {
        if (messages.none { it.id == message.id }) messages += message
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
        lastWaitingRun = run
        runs[runs.indexOfFirst { it.id == run.id }] = run
    }

    override suspend fun recordAbandonedToolResults(run: Run, results: List<ToolRoundResult>) {
        abandonedRun = run
        abandoned = results
    }
}

/** Each provider call returns the next script; the budget tests need a different second round. */
private class ScriptedBudgetProvider(private val scripts: List<List<StreamEvent>>) : LlmProvider {
    var calls: Int = 0
        private set

    override val id = ProviderId("fake")
    override fun knownModels() = listOf(ModelDescriptor(ModelId("fake-model"), "Fake"))
    override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
        val script = scripts.getOrElse(calls) { listOf(StreamEvent.Completed("stop")) }
        calls++
        script.forEach { emit(it) }
    }
}

class GenerationEngineIterationBudgetTest {

    private fun engine(scope: CoroutineScope, store: RunStore) =
        GenerationEngine(store, scope, clock = { 1_000L }, newId = object : () -> String {
            private var n = 0
            override fun invoke(): String = "id${n++}"
        })

    private fun toolCall(callId: String = "call-1") =
        StreamEvent.ToolCallRequested(callId = callId, toolName = "web_search", argumentsJson = """{"query":"k"}""")

    @Test
    fun `a spent budget parks the live run in Continue instead of failing it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val store = BudgetFakeStore()
        val engine = engine(scope, store)
        val provider = ScriptedBudgetProvider(
            listOf(
                listOf(toolCall(), StreamEvent.Completed("tool_calls")),
                listOf(StreamEvent.TextDelta("final answer"), StreamEvent.Completed("stop")),
            ),
        )
        val conversation = ConversationId("c1")

        val accepted = engine.send(
            conversation,
            "find kotlin",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = GenerationOptions(tools = mapOf("web_search" to "{}"), iterationBudgetSteps = 1),
        ) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals(RunState.WAITING_FOR_TOOL, engine.overlayFor(conversation).value?.state)

        val result = ToolRoundResult(
            callId = "call-1",
            toolName = "web_search",
            argumentsJson = """{"query":"k"}""",
            output = "1 result",
            isError = false,
        )
        assertEquals(ToolContinuation.CONTINUE_REQUIRED, engine.continueWithToolResults(accepted.runId, listOf(result)))
        advanceUntilIdle()

        assertEquals("the run is parked, not terminal", RunState.AWAITING_CONTINUE, engine.overlayFor(conversation).value?.state)
        assertEquals(SendPhase.AWAITING_CONTINUE, engine.sendStateFor(conversation).value.phase)
        assertTrue(engine.sendStateFor(conversation).value.awaitingContinue)
        assertEquals("no second provider call was made", 1, provider.calls)
        assertEquals(RunState.AWAITING_CONTINUE, store.lastWaitingRun?.state)
        assertEquals(1, engine.iterationBudgetFor(accepted.runId)?.steps)
    }

    @Test
    fun `Continue grants steps and resumes the same run with its stored results`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val store = BudgetFakeStore()
        val engine = engine(scope, store)
        val provider = ScriptedBudgetProvider(
            listOf(
                listOf(toolCall(), StreamEvent.Completed("tool_calls")),
                listOf(StreamEvent.TextDelta("final answer"), StreamEvent.Completed("stop")),
            ),
        )
        val conversation = ConversationId("c1")

        val accepted = engine.send(
            conversation,
            "find kotlin",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = GenerationOptions(tools = mapOf("web_search" to "{}"), iterationBudgetSteps = 1),
        ) as SendResult.Accepted
        advanceUntilIdle()
        engine.continueWithToolResults(
            accepted.runId,
            listOf(ToolRoundResult("call-1", "web_search", "{}", "1 result", isError = false)),
        )
        advanceUntilIdle()

        assertEquals(ToolContinuation.ACCEPTED, engine.continueAfterBudget(accepted.runId, extraSteps = 2))
        advanceUntilIdle()

        assertEquals("the resumed provider call ran", 2, provider.calls)
        // The overlay is cleared once the Run settles; the durable Run carries the terminal state.
        assertEquals(RunState.COMPLETED, store.runs.single().state)
        assertEquals(SendPhase.COMPLETED, engine.sendStateFor(conversation).value.phase)
        assertTrue(store.messages.any { it.content == "final answer" })
    }

    @Test
    fun `Continue is refused when the run is not parked on its budget`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val engine = engine(scope, BudgetFakeStore())
        val provider = ScriptedBudgetProvider(listOf(listOf(StreamEvent.TextDelta("done"), StreamEvent.Completed("stop"))))
        val accepted = engine.send(
            ConversationId("c1"),
            "hello",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
        ) as SendResult.Accepted

        assertEquals(ToolContinuation.NOT_WAITING_FOR_TOOL, engine.continueAfterBudget(accepted.runId))
        assertEquals(ToolContinuation.UNKNOWN_RUN, engine.continueAfterBudget(RunId("missing")))
    }

    @Test
    fun `Stop mid round writes a synthetic result for every pending tool call`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val store = BudgetFakeStore()
        val engine = engine(scope, store)
        val provider = ScriptedBudgetProvider(
            listOf(
                listOf(
                    toolCall("a"),
                    StreamEvent.ToolCallRequested("b", "file_read", """{"path":"x"}"""),
                    StreamEvent.Completed("tool_calls"),
                ),
            ),
        )
        val conversation = ConversationId("c1")

        engine.send(
            conversation,
            "read two things",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = GenerationOptions(tools = mapOf("web_search" to "{}", "file_read" to "{}")),
        )
        advanceUntilIdle()
        assertEquals(RunState.WAITING_FOR_TOOL, engine.overlayFor(conversation).value?.state)

        engine.stop(conversation)
        advanceUntilIdle()

        assertEquals(RunState.CANCELLED, store.runs.single().state)
        assertEquals("one synthetic result per dangling tool_use", listOf("a", "b"), store.abandoned.map { it.callId })
        assertTrue(store.abandoned.all { it.isError })
        assertEquals(GenerationEngine.STOPPED_TOOL_OUTPUT, store.abandoned.first().output)
    }

    @Test
    fun `a normal stream never consumes more than its budget and completes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val store = BudgetFakeStore()
        val engine = engine(scope, store)
        val provider = ScriptedBudgetProvider(listOf(listOf(StreamEvent.TextDelta("hi"), StreamEvent.Completed("stop"))))
        val accepted = engine.send(
            ConversationId("c1"),
            "hello",
            provider,
            ProviderCredential("k"),
            ModelId("m"),
            options = GenerationOptions(iterationBudgetSteps = 24),
        ) as SendResult.Accepted
        advanceUntilIdle()

        assertEquals("one provider round for one answer", 1, provider.calls)
        assertEquals(RunState.COMPLETED, store.runs.single().state)
        assertTrue(accepted.runId.value.isNotEmpty())
    }
}
