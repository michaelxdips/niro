package com.niro.provider.cloud

import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text-level fallbacks must produce the right events and leave native tool calling alone. */
class OpenAiTextFallbackStreamTest {

    private val credential = ProviderCredential("sk-chat-secret")

    private fun provider(transport: SseTransport) = OpenAiCompatibleProvider(
        id = ProviderId("custom"),
        baseUrl = "https://example.test/v1",
        transport = transport,
    )

    private fun content(text: String): String =
        "data: {\"choices\":[{\"delta\":{\"content\":\"$text\"}}]}\n\n"

    @Test
    fun `think tags in plain content become reasoning events`() = runTest {
        val transport = RecordingTransport(
            sseFrames(
                content("<thi"),
                content("nk>plan it</think>answer"),
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n",
            ),
        )

        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.ReasoningDelta("plan it"), events[0])
        assertEquals(StreamEvent.TextDelta("answer"), events[1])
        assertEquals(StreamEvent.Completed("stop"), events.last())
    }

    @Test
    fun `a text tool call becomes a real tool request when tools were offered`() = runTest {
        val call = """<tool_call>{"name":"web_search","arguments":{"query":"x"}}</tool_call>"""
        val transport = RecordingTransport(
            sseFrames(
                content(call.replace("\\", "\\\\").replace("\"", "\\\"")),
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n",
            ),
        )

        val events = provider(transport).stream(
            request(tools = mapOf("web_search" to """{"type":"object"}""")),
            credential,
        ).toList()

        val requested = events.filterIsInstance<StreamEvent.ToolCallRequested>().single()
        assertEquals("web_search", requested.toolName)
        assertEquals("""{"query":"x"}""", requested.argumentsJson)
        assertEquals(StreamEvent.Completed("tool_calls"), events.last())
        assertTrue("the tag itself must never reach the transcript", events.none { it is StreamEvent.TextDelta })
    }

    @Test
    fun `without offered tools the tag text is passed through unchanged`() = runTest {
        val literal = """<tool_call>{"name":"x"}</tool_call>"""
        val transport = RecordingTransport(
            sseFrames(
                content(literal.replace("\"", "\\\"")),
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n",
            ),
        )

        val events = provider(transport).stream(request(), credential).toList()

        assertEquals(StreamEvent.TextDelta(literal), events.first())
        assertTrue(events.none { it is StreamEvent.ToolCallRequested })
    }

    @Test
    fun `native tool calling wins over a text block in the same stream`() = runTest {
        val textBlock = """<tool_call>{"name":"fake","arguments":{}}</tool_call>"""
        val transport = RecordingTransport(
            sseFrames(
                content(textBlock.replace("\\", "\\\\").replace("\"", "\\\"")),
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_native\",\"function\":{\"name\":\"web_search\",\"arguments\":\"{\\\"query\\\":\\\"y\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n",
            ),
        )

        val events = provider(transport).stream(
            request(tools = mapOf("web_search" to """{"type":"object"}""")),
            credential,
        ).toList()

        val requested = events.filterIsInstance<StreamEvent.ToolCallRequested>()
        assertEquals(1, requested.size)
        assertEquals("call_native", requested.single().callId)
        assertEquals("web_search", requested.single().toolName)
    }
}
