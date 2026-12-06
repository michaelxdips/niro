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

/**
 * Wiring proof: the engine reaches durable text through the checkpoint writer and never writes a
 * snapshot after the terminal row. Unit tests for the writer alone would not catch a settle path that
 * lets an older snapshot land on top of the finalized answer.
 */
class StreamingCheckpointDurabilityTest {

    private class RecordingStore(private val acceptChunks: Boolean = true) : RunStore {
        val events = mutableListOf<String>()
        val messages = mutableListOf<Message>()
        val runs = mutableListOf<Run>()

        override suspend fun appendUserMessage(message: Message) {
            if (messages.none { it.id == message.id }) messages += message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            runs += run
            messages += assistantPlaceholder
        }

        override suspend fun writeChunk(
            messageId: MessageId,
            runId: RunId,
            content: String,
            reasoning: String?,
        ): Boolean {
            if (!acceptChunks) {
                events += "chunk-refused:$content"
                return false
            }
            val run = runs.firstOrNull { it.id == runId } ?: return false
            if (run.state.isTerminal) return false
            val index = messages.indexOfFirst { it.id == messageId }
            if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
            messages[index] = messages[index].copy(content = content, reasoning = reasoning)
            events += "chunk:$content"
            return true
        }

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
            val index = messages.indexOfFirst { it.id == run.assistantMessageId }
            if (index < 0 || messages[index].finalizedAtEpochMs != null) return false
            messages[index] = messages[index].copy(content = content, reasoning = reasoning, finalizedAtEpochMs = atEpochMs)
            runs[runs.indexOfFirst { it.id == run.id }] = run
            events += "finalize:$content"
            return true
        }

        override suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long) {
            runs[runs.indexOfFirst { it.id == run.id }] = run
            val index = messages.indexOfFirst { it.id == run.assistantMessageId }
            if (index >= 0 && messages[index].finalizedAtEpochMs == null) {
                messages[index] = messages[index].copy(finalizedAtEpochMs = atEpochMs)
            }
            events += "settle:${run.state}"
        }

        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0
    }

    private class ScriptedProvider(
        private val events: List<StreamEvent>,
        private val gate: CompletableDeferred<Unit>? = null,
    ) : LlmProvider {
        override val id = ProviderId("fake")
        override fun knownModels() = listOf(ModelDescriptor(ModelId("m"), "M"))
        override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())
        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            gate?.await()
            events.forEach { emit(it) }
        }
    }

    private fun engine(store: RunStore, testScope: kotlinx.coroutines.test.TestScope) =
        GenerationEngine(
            store,
            CoroutineScope(StandardTestDispatcher(testScope.testScheduler)),
            clock = { 1_000L },
            newId = object : () -> String {
                private var n = 0
                override fun invoke(): String = "id${n++}"
            },
        )

    @Test
    fun `final text is durable before finalize and no snapshot follows it`() = runTest {
        val store = RecordingStore()
        val engine = engine(store, this)
        val provider = ScriptedProvider(
            listOf(StreamEvent.TextDelta("he"), StreamEvent.TextDelta("llo"), StreamEvent.Completed("stop")),
        )

        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()

        val finalizeIndex = store.events.indexOfFirst { it.startsWith("finalize:") }
        assertTrue("finalize must run", finalizeIndex >= 0)
        assertEquals("finalize:hello", store.events[finalizeIndex])
        // Barrier evidence: the last snapshot written before the terminal row already holds the answer.
        assertEquals("chunk:hello", store.events.take(finalizeIndex).last { it.startsWith("chunk:") })
        assertTrue(store.events.drop(finalizeIndex + 1).none { it.startsWith("chunk:") })
        assertEquals("hello", store.messages.first { it.role == MessageRole.ASSISTANT }.content)
    }

    @Test
    fun `stop keeps the partial text durable before the run is settled`() = runTest {
        val store = RecordingStore()
        val engine = engine(store, this)
        val midStream = CompletableDeferred<Unit>()
        val provider = object : LlmProvider {
            override val id = ProviderId("fake")
            override fun knownModels() = listOf(ModelDescriptor(ModelId("m"), "M"))
            override suspend fun listModels(credential: ProviderCredential) =
                Result.success(emptyList<ModelDescriptor>())

            override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
                emit(StreamEvent.TextDelta("partial"))
                midStream.await()
                emit(StreamEvent.TextDelta(" tail"))
                emit(StreamEvent.Completed("stop"))
            }
        }

        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()
        engine.stop()
        advanceUntilIdle()

        val settleIndex = store.events.indexOfFirst { it.startsWith("settle:") }
        assertTrue("settle must run", settleIndex >= 0)
        assertEquals("chunk:partial", store.events.take(settleIndex).last { it.startsWith("chunk:") })
    }

    @Test
    fun `a degraded checkpoint write still finalizes the full answer and reports it`() = runTest {
        val store = RecordingStore(acceptChunks = false)
        val engine = engine(store, this)
        val provider = ScriptedProvider(
            listOf(StreamEvent.TextDelta("he"), StreamEvent.TextDelta("llo"), StreamEvent.Completed("stop")),
        )

        engine.send(ConversationId("c"), "hi", provider, ProviderCredential("k"), ModelId("m"))
        advanceUntilIdle()

        // Intermediate durability failed, but the terminal row must still carry the whole answer.
        assertEquals("hello", store.messages.first { it.role == MessageRole.ASSISTANT }.content)
        assertEquals("finalize:hello", store.events.last { it.startsWith("finalize:") })
        assertTrue(engine.lastError.value is GenerationError.Persistence)
    }
}
