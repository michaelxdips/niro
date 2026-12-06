package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProviderTest {

    private val credential = ProviderCredential("sk-ant-secret")

    private fun provider(transport: SseTransport) = AnthropicProvider(
        id = ProviderId("anthropic"),
        baseUrl = "https://api.anthropic.com/v1",
        transport = transport,
    )

    @Test
    fun `builds messages request with top level system max_tokens and content blocks`() {
        val transport = RecordingTransport()
        val request = request(
            model = "claude-sonnet-4-5",
            messages = listOf(userMessage("hi"), assistantMessage("hello")),
            systemPrompt = "be brief",
            temperature = 0.4,
            maxOutputTokens = 4096,
            tools = mapOf("search" to """{"type":"object","properties":{"q":{"type":"string"}}}"""),
        )
        val wire = provider(transport).buildRequest(request, credential)
        val body = jsonBody(wire)

        assertEquals("https://api.anthropic.com/v1/messages", wire.url)
        assertEquals("sk-ant-secret", wire.headers["x-api-key"])
        assertEquals("2023-06-01", wire.headers["anthropic-version"])
        assertEquals("claude-sonnet-4-5", body["model"]!!.jsonPrimitive.content)
        assertEquals(4096, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("be brief", body["system"]!!.jsonPrimitive.content)
        assertEquals(0.4, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertTrue(body["stream"]!!.jsonPrimitive.content.toBoolean())

        val messages = body["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        val firstContent = messages[0].jsonObject["content"]!!.jsonArray
        assertEquals("text", firstContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("hi", firstContent[0].jsonObject["text"]!!.jsonPrimitive.content)

        val tool = body["tools"]!!.jsonArray[0].jsonObject
        assertEquals("search", tool["name"]!!.jsonPrimitive.content)
        assertEquals("object", tool["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse(wire.body.contains("sk-ant-secret"))
    }

    @Test
    fun `max_tokens present when caller omits it and thinking replaces temperature`() {
        val transport = RecordingTransport()
        val wire = provider(transport).buildRequest(
            request(temperature = 0.9, maxOutputTokens = null, thinking = true),
            credential,
        )
        val body = jsonBody(wire)

        assertEquals(AnthropicProvider.DEFAULT_MAX_TOKENS, body["max_tokens"]!!.jsonPrimitive.int)
        assertNull(body["temperature"])
        val thinking = body["thinking"]!!.jsonObject
        assertEquals("enabled", thinking["type"]!!.jsonPrimitive.content)
        assertTrue(thinking["budget_tokens"]!!.jsonPrimitive.int < AnthropicProvider.DEFAULT_MAX_TOKENS)
    }

    @Test
    fun `maps streamed text thinking tool use usage and message_stop`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":12}}}\n\n",
                "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hel\"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"plan\"}}\n\n",
                "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"search\"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"q\\\":\"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"niro\\\"}\"}}\n\n",
                "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":2}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"lo\"}}\n\n",
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"input_tokens\":12,\"output_tokens\":5}}\n\n",
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            ),
        )
        val events = provider(transport).stream(request(model = "claude-sonnet-4-5"), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.TextDelta("Hel"),
                StreamEvent.ReasoningDelta("plan"),
                StreamEvent.ToolCallRequested("toolu_1", "search", "{\"q\":\"niro\"}"),
                StreamEvent.TextDelta("lo"),
                StreamEvent.Usage(12, 5),
                StreamEvent.Completed("end_turn"),
            ),
            events,
        )
        assertEquals("claude-sonnet-4-5", jsonBody(transport.lastRequest!!)["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun `malformed frame mid stream is dropped and stream continues`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: content_block_delta\ndata: {\"delta\":{\"type\":\"text_delta\",\"text\":\"a\"}}\n\n",
                "event: content_block_delta\ndata: {not json\n\n",
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(
            listOf(StreamEvent.TextDelta("a"), StreamEvent.Completed(null)),
            events,
        )
    }

    @Test
    fun `error event becomes one Failed and no Completed`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid key sk-ant-secret\"}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(1, events.size)
        val failed = events.single() as StreamEvent.Failed
        assertTrue(failed.error is GenerationError.Authentication)
        assertFalse(failed.error.message!!.contains("sk-ant-secret"))
    }

    @Test
    fun `truncated stream is an incomplete stream not success`() = runTest {
        val transport = RecordingTransport(
            sseFrames("event: content_block_delta\ndata: {\"delta\":{\"type\":\"text_delta\",\"text\":\"partial\"}}\n\n"),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("partial"), events.first())
        assertTrue(events.last() is StreamEvent.Failed)
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.IncompleteStream)
        assertTrue(events.none { it is StreamEvent.Completed })
    }

    @Test
    fun `duplicate message_stop produces a single terminal event`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: content_block_delta\ndata: {\"delta\":{\"type\":\"text_delta\",\"text\":\"x\"}}\n\n",
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\nevent: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()
        assertEquals(1, events.count { it is StreamEvent.Completed })
    }

    @Test
    fun `tool_results replay an assistant tool_use block and a user tool_result block`() {
        val transport = RecordingTransport()
        val wire = provider(transport).buildRequest(
            request(
                toolResults = listOf(
                    ToolRoundResult("toolu_9", "search", "{\"q\":\"x\"}", "found"),
                ),
            ),
            credential,
        )
        val messages = jsonBody(wire)["messages"]!!.jsonArray
        val assistant = messages[messages.size - 2].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        val use = assistant["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_use", use["type"]!!.jsonPrimitive.content)
        assertEquals("toolu_9", use["id"]!!.jsonPrimitive.content)
        assertEquals("found", messages.last().jsonObject["content"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
    }

    private fun kotlinx.serialization.json.JsonElement?.jsonObjectOrNull(): JsonObject? = this as? JsonObject

    @Suppress("unused")
    private fun JsonArray.firstObject(): JsonObject = this[0].jsonObject
}
