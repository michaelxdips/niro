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

class OpenAiResponsesProviderTest {

    private val credential = ProviderCredential("sk-resp-secret")

    private fun provider(transport: SseTransport) = OpenAiResponsesProvider(
        id = ProviderId("openai"),
        baseUrl = "https://api.openai.com/v1",
        transport = transport,
    )

    @Test
    fun `builds responses request with input array instructions and flat tools`() {
        val wire = provider(RecordingTransport()).buildRequest(
            request(
                model = "gpt-4.1",
                systemPrompt = "be brief",
                temperature = 0.3,
                maxOutputTokens = 800,
                thinking = true,
                tools = mapOf("search" to """{"type":"object","properties":{}}"""),
            ),
            credential,
        )
        val body = jsonBody(wire)

        assertEquals("https://api.openai.com/v1/responses", wire.url)
        assertEquals("Bearer sk-resp-secret", wire.headers["Authorization"])
        assertEquals("be brief", body["instructions"]!!.jsonPrimitive.content)
        assertEquals(800, body["max_output_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.3, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals("medium", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)

        val input = body["input"]!!.jsonArray
        assertEquals("user", input[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hi", input[0].jsonObject["content"]!!.jsonPrimitive.content)

        val tool = body["tools"]!!.jsonArray[0].jsonObject
        assertEquals("function", tool["type"]!!.jsonPrimitive.content)
        assertEquals("search", tool["name"]!!.jsonPrimitive.content)
        assertFalse(wire.body.contains("sk-resp-secret"))
    }

    @Test
    fun `maps response delta events function call arguments usage and completion`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"Hi\"}\n\n",
                "event: response.reasoning_summary_text.delta\ndata: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"why\"}\n\n",
                "event: response.output_item.added\ndata: {\"type\":\"response.output_item.added\",\"item\":{\"id\":\"fc_1\",\"type\":\"function_call\",\"call_id\":\"call_9\",\"name\":\"search\",\"arguments\":\"\"}}\n\n",
                "event: response.function_call_arguments.delta\ndata: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_1\",\"delta\":\"{\\\"q\\\":\"}\n\n",
                "event: response.function_call_arguments.done\ndata: {\"type\":\"response.function_call_arguments.done\",\"item_id\":\"fc_1\",\"arguments\":\"{\\\"q\\\":\\\"x\\\"}\"}\n\n",
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"stop_reason\":\"completed\",\"usage\":{\"input_tokens\":4,\"output_tokens\":2}}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(model = "gpt-4.1"), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.TextDelta("Hi"),
                StreamEvent.ReasoningDelta("why"),
                StreamEvent.ToolCallRequested("call_9", "search", "{\"q\":\"x\"}"),
                StreamEvent.Usage(4, 2),
                StreamEvent.Completed("completed"),
            ),
            events,
        )
    }

    @Test
    fun `failed event becomes one Failed and terminates`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"part\"}\n\n",
                "event: response.failed\ndata: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"server_error\",\"message\":\"boom sk-resp-secret\"}}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta("part"), events.first())
        assertEquals(1, events.count { it is StreamEvent.Failed })
        assertTrue(events.none { it is StreamEvent.Completed })
        assertFalse((events.last() as StreamEvent.Failed).error.message!!.contains("sk-resp-secret"))
    }

    @Test
    fun `truncated stream without response_completed is incomplete`() = runTest {
        val transport = RecordingTransport(
            sseFrames("event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"partial\"}\n\n"),
        )
        val events = provider(transport).stream(request(), credential).toList()
        assertTrue((events.last() as StreamEvent.Failed).error is GenerationError.IncompleteStream)
    }

    @Test
    fun `duplicate completion emits one terminal event`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}\n\n",
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()
        assertEquals(1, events.count { it is StreamEvent.Completed })
    }

    @Test
    fun `completed event without stop_reason reports the response status`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"x\"}\n\n",
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.Completed("completed"), events.last())
    }

    @Test
    fun `completed response exposes function calls carried only on the final object`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"stop_reason\":\"completed\",\"output\":[{\"type\":\"function_call\",\"id\":\"fc_2\",\"call_id\":\"call_2\",\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\\\"y\\\"}\"}],\"usage\":{\"input_tokens\":3,\"output_tokens\":1}}}\n\n",
            ),
        )
        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(
            listOf(
                StreamEvent.ToolCallRequested("call_2", "search", "{\"q\":\"y\"}"),
                StreamEvent.Usage(3, 1),
                StreamEvent.Completed("completed"),
            ),
            events,
        )
    }

    @Test
    fun `tool_results become function_call and function_call_output items`() {
        val wire = provider(RecordingTransport()).buildRequest(
            request(toolResults = listOf(ToolRoundResult("call_5", "search", "{\"q\":\"x\"}", "found"))),
            credential,
        )
        val input = jsonBody(wire)["input"]!!.jsonArray
        val call = input[input.size - 2].jsonObject
        assertEquals("function_call", call["type"]!!.jsonPrimitive.content)
        assertEquals("call_5", call["call_id"]!!.jsonPrimitive.content)
        val output = input.last().jsonObject
        assertEquals("function_call_output", output["type"]!!.jsonPrimitive.content)
        assertEquals("found", output["output"]!!.jsonPrimitive.content)
    }
}
