package com.niro.chat.tools

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import com.niro.core.presentation.GenerationEngine
import com.niro.core.presentation.RunStore
import com.niro.core.presentation.SendResult
import com.niro.core.presentation.ToolContinuation
import com.niro.core.tools.StaticToolAuthorization
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolRoundDriver
import com.niro.core.tools.ToolRoundOutcome
import com.niro.core.tools.ToolRoundRunner
import com.niro.core.tools.ToolTier
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole point of the harness, proven without a device, a provider key or a network: a provider
 * asks for a tool, the gate allows it, the tool runs, the result goes back, and the Run finishes
 * with the model's second answer durable in the store.
 */
class ToolLoopIntegrationTest {

    @Test
    fun `a tool round completes and the final answer is durable`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = InMemoryRunStore()
        val engine = GenerationEngine(
            store = store,
            scope = scope,
            clock = { System.currentTimeMillis() },
            newId = { "id-${counter.incrementAndGet()}" },
        )
        val echo = EchoTool()
        val registry = ToolRegistry().apply { register(echo) }
        val runner = ToolRoundRunner(
            registry = registry,
            authorization = StaticToolAuthorization(mapOf("echo" to ToolTier.READ_ONLY)),
            executor = ToolExecutor(),
        )
        val driver = ToolRoundDriver(runner)
        val conversation = ConversationId("conv-1")
        val provider = TwoRoundProvider()

        val trace = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pump = scope.launch {
            engine.overlayFor(conversation).filterNotNull().collect { overlay ->
                trace += "${overlay.state}/${overlay.pendingToolCalls.size}"
                if (overlay.state != RunState.WAITING_FOR_TOOL) return@collect
                val outcome = driver.onWaitingForTool(overlay.runId, overlay.pendingToolCalls)
                trace += "outcome=${outcome::class.simpleName}"
                if (outcome is ToolRoundOutcome.Produced) {
                    val resumed = engine.continueWithToolResults(RunId(outcome.runId), outcome.results)
                    trace += "resumed=$resumed"
                }
            }
        }

        try {
            val send = engine.send(
                conversationId = conversation,
                text = "please echo hi",
                provider = provider,
                credential = ProviderCredential("test"),
                modelId = ModelId("m"),
                options = com.niro.core.contracts.GenerationOptions(
                    tools = registry.schemas(),
                ),
            )
            assertTrue("send must be accepted, got $send", send is SendResult.Accepted)

            withTimeout(10_000) {
                // The assistant placeholder exists (empty) from the first byte, so waiting on
                // content being non-null would pass immediately. Wait for the Run to actually settle.
                while (store.terminalState() != RunState.COMPLETED) delay(20)
            }

            assertEquals("the tool must run exactly once", 1, echo.executions.get())
            assertEquals("done: echo said hi", store.finalContent())
            assertEquals(2, provider.calls.get())
            assertTrue("the provider must have received the tool result", provider.sawToolResults)
            assertEquals(RunState.COMPLETED, store.terminalState())
        } finally {
            pump.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a refused tool round still lets the Run finish`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = InMemoryRunStore()
        val engine = GenerationEngine(store, scope, { 0L }, { "id-${counter.incrementAndGet()}" })
        val echo = EchoTool()
        val registry = ToolRegistry().apply { register(echo) }
        // DENIED: the registry knows the tool, the policy forbids it.
        val runner = ToolRoundRunner(
            registry,
            StaticToolAuthorization(mapOf("echo" to ToolTier.DENIED)),
            ToolExecutor(),
        )
        val driver = ToolRoundDriver(runner)
        val conversation = ConversationId("conv-2")
        val provider = TwoRoundProvider()

        val pump = scope.launch {
            engine.overlayFor(conversation).filterNotNull().collect { overlay ->
                if (overlay.state != RunState.WAITING_FOR_TOOL) return@collect
                val outcome = driver.onWaitingForTool(overlay.runId, overlay.pendingToolCalls)
                if (outcome is ToolRoundOutcome.Produced) {
                    engine.continueWithToolResults(RunId(outcome.runId), outcome.results)
                }
            }
        }

        try {
            engine.send(conversation, "forbidden", provider, ProviderCredential("t"), ModelId("m"))
            withTimeout(10_000) { while (store.terminalState() != RunState.COMPLETED) delay(20) }

            assertEquals("a denied tool must not execute", 0, echo.executions.get())
            assertTrue("the model must be told the tool was denied", provider.lastToolOutput.contains("denied"))
            assertEquals(RunState.COMPLETED, store.terminalState())
        } finally {
            pump.cancel()
            scope.cancel()
        }
    }

    private val counter = AtomicInteger()

    private class EchoTool : ToolProvider {
        val executions = AtomicInteger()
        override val name = "echo"
        override val description = "Echo text back."
        override fun parametersSchema(): String = """{"type":"object","properties":{"text":{"type":"string"}}}"""
        override suspend fun execute(argumentsJson: String): ToolResult {
            executions.incrementAndGet()
            return ToolResult.Success("echo said hi")
        }
    }

    /** First request asks for a tool; the second must carry the result. */
    private class TwoRoundProvider : LlmProvider {
        val calls = AtomicInteger()
        @Volatile var sawToolResults = false
        @Volatile var lastToolOutput = ""

        override val id = ProviderId("fake")

        override fun knownModels(): List<ModelDescriptor> =
            listOf(ModelDescriptor(ModelId("m"), "Fake", supportsTools = true))

        override suspend fun listModels(credential: ProviderCredential) = Result.success(knownModels())

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            val call = calls.incrementAndGet()
            if (call == 1) {
                emit(StreamEvent.ToolCallRequested("c1", "echo", """{"text":"hi"}"""))
                emit(StreamEvent.Completed("tool_calls"))
            } else {
                sawToolResults = request.toolResults.isNotEmpty()
                lastToolOutput = request.toolResults.firstOrNull()?.output.orEmpty()
                emit(StreamEvent.TextDelta("done: " + lastToolOutput))
                emit(StreamEvent.Completed("stop"))
            }
        }
    }

    private class InMemoryRunStore : RunStore {
        private val messages = mutableMapOf<MessageId, Message>()
        private val runs = mutableMapOf<RunId, Run>()
        private var userText = ""
        private var assistantId: MessageId? = null

        fun finalContent(): String? = assistantId?.let { messages[it]?.content }
        fun terminalState(): RunState? = runs.values.maxByOrNull { it.startedAtEpochMs }?.state

        override suspend fun appendUserMessage(message: Message) {
            userText = message.content
            messages[message.id] = message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            runs[run.id] = run
            assistantId = run.assistantMessageId
            messages[run.assistantMessageId] = assistantPlaceholder
        }

        override suspend fun writeChunk(
            messageId: MessageId,
            runId: RunId,
            content: String,
            reasoning: String?,
        ): Boolean {
            val existing = messages[messageId] ?: return false
            messages[messageId] = existing.copy(content = content, reasoning = reasoning)
            return true
        }

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
            val existing = messages[run.assistantMessageId] ?: return false
            messages[run.assistantMessageId] = existing.copy(content = content, finalizedAtEpochMs = atEpochMs)
            runs[run.id] = run.copy(state = RunState.COMPLETED)
            return true
        }

        override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
            runs[run.id] = run.copy(state = RunState.FAILED)
        }

        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0

        override suspend fun markWaitingForTool(run: Run) {
            runs[run.id] = run
        }

        override suspend fun findRun(runId: RunId): Run? = runs[runId]

        override suspend fun findMessage(messageId: MessageId): Message? = messages[messageId]
    }
}
