package com.niro.chat.viewmodel

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CompareChoiceLoadingTest {
    @Test
    fun choiceFailureCanBeRetriedWithoutDroppingThePrompt() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val choices = listOf(CompareChoice("p", "a", "A"), CompareChoice("p", "b", "B"))
            val retry = CompletableDeferred<List<CompareChoice>>()
            var reads = 0
            val viewModel = CompareViewModel(
                loadChoices = {
                    if (++reads == 1) throw IOException("Read failed")
                    retry.await()
                },
                buildLane = { _, _, _ -> error("Choice loading must not start lanes") },
                onWinner = { error("Choice loading must not commit a winner") },
            )
            assertTrue(viewModel.state.value.choicesLoadFailed)
            assertFalse(viewModel.state.value.loading)
            assertNull(viewModel.state.value.message)
            viewModel.changePrompt("Keep this draft")

            viewModel.refresh()
            assertTrue(viewModel.state.value.loading)
            assertFalse(viewModel.state.value.choicesLoadFailed)
            retry.complete(choices)

            val current = viewModel.state.value
            assertFalse(current.choicesLoadFailed)
            assertFalse(current.loading)
            assertEquals(choices, current.choices)
            assertEquals("Keep this draft", current.prompt)
            assertTrue(current.canStart)
            assertEquals(2, reads)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
