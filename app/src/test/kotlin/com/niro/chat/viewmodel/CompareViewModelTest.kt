package com.niro.chat.viewmodel

import com.niro.chat.data.compare.CompareLane
import com.niro.chat.data.compare.CompareLaneStatus
import com.niro.chat.data.compare.CompareState
import com.niro.chat.data.compare.CompareWinner
import com.niro.chat.data.compare.requireCompareDestination
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The arena's contract: fewer than two models is a sentence instead of a dead button, two lanes
 * stream independently, a failed side cannot be picked, and a picked winner is handed over exactly
 * once with the text that was on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompareViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeProvider(
        id: String,
        private val events: List<StreamEvent>,
    ) : LlmProvider {
        override val id = ProviderId(id)

        override fun knownModels(): List<ModelDescriptor> = listOf(ModelDescriptor(ModelId("$id-model"), "$id model"))

        override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
            Result.success(knownModels())

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> =
            flow { events.forEach { emit(it) } }
    }

    private fun answer(text: String) = listOf(
        StreamEvent.TextDelta(text),
        StreamEvent.Usage(inputTokens = 3, outputTokens = 5),
        StreamEvent.Completed(stopReason = "stop"),
    )

    private val choices = listOf(
        CompareChoice("one", "m-one", "First model"),
        CompareChoice("two", "m-two", "Second model"),
        CompareChoice("broken", "m-broken", "Unusable model"),
        CompareChoice("fail", "m-fail", "Failing model"),
    )

    private fun providers(): Map<String, LlmProvider> = mapOf(
        "one" to FakeProvider("one", answer("first answer")),
        "two" to FakeProvider("two", answer("second answer")),
        "fail" to FakeProvider("fail", listOf(StreamEvent.Failed(com.niro.core.contracts.GenerationError.BadRequest("nope")))),
    )

    private fun viewModel(
        available: List<CompareChoice> = choices,
        winners: MutableList<CompareWinner> = mutableListOf(),
        persistWinner: suspend (CompareWinner) -> Unit = { winners += it },
    ): CompareViewModel {
        val byId = providers()
        return CompareViewModel(
            loadChoices = { available },
            buildLane = { id, label, choice ->
                byId[choice.providerId]?.let { provider ->
                    CompareLane(
                        id = id,
                        label = label,
                        provider = provider,
                        modelId = ModelId(choice.modelId),
                        credential = ProviderCredential("key"),
                    )
                }
            },
            onWinner = persistWinner,
        )
    }

    @Test
    fun `the availability sentence names what is missing`() {
        assertTrue(modelAvailabilityMessage(emptyList())!!.contains("No models are configured"))
        val single = modelAvailabilityMessage(choices.take(1))!!
        assertTrue(single.contains("Only one model"))
        assertTrue(single.contains("First model"))
        assertNull(modelAvailabilityMessage(choices))
    }

    @Test
    fun `no models leaves the arena unable to start and says why`() = runTest {
        val viewModel = viewModel(available = emptyList())
        val state = viewModel.state.value
        assertEquals(0, state.choices.size)
        assertFalse(state.canStart)
        assertTrue(state.message!!.contains("No models are configured"))
    }

    @Test
    fun `one model is refused instead of offering an empty second picker`() = runTest {
        val viewModel = viewModel(available = choices.take(1))
        assertTrue(viewModel.state.value.message!!.contains("Only one model"))
        assertFalse(viewModel.state.value.canStart)
    }

    @Test
    fun `two models are picked by default and both lanes stream`() = runTest {
        val viewModel = viewModel()
        val initial = viewModel.state.value
        assertEquals(choices[0].id, initial.laneA)
        assertEquals(choices[1].id, initial.laneB)
        assertNull(initial.message)

        viewModel.changePrompt("Explain semaphores")
        viewModel.start()

        val lanes = viewModel.state.value.comparison.lanes
        assertEquals(2, lanes.size)
        assertEquals(listOf("Model A", "Model B"), lanes.map { it.label })
        assertEquals(listOf(CompareLaneStatus.COMPLETED, CompareLaneStatus.COMPLETED), lanes.map { it.status })
        assertEquals("first answer", lanes[0].text)
        assertEquals("second answer", lanes[1].text)
    }

    @Test
    fun `an unusable provider is reported before any lane starts`() = runTest {
        val viewModel = viewModel()
        viewModel.selectLaneB(choices.single { it.providerId == "broken" }.id)
        viewModel.changePrompt("Explain semaphores")

        viewModel.start()

        assertTrue(viewModel.state.value.comparison.lanes.isEmpty())
        assertTrue(viewModel.state.value.message!!.contains("provider that can send"))
        assertTrue(viewModel.state.value.messageIsError)
    }

    @Test
    fun `a failed side stays failed while the other completes`() = runTest {
        val viewModel = viewModel()
        viewModel.selectLaneB(choices.single { it.providerId == "fail" }.id)
        viewModel.changePrompt("Explain semaphores")
        viewModel.start()

        val lanes = viewModel.state.value.comparison.lanes
        assertEquals(CompareLaneStatus.COMPLETED, lanes[0].status)
        assertEquals(CompareLaneStatus.FAILED, lanes[1].status)
        assertTrue(viewModel.state.value.comparison.anyCompleted)
        assertFalse(lanes[1].isPickable)
    }

    @Test
    fun `continuing with model A hands exactly that answer to the conversation`() = runTest {
        val winners = mutableListOf<CompareWinner>()
        val viewModel = viewModel(winners = winners)
        viewModel.changePrompt("Explain semaphores")
        viewModel.start()

        viewModel.pickWinner("a")

        assertEquals(1, winners.size)
        assertEquals("first answer", winners.single().text)
        assertEquals("one", winners.single().providerId)
        assertEquals("a", viewModel.state.value.winner?.laneId)
        assertEquals("a", viewModel.state.value.comparison.winnerLaneId)
        assertNull(viewModel.state.value.winnerError)
    }

    @Test
    fun `a failed side cannot be continued with`() = runTest {
        val winners = mutableListOf<CompareWinner>()
        val viewModel = viewModel(winners = winners)
        viewModel.selectLaneB("fail")
        viewModel.changePrompt("Explain semaphores")
        viewModel.start()

        viewModel.pickWinner("b")

        assertTrue(winners.isEmpty())
        assertNull(viewModel.state.value.winner)
    }

    @Test
    fun `rapid alternate picks and reentry cannot write a second winner`() = runTest {
        val write = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        val writes = mutableListOf<String>()
        val viewModel = viewModel(persistWinner = {
            attempts += it.laneId
            write.await()
            writes += it.laneId
        })
        viewModel.changePrompt("Explain semaphores")
        viewModel.start()

        viewModel.pickWinner("a")
        val committing = viewModel.state.value
        assertEquals("a", committing.comparison.committingLaneId)
        assertNull(committing.winner)
        assertFalse(committing.comparison.canPickWinner("a"))
        assertFalse(committing.comparison.canPickWinner("b"))
        assertFalse(committing.canStart)
        assertTrue(writes.isEmpty())

        viewModel.pickWinner("b")
        viewModel.pickWinner("a")
        viewModel.start()
        assertEquals(listOf("a"), attempts)

        write.complete(Unit)
        assertEquals(listOf("a"), writes)
        assertEquals("a", viewModel.state.value.winner?.laneId)
        assertNull(viewModel.state.value.comparison.committingLaneId)
        assertFalse(viewModel.state.value.comparison.canPickWinner("b"))
        viewModel.refresh()
        viewModel.pickWinner("b")
        viewModel.pickWinner("a")
        assertEquals(listOf("a"), attempts)
    }

    @Test
    fun `missing blank or deleted destinations are rejected before writing`() = runTest {
        val lookups = mutableListOf<String>()
        val writes = mutableListOf<CompareWinner>()
        for (id in listOf(null, " ", "deleted")) {
            val viewModel = viewModel(persistWinner = { winner ->
                requireCompareDestination<String>(id) { requested ->
                    lookups += requested
                    null
                }
                writes += winner
            })
            viewModel.changePrompt("Explain semaphores")
            viewModel.start()
            viewModel.pickWinner("a")

            val rejected = viewModel.state.value
            assertEquals(CompareWinnerError.DESTINATION_UNAVAILABLE, rejected.winnerError)
            assertNull(rejected.winner)
            assertNull(rejected.comparison.committingLaneId)
            assertTrue(rejected.comparison.canPickWinner("a"))
            assertTrue(rejected.comparison.canPickWinner("b"))
        }
        assertEquals(listOf("deleted"), lookups)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a failed asynchronous write restores both picks and lets the other lane win`() = runTest {
        val failedWrite = CompletableDeferred<Unit>()
        val writes = mutableListOf<CompareWinner>()
        val viewModel = viewModel(persistWinner = { winner ->
            if (winner.laneId == "a") failedWrite.await()
            writes += winner
        })
        viewModel.changePrompt("Explain semaphores")
        viewModel.start()
        viewModel.pickWinner("a")

        failedWrite.completeExceptionally(IOException("Store full"))
        val failed = viewModel.state.value
        assertEquals(CompareWinnerError.WRITE_FAILED, failed.winnerError)
        assertNull(failed.winner)
        assertNull(failed.comparison.committingLaneId)
        assertTrue(failed.comparison.canPickWinner("a"))
        assertTrue(failed.comparison.canPickWinner("b"))
        assertTrue(writes.isEmpty())

        viewModel.pickWinner("b")
        assertEquals("b", writes.single().laneId)
        assertEquals("b", viewModel.state.value.winner?.laneId)
        assertNull(viewModel.state.value.winnerError)
    }

    @Test
    fun `start needs two different models and a prompt`() {
        val base = CompareUiState(
            choices = choices,
            laneA = "one",
            laneB = "two",
            prompt = "",
            loading = false,
        )
        assertFalse(base.canStart)
        assertFalse(base.copy(prompt = "hi", laneB = "one").canStart)
        assertTrue(base.copy(prompt = "hi").canStart)
        assertFalse(
            "a run in flight cannot start a second one",
            base.copy(
                prompt = "hi",
                comparison = CompareState(
                    lanes = listOf(
                        com.niro.chat.data.compare.CompareLaneState(
                            id = "a",
                            label = "Model A",
                            providerId = "one",
                            modelId = "m-one",
                            status = CompareLaneStatus.STREAMING,
                        ),
                    ),
                ),
            ).canStart,
        )
    }
}
