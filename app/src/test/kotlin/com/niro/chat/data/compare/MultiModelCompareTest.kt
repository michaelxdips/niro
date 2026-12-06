package com.niro.chat.data.compare

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parallel comparison: two panes stream independently, a failure on one side never reaches the other,
 * and the winner hand-off refuses a side that produced nothing usable.
 */
class MultiModelCompareTest {

    private class FakeProvider(
        id: String,
        private val events: List<StreamEvent> = emptyList(),
        private val throws: Throwable? = null,
        private val hangs: Boolean = false,
    ) : LlmProvider {
        override val id: ProviderId = ProviderId(id)

        override fun knownModels(): List<ModelDescriptor> = emptyList()

        override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
            Result.failure(UnsupportedOperationException("not used in compare"))

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            if (hangs) awaitCancellation()
            throws?.let { throw it }
            events.forEach { emit(it) }
        }
    }

    private fun request() = GenerationRequest(
        modelId = ModelId("placeholder"),
        messages = emptyList(),
        systemPrompt = null,
        temperature = null,
        maxOutputTokens = null,
    )

    private fun lane(
        id: String,
        label: String,
        provider: LlmProvider,
        model: String,
    ) = CompareLane(
        id = id,
        label = label,
        provider = provider,
        modelId = ModelId(model),
        credential = ProviderCredential("key-$id"),
    )

    @Test
    fun `both lanes stream into their own pane with their own usage`() = runTest {
        val left = FakeProvider(
            "openai",
            events = listOf(
                StreamEvent.TextDelta("Hello"),
                StreamEvent.TextDelta(", world"),
                StreamEvent.Usage(inputTokens = 11, outputTokens = 7),
                StreamEvent.Completed("stop"),
            ),
        )
        val right = FakeProvider(
            "groq",
            events = listOf(
                StreamEvent.TextDelta("Halo"),
                StreamEvent.Usage(inputTokens = 3, outputTokens = 2),
                StreamEvent.Completed("stop"),
            ),
        )
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "Left", left, "gpt-large"), lane("b", "Right", right, "llama-small")),
            baseRequest = request(),
        )

        session.await()

        val state = session.state.value
        assertTrue(state.isFinished)
        assertEquals("Hello, world", state.lane("a")!!.text)
        assertEquals("Halo", state.lane("b")!!.text)
        assertEquals(CompareLaneStatus.COMPLETED, state.lane("a")!!.status)
        assertEquals(CompareLaneStatus.COMPLETED, state.lane("b")!!.status)
        assertEquals("openai", state.lane("a")!!.providerId)
        assertEquals("gpt-large", state.lane("a")!!.modelId)
        assertEquals(11, state.lane("a")!!.inputTokens)
        assertEquals(7, state.lane("a")!!.outputTokens)
        assertEquals("Halo", state.lane("b")!!.text)
    }

    @Test
    fun `a provider that throws leaves the other lane streaming to completion`() = runTest {
        val broken = FakeProvider("broken", throws = IllegalStateException("socket closed"))
        val healthy = FakeProvider(
            "healthy",
            events = listOf(StreamEvent.TextDelta("answer"), StreamEvent.Completed("stop")),
        )
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "Broken", broken, "m1"), lane("b", "Healthy", healthy, "m2")),
            baseRequest = request(),
        )

        session.await()

        val state = session.state.value
        assertEquals(CompareLaneStatus.FAILED, state.lane("a")!!.status)
        assertEquals("IllegalStateException", state.lane("a")!!.errorKind)
        assertEquals("", state.lane("a")!!.text)
        assertEquals(CompareLaneStatus.COMPLETED, state.lane("b")!!.status)
        assertEquals("answer", state.lane("b")!!.text)
    }

    @Test
    fun `a failed event only fails its own lane and keeps its retryable flag`() = runTest {
        val limited = FakeProvider(
            "limited",
            events = listOf(StreamEvent.Failed(GenerationError.RateLimited("slow down", retryAfterSeconds = 30))),
        )
        val healthy = FakeProvider(
            "healthy",
            events = listOf(StreamEvent.TextDelta("ok"), StreamEvent.Completed("stop")),
        )
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "Limited", limited, "m1"), lane("b", "Healthy", healthy, "m2")),
            baseRequest = request(),
        )

        session.await()

        val state = session.state.value
        assertEquals(CompareLaneStatus.FAILED, state.lane("a")!!.status)
        assertEquals("RateLimited", state.lane("a")!!.errorKind)
        assertEquals(true, state.lane("a")!!.retryable)
        assertEquals(CompareLaneStatus.COMPLETED, state.lane("b")!!.status)
    }

    @Test
    fun `a stream that ends without a terminal event is an incomplete failure`() = runTest {
        val silent = FakeProvider("silent", events = listOf(StreamEvent.TextDelta("partial")))
        val healthy = FakeProvider(
            "healthy",
            events = listOf(StreamEvent.TextDelta("done"), StreamEvent.Completed("stop")),
        )
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "Silent", silent, "m1"), lane("b", "Healthy", healthy, "m2")),
            baseRequest = request(),
        )

        session.await()

        val state = session.state.value
        assertEquals(CompareLaneStatus.FAILED, state.lane("a")!!.status)
        assertEquals("IncompleteStream", state.lane("a")!!.errorKind)
        assertEquals("partial", state.lane("a")!!.text)
        assertEquals(CompareLaneStatus.COMPLETED, state.lane("b")!!.status)
    }

    @Test
    fun `a failed lane cannot be picked and the completed lane carries the continuation`() = runTest {
        val broken = FakeProvider("broken", throws = IllegalStateException("boom"))
        val healthy = FakeProvider(
            "healthy",
            events = listOf(StreamEvent.TextDelta("the winner"), StreamEvent.Completed("stop")),
        )
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "Broken", broken, "m1"), lane("b", "Healthy", healthy, "m2")),
            baseRequest = request(),
        )
        session.await()

        assertNull(session.beginWinnerCommit("a"))
        assertNull("a refused pick must not be recorded", session.state.value.winnerLaneId)

        val winner = session.beginWinnerCommit("b")!!

        assertEquals("b", winner.laneId)
        assertEquals("healthy", winner.providerId)
        assertEquals("m2", winner.modelId)
        assertEquals("the winner", winner.text)
        assertEquals("b", session.state.value.committingLaneId)
        assertNull(session.state.value.winnerLaneId)
        session.finishWinnerCommit(winner, saved = true)
        assertEquals("b", session.state.value.winnerLaneId)
        assertNull(session.beginWinnerCommit("b"))
    }

    @Test
    fun `simultaneous reservations on different lanes accept only one`() = runTest {
        val provider = FakeProvider("p", events = listOf(StreamEvent.TextDelta("answer"), StreamEvent.Completed("stop")))
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "A", provider, "m1"), lane("b", "B", provider, "m2")),
            baseRequest = request(),
        )
        session.await()
        val start = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) { start.await(); session.beginWinnerCommit("a") }
        val second = async(Dispatchers.Default) { start.await(); session.beginWinnerCommit("b") }
        start.complete(Unit)

        val accepted = listOfNotNull(first.await(), second.await()).single()
        assertEquals(accepted.laneId, session.state.value.committingLaneId)
        assertNull(session.state.value.winnerLaneId)
        session.finishWinnerCommit(accepted, saved = true)
        assertEquals(accepted.laneId, session.state.value.winnerLaneId)
        assertNull(session.beginWinnerCommit("a"))
        assertNull(session.beginWinnerCommit("b"))
    }

    @Test
    fun `an unknown lane id is refused`() = runTest {
        val provider = FakeProvider("p", events = listOf(StreamEvent.Completed("stop")))
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "A", provider, "m1"), lane("b", "B", provider, "m2")),
            baseRequest = request(),
        )
        session.await()

        assertNull(session.beginWinnerCommit("missing"))
        assertNull(session.state.value.winnerLaneId)
    }

    @Test
    fun `cancel marks every unfinished lane immediately and finishes the session`() = runTest {
        val hanging = FakeProvider("hang", hangs = true)
        val session = MultiModelCompare(backgroundScope).compare(
            lanes = listOf(lane("a", "A", hanging, "m1"), lane("b", "B", hanging, "m2")),
            baseRequest = request(),
        )

        session.cancel()
        session.await()

        val state = session.state.value
        assertTrue(state.isFinished)
        assertTrue(state.lanes.all { it.status == CompareLaneStatus.CANCELLED })
        assertFalse(state.anyCompleted)
    }

    @Test
    fun `a comparison refuses fewer than two lanes or duplicate ids`() {
        val provider = FakeProvider("p", events = listOf(StreamEvent.Completed("stop")))
        val single = runCatching {
            MultiModelCompare(TestScopeHolder.scope).compare(
                lanes = listOf(lane("a", "A", provider, "m1")),
                baseRequest = request(),
            )
        }
        assertTrue(single.exceptionOrNull() is IllegalArgumentException)

        val duplicate = runCatching {
            MultiModelCompare(TestScopeHolder.scope).compare(
                lanes = listOf(lane("a", "A", provider, "m1"), lane("a", "B", provider, "m2")),
                baseRequest = request(),
            )
        }
        assertTrue(duplicate.exceptionOrNull() is IllegalArgumentException)
    }

    /**
     * A scope for the argument-validation test, which never starts a lane. Creating it with a plain
     * `CoroutineScope` keeps that test out of the scheduler and therefore independent of ordering.
     */
    private object TestScopeHolder {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    }
}
