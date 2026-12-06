package com.niro.provider.cloud

import com.niro.core.contracts.ProviderCredential
import com.niro.core.model.ProviderId
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The server-side web-search flag, per protocol that actually has one. Chat Completions is absent on
 * purpose: its protocol has no such tool, so the flag must not invent a field there.
 */
class WebSearchFlagTest {

    private val credential = ProviderCredential("secret")

    @Test
    fun `gemini adds google_search only when the flag is set`() {
        val provider = GeminiProvider(ProviderId("google"), transport = RecordingTransport())

        val enabled = jsonBody(
            provider.buildRequest(request(model = "gemini-2.5-pro", webSearch = true), credential),
        )
        val entry = enabled["tools"]!!.jsonArray[0].jsonObject
        assertTrue(entry.containsKey("google_search"))

        val disabled = jsonBody(
            provider.buildRequest(request(model = "gemini-2.5-pro", webSearch = false), credential),
        )
        assertNull(disabled["tools"])
    }

    @Test
    fun `gemini keeps function declarations beside the search tool`() {
        val body = jsonBody(
            GeminiProvider(ProviderId("google"), transport = RecordingTransport()).buildRequest(
                request(webSearch = true, tools = mapOf("lookup" to """{"type":"object"}""")),
                credential,
            ),
        )
        val tools = body["tools"]!!.jsonArray
        assertTrue(tools[0].jsonObject.containsKey("google_search"))
        assertEquals(
            "lookup",
            tools[1].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `responses adds the web_search hosted tool only when the flag is set`() {
        val provider = OpenAiResponsesProvider(ProviderId("openai"), transport = RecordingTransport())

        val enabled = jsonBody(provider.buildRequest(request(webSearch = true), credential))
        assertEquals("web_search", enabled["tools"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)

        val disabled = jsonBody(provider.buildRequest(request(webSearch = false), credential))
        assertNull(disabled["tools"])
    }

    @Test
    fun `responses keeps function tools beside the search tool`() {
        val body = jsonBody(
            OpenAiResponsesProvider(ProviderId("openai"), transport = RecordingTransport()).buildRequest(
                request(webSearch = true, tools = mapOf("lookup" to """{"type":"object"}""")),
                credential,
            ),
        )
        val tools = body["tools"]!!.jsonArray
        assertEquals("web_search", tools[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("function", tools[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `anthropic adds the web_search server tool only when the flag is set`() {
        val provider = AnthropicProvider(ProviderId("anthropic"), transport = RecordingTransport())

        val enabled = jsonBody(provider.buildRequest(request(webSearch = true), credential))
        val tool = enabled["tools"]!!.jsonArray[0].jsonObject
        assertEquals(AnthropicProvider.WEB_SEARCH_TOOL_TYPE, tool["type"]!!.jsonPrimitive.content)
        assertEquals("web_search", tool["name"]!!.jsonPrimitive.content)
        assertEquals(AnthropicProvider.WEB_SEARCH_MAX_USES, tool["max_uses"]!!.jsonPrimitive.int)

        val disabled = jsonBody(provider.buildRequest(request(webSearch = false), credential))
        assertNull(disabled["tools"])
    }

    @Test
    fun `anthropic keeps client tools beside the server tool`() {
        val body = jsonBody(
            AnthropicProvider(ProviderId("anthropic"), transport = RecordingTransport()).buildRequest(
                request(webSearch = true, tools = mapOf("lookup" to """{"type":"object"}""")),
                credential,
            ),
        )
        val tools = body["tools"]!!.jsonArray
        assertEquals("web_search", tools[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("lookup", tools[1].jsonObject["name"]!!.jsonPrimitive.content)
    }
}
