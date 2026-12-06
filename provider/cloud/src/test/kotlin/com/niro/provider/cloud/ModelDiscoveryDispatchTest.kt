package com.niro.provider.cloud

import com.niro.core.contracts.ProviderCredential
import com.niro.core.model.ProviderId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device regression: `GET /models` from the provider screen crashed with
 * `NetworkOnMainThreadException`, because the discovery transport is blocking and every adapter ran
 * it on the caller's dispatcher (main, from `ProvidersViewModel.discoverModels`).
 *
 * This test fails as soon as one adapter forgets to hop off the calling thread; it does not need an
 * Android device because it asserts the thread, which is the actual cause.
 */
class ModelDiscoveryDispatchTest {

    private fun stub(body: String, seen: MutableList<Thread>) = JsonHttpTransport { _, _ ->
        seen += Thread.currentThread()
        JsonHttpResponse(status = 200, body = body)
    }

    @Test
    fun `discovery never runs the blocking transport on the caller thread`() = runTest {
        val caller = Thread.currentThread()
        val seen = mutableListOf<Thread>()
        val credential = ProviderCredential("fixture-key")
        val openAiBody = """{"data":[{"id":"gpt-4.1-mini"}]}"""
        val geminiBody = """{"models":[{"name":"models/gemini-2.0","displayName":"Gemini 2.0"}]}"""

        val results = listOf(
            "openai" to OpenAiCompatibleProvider(
                id = ProviderId("openai"),
                baseUrl = "http://10.0.2.2:8383/v1",
                discovery = stub(openAiBody, seen),
            ).listModels(credential),
            "openai-responses" to OpenAiResponsesProvider(
                id = ProviderId("openai-responses"),
                baseUrl = "http://10.0.2.2:8383/v1",
                discovery = stub(openAiBody, seen),
            ).listModels(credential),
            "anthropic" to AnthropicProvider(
                id = ProviderId("anthropic"),
                baseUrl = "http://10.0.2.2:8383",
                discovery = stub(openAiBody, seen),
            ).listModels(credential),
            "gemini" to GeminiProvider(
                id = ProviderId("gemini"),
                baseUrl = "http://10.0.2.2:8383",
                discovery = stub(geminiBody, seen),
            ).listModels(credential),
        )

        results.forEach { (protocol, result) ->
            assertTrue("$protocol discovery must succeed", result.isSuccess)
        }
        assertEquals("one transport call per protocol", 4, seen.size)
        seen.forEach { thread ->
            assertNotSame("discovery must not block the caller's thread", caller, thread)
        }
    }
}
