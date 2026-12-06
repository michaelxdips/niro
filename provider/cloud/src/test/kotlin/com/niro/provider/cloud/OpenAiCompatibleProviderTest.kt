package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatibleProviderTest {

    private val credential = ProviderCredential("sk-chat-secret")

    private fun provider(transport: SseTransport) = OpenAiCompatibleProvider(
        id = ProviderId("custom"),
        baseUrl = "https://example.test/v1",
        transport = transport,
    )

    @Test
    fun `builds chat request with tool round replay and reasoning toggle`() {
        val wire = provider(RecordingTransport()).buildRequest(
            request(
                model = "gpt-4.1-mini",
                temperature = 0.1,
                maxOutputTokens = 900,
                thinking = true,
                toolResults = listOf(ToolRoundResult("call_1", "search", "{\"q\":\"x\"}", "found")),
            ),
            credential,
        )
        val body = jsonBody(wire)

        assertEquals("https://example.test/v1/chat/completions", wire.url)
        assertEquals("Bearer sk-chat-secret", wire.headers["Authorization"])
        assertEquals(900, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("medium", body["reasoning_effort"]!!.jsonPrimitive.content)

        val messages = body["messages"]!!.jsonArray
        val assistantToolCall = messages[messages.size - 2].jsonObject
        assertEquals("assistant", assistantToolCall["role"]!!.jsonPrimitive.content)
        assertTrue(assistantToolCall["content"] is JsonNull)
        val function = assistantToolCall["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject
        assertEquals("search", function["name"]!!.jsonPrimitive.content)
        assertEquals("{\"q\":\"x\"}", function["arguments"]!!.jsonPrimitive.content)

        val toolResult = messages.last().jsonObject
        assertEquals("tool", toolResult["role"]!!.jsonPrimitive.content)
        assertEquals("call_1", toolResult["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("found", toolResult["content"]!!.jsonPrimitive.content)
        assertFalse(wire.body.contains("sk-chat-secret"))
    }

    @Test
    fun `fragmented tool call arguments are accumulated and emitted once at finish`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\"}}]},\"finish_reason\":null}]}\n\n",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"x\\\"}\"}}]}}]}\n\n",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n",
            ),
        )
        val events = provider(transport).stream(request(model = "gpt-4.1-mini"), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.ToolCallRequested("call_1", "search", "{\"q\":\"x\"}"),
                StreamEvent.Completed("tool_calls"),
            ),
            events,
        )
    }

    @Test
    fun `parallel tool calls in one frame are each accumulated`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"function\":{\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\\\"a\\\"}\"}},{\"index\":1,\"id\":\"call_b\",\"function\":{\"name\":\"fetch\",\"arguments\":\"{\\\"id\\\":2}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.ToolCallRequested("call_a", "search", "{\"q\":\"a\"}"),
                StreamEvent.ToolCallRequested("call_b", "fetch", "{\"id\":2}"),
                StreamEvent.Completed("tool_calls"),
            ),
            events,
        )
    }

    @Test
    fun `malformed json frame is dropped and text continues`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}\n\n",
                "data: {not json\n\n",
                "data: {\"choices\":[{\"delta\":{\"content\":\"b\"},\"finish_reason\":\"stop\"}]}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(
            listOf(StreamEvent.TextDelta("a"), StreamEvent.TextDelta("b"), StreamEvent.Completed("stop")),
            events,
        )
    }

    @Test
    fun `wrongly shaped json frame is dropped and text continues`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}\n\n",
                "data: {\"choices\":[{\"delta\":{\"content\":[]}}]}\n\n",
                "data: {\"choices\":[{\"delta\":{\"content\":\"b\"},\"finish_reason\":\"stop\"}]}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(
            listOf(StreamEvent.TextDelta("a"), StreamEvent.TextDelta("b"), StreamEvent.Completed("stop")),
            events,
        )
    }

    @Test
    fun `duplicate DONE emits one Completed`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n\n",
                "data: [DONE]\n\ndata: [DONE]\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()
        assertEquals(1, events.count { it is StreamEvent.Completed })
        assertEquals(StreamEvent.Completed("done"), events.last())
    }

    @Test
    fun `server error mid stream emits Failed once and terminates`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "data: {\"choices\":[{\"delta\":{\"content\":\"part\"}}]}\n\n",
                "data: {\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad sk-chat-secret\",\"code\":\"invalid\"}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("part"), events.first())
        assertEquals(1, events.count { it is StreamEvent.Failed })
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.BadRequest)
        assertFalse((events.last() as StreamEvent.Failed).error.message!!.contains("sk-chat-secret"))
        assertTrue(events.none { it is StreamEvent.Completed })
    }

    @Test
    fun `truncated stream without terminal marker is incomplete`() = runTest {
        val transport = RecordingTransport(
            sseFrames("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n"),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("partial"), events.first())
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.IncompleteStream)
        assertTrue(events.none { it is StreamEvent.Completed })
    }

    @Test
    fun `DONE without content is an empty response failure`() = runTest {
        val transport = RecordingTransport(sseFrames("data: [DONE]\n\n"))
        val events = provider(transport).stream(request(), credential).toList()
        assertTrue((events.single() as StreamEvent.Failed).error is GenerationError.EmptyResponse)
    }

    @Test
    fun `transport failure is normalised into Failed and redacts the credential`() = runTest {
        val transport = RecordingTransport(failure = GenerationError.RateLimited("HTTP 429 sk-chat-secret"))
        val events = provider(transport).stream(request(), credential).toList()
        val failed = events.single() as StreamEvent.Failed
        assertTrue(failed.error is GenerationError.RateLimited)
        assertFalse(failed.error.message!!.contains("sk-chat-secret"))
    }
}
