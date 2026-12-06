package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Every request field is real": each UI control either lands on the wire in the protocol's own
 * shape or the adapter reports it as unsupported through [com.niro.core.contracts.ProviderCapabilities].
 */
class GenerationParameterTest {

    private val credential = ProviderCredential("sk-param-secret")

    private val allParams = request(
        temperature = 0.25,
        maxOutputTokens = 640,
        systemPrompt = "system text",
        thinking = true,
    )

    @Test
    fun `chat completions writes temperature max_tokens system message and reasoning_effort`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))

        assertEquals(0.25, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(640, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("system", body["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("system text", body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("medium", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertTrue(provider.capabilities().let { it.temperature && it.maxOutputTokens && it.systemPrompt && it.thinking })
    }

    @Test
    fun `chat completions with OpenRouter style writes reasoning effort object`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openrouter"),
            baseUrl = "https://openrouter.ai/api/v1",
            transport = RecordingTransport(),
            reasoningStyle = ReasoningStyle.OPENROUTER,
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))

        assertEquals("medium", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertNull(body["reasoning_effort"])
    }

    @Test
    fun `chat completions without a thinking toggle reports unsupported instead of ignoring the flag`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("deepseek"),
            baseUrl = "https://api.deepseek.com/v1",
            transport = RecordingTransport(),
            reasoningStyle = ReasoningStyle.NONE,
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))

        assertFalse(provider.capabilities().thinking)
        assertNull(body["reasoning_effort"])
        assertNull(body["enable_thinking"])
        assertNull(body["reasoning"])
    }

    @Test
    fun `responses writes temperature max_output_tokens instructions and reasoning effort`() {
        val provider = OpenAiResponsesProvider(
            id = ProviderId("openai-responses"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))

        assertEquals(0.25, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(640, body["max_output_tokens"]!!.jsonPrimitive.int)
        assertEquals("system text", body["instructions"]!!.jsonPrimitive.content)
        assertEquals("medium", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertTrue(provider.capabilities().thinking)
    }

    @Test
    fun `anthropic writes top level system max_tokens and thinking budget`() {
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))

        assertEquals("system text", body["system"]!!.jsonPrimitive.content)
        // Anthropic requires max_tokens to leave room for the thinking budget.
        assertEquals(2_048, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("enabled", body["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        // Anthropic rejects temperature together with extended thinking; the adapter drops it on purpose.
        assertNull(body["temperature"])
        assertTrue(provider.capabilities().temperature)
    }

    @Test
    fun `anthropic temperature reaches the wire when thinking is off`() {
        val provider = AnthropicProvider(
            id = ProviderId("anthropic"),
            baseUrl = "https://api.anthropic.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(allParams.copy(thinkingEnabled = false), credential))

        assertEquals(0.25, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(640, body["max_tokens"]!!.jsonPrimitive.int)
    }

    @Test
    fun `gemini writes generationConfig thinkingConfig and systemInstruction`() {
        val provider = GeminiProvider(
            id = ProviderId("google"),
            baseUrl = "https://generativelanguage.test",
            transport = RecordingTransport(),
        )
        val body = jsonBody(provider.buildRequest(allParams, credential))
        val config = body["generationConfig"]!!.jsonObject

        assertEquals(0.25, config["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(640, config["maxOutputTokens"]!!.jsonPrimitive.int)
        assertTrue(config["thinkingConfig"]!!.jsonObject["includeThoughts"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(
            "system text",
            body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertTrue(provider.capabilities().let { it.temperature && it.maxOutputTokens && it.systemPrompt && it.thinking })
    }

    @Test
    fun `bare tool role message is projected as user because chat tool role needs a tool_call_id`() {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("openai"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val body = jsonBody(
            provider.buildRequest(
                request(messages = listOf(userMessage("hi"), toolMessage("tool output"))),
                credential,
            ),
        )
        val projected = body["messages"]!!.jsonArray.last().jsonObject

        assertEquals("user", projected["role"]!!.jsonPrimitive.content)
        assertEquals("tool output", projected["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `custom endpoint with blank base url fails loudly instead of streaming nothing`() = runTest {
        val provider = OpenAiCompatibleProvider(
            id = ProviderId("custom"),
            baseUrl = "   ",
            transport = RecordingTransport(),
        )
        val events = provider.stream(request(), credential).toList()

        val failure = events.single() as StreamEvent.Failed
        assertTrue(failure.error is GenerationError.BadRequest)
        assertTrue(failure.error.message!!.contains("baseUrl is required"))
    }

    @Test
    fun `blank model id is rejected before any network call`() = runTest {
        val provider = OpenAiResponsesProvider(
            id = ProviderId("openai-responses"),
            baseUrl = "https://api.example.test/v1",
            transport = RecordingTransport(),
        )
        val events = provider.stream(request(model = ""), credential).toList()

        assertTrue((events.single() as StreamEvent.Failed).error is GenerationError.BadRequest)
    }
}
