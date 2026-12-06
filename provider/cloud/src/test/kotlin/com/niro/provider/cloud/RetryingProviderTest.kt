package com.niro.provider.cloud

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decorator is only worth having if it is actually reached from the call path, so these tests go
 * through [LlmProvider.stream] rather than calling the operator directly.
 */
class RetryingProviderTest {

    private fun request() = GenerationRequest(
        modelId = ModelId("m"),
        messages = listOf(
            Message(
                id = MessageId("m1"),
                conversationId = ConversationId("c1"),
                parentMessageId = null,
                branchId = com.niro.core.model.BranchId("b1"),
                role = MessageRole.USER,
                content = "hi",
                createdAtEpochMs = 0,
            ),
        ),
        systemPrompt = null,
        temperature = null,
        maxOutputTokens = null,
    )

    private class FlakyProvider(
        private val failuresBeforeSuccess: Int,
        private val emitTextBeforeFailing: Boolean = false,
    ) : LlmProvider {
        var calls = 0
        override val id = ProviderId("flaky")
        override fun knownModels() = listOf(ModelDescriptor(ModelId("m"), "M"))
        override suspend fun listModels(credential: ProviderCredential) = Result.success(knownModels())

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
            calls++
            if (emitTextBeforeFailing) emit(StreamEvent.TextDelta("partial"))
            if (calls <= failuresBeforeSuccess) {
                emit(StreamEvent.Failed(GenerationError.ServerError(503, "unavailable")))
            } else {
                emit(StreamEvent.TextDelta("ok"))
                emit(StreamEvent.Completed("stop"))
            }
        }
    }

    @Test
    fun `a retryable failure before any output is retried`() = runTest {
        val provider = FlakyProvider(failuresBeforeSuccess = 1)
        val decorated = RetryingProvider(provider, RetryPolicy(maxAttempts = 3, initialDelayMs = 0))

        val events = decorated.stream(request(), ProviderCredential("k")).toList()

        assertEquals("the provider must be called twice", 2, provider.calls)
        assertTrue(events.any { it is StreamEvent.Completed })
        assertEquals(1, events.count { it is StreamEvent.TextDelta })
    }

    @Test
    fun `a failure after output is not retried`() = runTest {
        val provider = FlakyProvider(failuresBeforeSuccess = 5, emitTextBeforeFailing = true)
        val decorated = RetryingProvider(provider, RetryPolicy(maxAttempts = 3, initialDelayMs = 0))

        val events = decorated.stream(request(), ProviderCredential("k")).toList()

        assertEquals("partial output must never be replayed", 1, provider.calls)
        assertTrue(events.any { it is StreamEvent.Failed })
        assertEquals(1, events.count { it is StreamEvent.TextDelta })
    }

    @Test
    fun `the decorator does not change identity or capabilities`() {
        val provider = FlakyProvider(failuresBeforeSuccess = 0)
        val decorated = RetryingProvider(provider)

        assertEquals(provider.id, decorated.id)
        assertEquals(provider.knownModels(), decorated.knownModels())
        assertEquals(provider.capabilities(), decorated.capabilities())
    }
}
