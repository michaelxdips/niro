package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProviderTest {

    private val credential = ProviderCredential("g-secret")

    private fun provider(transport: SseTransport) = GeminiProvider(
        id = ProviderId("google"),
        baseUrl = "https://generativelanguage.googleapis.com",
        transport = transport,
    )

    @Test
    fun `builds streamGenerateContent request with contents parts and generationConfig`() {
        val transport = RecordingTransport()
        val wire = provider(transport).buildRequest(
            request(
                model = "models/gemini-2.5-pro",
                messages = listOf(userMessage("hi"), assistantMessage("hello")),
                systemPrompt = "be brief",
                temperature = 0.2,
                maxOutputTokens = 512,
                thinking = true,
                tools = mapOf("search" to """{"type":"object","properties":{"q":{"type":"string"}}}"""),
            ),
            credential,
        )
        val body = jsonBody(wire)

        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            wire.url,
        )
        assertEquals("g-secret", wire.headers["x-goog-api-key"])
        assertEquals("be brief", body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        val contents = body["contents"]!!.jsonArray
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hi", contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)

        val config = body["generationConfig"]!!.jsonObject
        assertEquals(0.2, config["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(512, config["maxOutputTokens"]!!.jsonPrimitive.int)
        assertTrue(config["thinkingConfig"]!!.jsonObject["includeThoughts"]!!.jsonPrimitive.content.toBoolean())

        val declaration = body["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("search", declaration["name"]!!.jsonPrimitive.content)
        assertFalse(wire.body.contains("g-secret"))
    }

    @Test
    fun `versioned base url is not versioned twice`() {
        val wire = GeminiProvider(baseUrl = "https://example.test/v1beta/", transport = RecordingTransport())
            .buildRequest(request(model = "gemini-2.0-flash"), credential)
        assertEquals("https://example.test/v1beta/models/gemini-2.0-flash:streamGenerateContent?alt=sse", wire.url)
    }

    @Test
    fun `maps text thought functionCall usage and finishReason`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hel\"}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"plan\",\"thought\":true}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"id\":\"call_1\",\"name\":\"search\",\"args\":{\"q\":\"x\"}}}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":7,\"candidatesTokenCount\":3}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(model = "gemini-2.5-pro"), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.TextDelta("Hel"),
                StreamEvent.ReasoningDelta("plan"),
                StreamEvent.Usage(7, 3),
                StreamEvent.ToolCallRequested("call_1", "search", "{\"q\":\"x\"}"),
                StreamEvent.Completed("STOP"),
            ),
            events,
        )
    }

    @Test
    fun `malformed frame is dropped and error payload is classified once`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {not json}\n\n",
                "data: {\"error\":{\"code\":401,\"message\":\"bad key g-secret\",\"status\":\"UNAUTHENTICATED\"}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(1, events.size)
        val failed = events.single() as StreamEvent.Failed
        assertTrue(failed.error is GenerationError.Authentication)
        assertFalse(failed.error.message!!.contains("g-secret"))
    }

    @Test
    fun `truncated stream is incomplete`() = runTest {
        val transport = RecordingTransport(
            sseFrames("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}\n\n"),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("partial"), events.first())
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.IncompleteStream)
        assertTrue(events.none { it is StreamEvent.Completed })
    }

    @Test
    fun `tool_results replay as functionCall and functionResponse parts`() {
        val wire = provider(RecordingTransport()).buildRequest(
            request(toolResults = listOf(ToolRoundResult("call_1", "search", "{\"q\":\"x\"}", "found"))),
            credential,
        )
        val contents = jsonBody(wire)["contents"]!!.jsonArray
        val callPart = contents[contents.size - 2].jsonObject
        assertEquals("model", callPart["role"]!!.jsonPrimitive.content)
        assertEquals(
            "search",
            callPart["parts"]!!.jsonArray[0].jsonObject["functionCall"]!!.jsonObject["name"]!!.jsonPrimitive.content,
        )
        val responsePart = contents.last().jsonObject
        val functionResponse = responsePart["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("found", functionResponse["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }
}
