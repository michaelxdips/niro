package com.niro.provider.cloud

import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ProviderId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cancellation is the only stop mechanism, and it must never surface as a provider failure. */
class CancellationTest {

    private val credential = ProviderCredential("sk-cancel-secret")

    private val neverStreams = SseTransport { flow { awaitCancellation() } }

    @Test
    fun `cancelling collection stops every protocol without emitting a failure`() = runTest {
        val providers: List<LlmProvider> = listOf(
            OpenAiCompatibleProvider(id = ProviderId("openai"), baseUrl = "https://api.example.test/v1", transport = neverStreams),
            OpenAiResponsesProvider(id = ProviderId("responses"), baseUrl = "https://api.example.test/v1", transport = neverStreams),
            AnthropicProvider(id = ProviderId("anthropic"), baseUrl = "https://api.example.test/v1", transport = neverStreams),
            GeminiProvider(id = ProviderId("google"), baseUrl = "https://generativelanguage.test", transport = neverStreams),
        )

        providers.forEach { provider ->
            val events = mutableListOf<StreamEvent>()
            val job = launch { provider.stream(request(), credential).collect { events += it } }
            yield()
            job.cancelAndJoin()

            assertTrue(events.none { it is StreamEvent.Failed })
            assertTrue(job.isCancelled)
        }
    }
}
