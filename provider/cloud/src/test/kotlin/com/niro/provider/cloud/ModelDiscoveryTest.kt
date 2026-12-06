package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ProviderCredential
import com.niro.core.model.ProviderId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Model discovery: exact URL/headers per protocol, strict parsing, and honest failures. */
class ModelDiscoveryTest {

    private class StubDiscovery(private val response: JsonHttpResponse) : JsonHttpTransport {
        var lastUrl: String? = null
        var lastHeaders: Map<String, String> = emptyMap()

        override fun get(url: String, headers: Map<String, String>): JsonHttpResponse {
            lastUrl = url
            lastHeaders = headers
            return response
        }
    }

    private val ok = JsonHttpResponse(status = 200, body = "")

    @Test
    fun `openai compatible discovery uses bearer auth and parses data ids`() = runTest {
        val stub = StubDiscovery(ok.copy(body = OPENAI_BODY))
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1/",
            discovery = stub,
        )
        val models = provider.listModels(ProviderCredential("sk-model-secret")).getOrThrow()

        assertEquals("https://api.example.test/v1/models", stub.lastUrl)
        assertEquals("Bearer sk-model-secret", stub.lastHeaders["Authorization"])
        assertEquals(listOf("gpt-4.1-mini", "gpt-4o-mini"), models.map { it.modelId.value })
        assertEquals("GPT 4.1 mini", models.first().displayName)
    }

    @Test
    fun `responses discovery uses the same models endpoint`() = runTest {
        val stub = StubDiscovery(ok.copy(body = OPENAI_BODY))
        val provider = OpenAiResponsesProvider(
            id = ProviderId("openai-responses"),
            baseUrl = "https://api.example.test/v1",
            discovery = stub,
        )
        val models = provider.listModels(ProviderCredential("sk-model-secret")).getOrThrow()

        assertEquals("https://api.example.test/v1/models", stub.lastUrl)
        assertEquals("Bearer sk-model-secret", stub.lastHeaders["Authorization"])
        assertEquals(listOf("gpt-4.1-mini", "gpt-4o-mini"), models.map { it.modelId.value })
    }

    @Test
    fun `anthropic discovery sends api key and version and reads display_name`() = runTest {
        val stub = StubDiscovery(ok.copy(body = ANTHROPIC_BODY))
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            discovery = stub,
        )
        val models = provider.listModels(ProviderCredential("sk-ant-model-secret")).getOrThrow()

        assertEquals("https://api.anthropic.test/v1/models?limit=1000", stub.lastUrl)
        assertEquals("sk-ant-model-secret", stub.lastHeaders["x-api-key"])
        assertEquals(AnthropicProvider.ANTHROPIC_VERSION, stub.lastHeaders["anthropic-version"])
        assertEquals(listOf("claude-sonnet-4-5", "claude-haiku-4-5"), models.map { it.modelId.value })
        assertEquals("Claude Sonnet 4.5", models.first().displayName)
    }

    @Test
    fun `gemini discovery strips models prefix maps limits and filters non generation models`() = runTest {
        val stub = StubDiscovery(ok.copy(body = GEMINI_BODY))
        val provider = GeminiProvider(
            id = ProviderId("google"),
            baseUrl = "https://generativelanguage.test",
            discovery = stub,
        )
        val models = provider.listModels(ProviderCredential("g-model-secret")).getOrThrow()

        assertEquals("https://generativelanguage.test/v1beta/models?pageSize=1000", stub.lastUrl)
        assertEquals("g-model-secret", stub.lastHeaders["x-goog-api-key"])
        assertEquals(listOf("gemini-2.5-flash"), models.map { it.modelId.value })
        assertEquals("Gemini 2.5 Flash", models.single().displayName)
        assertEquals(1_048_576, models.single().contextWindowTokens)
        assertEquals(65_536, models.single().maxOutputTokens)
    }

    @Test
    fun `unknown openai shape fails with a precise message instead of a fabricated list`() = runTest {
        val stub = StubDiscovery(ok.copy(body = """{"models":[]}"""))
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            discovery = stub,
        )
        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull()

        assertTrue(failure!!.message!!.contains("openai model list has no 'data' array"))
    }

    @Test
    fun `unknown gemini shape fails with a precise message`() = runTest {
        val stub = StubDiscovery(ok.copy(body = """{"data":[]}"""))
        val provider = GeminiProvider(
            id = ProviderId("google"),
            baseUrl = "https://generativelanguage.test",
            discovery = stub,
        )
        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull()

        assertTrue(failure!!.message!!.contains("gemini model list has no 'models' array"))
    }

    @Test
    fun `non json discovery body is a failure not an empty success`() = runTest {
        val stub = StubDiscovery(ok.copy(body = "<html>gateway error</html>"))
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            discovery = stub,
        )
        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull()

        assertTrue(failure!!.message!!.contains("anthropic model list is not a JSON object"))
    }

    @Test
    fun `discovery http 401 is an authentication failure`() = runTest {
        val stub = StubDiscovery(JsonHttpResponse(401, """{"error":{"message":"bad key"}}"""))
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            discovery = stub,
        )
        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull()

        assertTrue(failure is GenerationError.Authentication)
    }

    @Test
    fun `discovery http 429 keeps the Retry-After hint`() = runTest {
        val stub = StubDiscovery(
            JsonHttpResponse(429, """{"error":{"message":"slow down"}}""", mapOf("retry-after" to "7")),
        )
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            discovery = stub,
        )
        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull() as GenerationError.RateLimited

        assertEquals(7L, failure.retryAfterSeconds)
        assertTrue(failure.retryable)
    }

    @Test
    fun `blank base url fails instead of building a relative discovery url`() = runTest {
        val stub = StubDiscovery(ok.copy(body = OPENAI_BODY))
        val provider = OpenAiCompatibleProvider(id = ProviderId("custom"), baseUrl = "", discovery = stub)

        val failure = provider.listModels(ProviderCredential("k")).exceptionOrNull()

        assertTrue(failure!!.message!!.contains("baseUrl is required"))
        assertEquals(null, stub.lastUrl)
    }

    companion object {
        const val OPENAI_BODY = """{"object":"list","data":[""" +
            """{"id":"gpt-4.1-mini","object":"model","display_name":"GPT 4.1 mini"},""" +
            """{"id":"gpt-4o-mini","object":"model"}]}"""

        const val ANTHROPIC_BODY = """{"data":[""" +
            """{"type":"model","id":"claude-sonnet-4-5","display_name":"Claude Sonnet 4.5"},""" +
            """{"type":"model","id":"claude-haiku-4-5","display_name":"Claude Haiku 4.5"}],""" +
            """"has_more":false}"""

        const val GEMINI_BODY = """{"models":[""" +
            """{"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash",""" +
            """"inputTokenLimit":1048576,"outputTokenLimit":65536,""" +
            """"supportedGenerationMethods":["generateContent","countTokens"]},""" +
            """{"name":"models/text-embedding-004","displayName":"Text Embedding 004",""" +
            """"supportedGenerationMethods":["embedContent"]}]}"""
    }
}
