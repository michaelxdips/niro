package com.niro.core.presentation

import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.BranchId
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Wave2RecoveryAndQueueTest {

    private class FailingQueueStore : RunStore {
        val messages = mutableListOf<Message>()
        val runs = mutableListOf<Run>()
        val queued = mutableListOf<QueuedTurnRecord>()
        var failAppendOnText: String? = null
        var failBeginRunOnCount: Int? = null

        override suspend fun appendUserMessage(message: Message) {
            if (failAppendOnText != null && message.content == failAppendOnText) {
                throw IllegalStateException("simulated storage refusal")
            }
            messages += message
        }

        override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
            val target = failBeginRunOnCount
            if (target != null && runs.size + 1 == target) {
                throw IllegalStateException("simulated beginRun refusal")
            }
            runs += run
            messages += assistantPlaceholder
        }

        override suspend fun writeChunk(
            messageId: MessageId,
            runId: RunId,
            content: String,
            reasoning: String?,
        ): Boolean = true

        override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
            runs.replaceAll { if (it.id == run.id) run else it }
            return true
        }

        override suspend fun settleFailure(run: Run, error: com.niro.core.contracts.GenerationError, atEpochMs: Long) {
            runs.replaceAll { if (it.id == run.id) run else it }
        }

        override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0
        override suspend fun persistQueuedTurn(turn: QueuedTurnRecord) {
            queued += turn
        }
        override suspend fun queuedTurns(conversationId: ConversationId): List<QueuedTurnRecord> =
            queued.filter { it.conversationId == conversationId }
        override suspend fun removeQueuedTurn(clientId: String) {
            queued.removeAll { it.clientId == clientId }
        }
    }

    private fun scriptedProvider(gates: Map<Int, CompletableDeferred<Unit>> = emptyMap()): LlmProvider =
        object : LlmProvider {
            override val id = ProviderId("p")
            var index = 0
            override fun knownModels(): List<ModelDescriptor> = emptyList()
            override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())
            override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
                val i = index++
                gates[i]?.await()
                emit(StreamEvent.TextDelta("ans-$i"))
                emit(StreamEvent.Completed("stop"))
            }
        }

    @Test
    fun `drainQueue preserves durable queued record when admitDirect storage fails`() = runTest {
        val store = FailingQueueStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var seq = 0
        val engine = GenerationEngine(
            store = store,
            scope = CoroutineScope(dispatcher),
            clock = { 1_000L + seq },
            newId = { "id-${++seq}" },
        )
        val conv = ConversationId("c1")
        val gate0 = CompletableDeferred<Unit>()
        val provider = scriptedProvider(mapOf(0 to gate0))

        engine.sendOrQueue(conv, "first", provider, ProviderCredential("k"), ModelId("m"))
        engine.sendOrQueue(conv, "queued-will-fail", provider, ProviderCredential("k"), ModelId("m"), queueIfBusy = true)
        assertEquals(1, store.queued.size)

        store.failAppendOnText = "queued-will-fail"
        gate0.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            "queued record must remain durable when admission storage fails",
            listOf("queued-will-fail"),
            store.queued.map { it.text },
        )
    }

    @Test
    fun `restoreQueuedTurns keeps durable record intact when admission fails`() = runTest {
        val store = FailingQueueStore()
        store.queued += QueuedTurnRecord("q1", ConversationId("c1"), "restore-fail", null, 5L)
        store.failBeginRunOnCount = 1

        val dispatcher = StandardTestDispatcher(testScheduler)
        var seq = 0
        val engine = GenerationEngine(
            store = store,
            scope = CoroutineScope(dispatcher),
            clock = { 1_000L + seq },
            newId = { "id-${++seq}" },
        )
        engine.restoreQueuedTurns(
            conversationId = ConversationId("c1"),
            provider = scriptedProvider(),
            credential = ProviderCredential("k"),
            modelId = ModelId("m"),
        )
        advanceUntilIdle()

        assertEquals(
            "failed restore admission must not drop the queued record",
            listOf("restore-fail"),
            store.queued.map { it.text },
        )
    }

    @Test
    fun `stopRun targets exact runId and ignores stale runIds even when another run is active`() = runTest {
        val store = FailingQueueStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var seq = 0
        val engine = GenerationEngine(
            store = store,
            scope = CoroutineScope(dispatcher),
            clock = { 1_000L + seq },
            newId = { "id-${++seq}" },
        )
        val conv = ConversationId("c1")
        val gateB = CompletableDeferred<Unit>()
        val provider = scriptedProvider(mapOf(1 to gateB))

        val first = engine.sendOrQueue(conv, "turn A", provider, ProviderCredential("k"), ModelId("m")) as SendAdmission.Direct
        advanceUntilIdle()

        val second = engine.sendOrQueue(conv, "turn B", provider, ProviderCredential("k"), ModelId("m")) as SendAdmission.Direct
        assertEquals(second.runId, engine.activeRunIdFor(conv))

        // Late stop action belonging to run A arrives after run B started.
        assertFalse(engine.stopRun(first.runId))
        assertEquals("run B must remain active after stale run A stop", second.runId, engine.activeRunIdFor(conv))

        // Stopping run B by its exact runId settles run B as CANCELLED.
        assertTrue(engine.stopRun(second.runId))
        advanceUntilIdle()
        assertEquals(RunState.CANCELLED, store.runs.first { it.id == second.runId }.state)
    }
}
