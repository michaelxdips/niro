package com.niro.provider.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SseAccumulatorTest {

    @Test
    fun `splits complete events and keeps a partial one buffered`() {
        val accumulator = SseAccumulator()
        val first = accumulator.feed("data: {\"a\":1}\n\ndata: {\"b\"")
        assertEquals(listOf("{\"a\":1}"), first)
        val second = accumulator.feed(":2}\n\n")
        assertEquals(listOf("{\"b\":2}"), second)
    }

    @Test
    fun `handles CRLF line endings`() {
        val accumulator = SseAccumulator()
        assertEquals(listOf("{\"x\":true}"), accumulator.feed("data: {\"x\":true}\r\n\r\n"))
    }

    @Test
    fun `joins multi-line data fields into one payload`() {
        val accumulator = SseAccumulator()
        assertEquals(listOf("line1\nline2"), accumulator.feed("data: line1\ndata: line2\n\n"))
    }

    @Test
    fun `flushes an unterminated final event`() {
        val accumulator = SseAccumulator()
        assertTrue(accumulator.feed("data: {\"tail\":1}").isEmpty())
        assertEquals(listOf("{\"tail\":1}"), accumulator.finish())
    }

    @Test
    fun `ignores comments and unrelated fields`() {
        val accumulator = SseAccumulator()
        val events = accumulator.feed(": keep-alive\nevent: message\nid: 7\ndata: {}\n\n")
        assertEquals(listOf("{}"), events)
    }

    @Test
    fun `parses text reasoning usage and done markers`() {
        val text = parseChatChunk("""{"choices":[{"delta":{"content":"hi"},"finish_reason":null}]}""")
        assertEquals("hi", text?.textDelta)

        val reasoning = parseChatChunk("""{"choices":[{"delta":{"reasoning_content":"think"}}]}""")
        assertEquals("think", reasoning?.reasoningDelta)

        val usage = parseChatChunk("""{"usage":{"prompt_tokens":11,"completion_tokens":7}}""")
        assertEquals(11, usage?.inputTokens)
        assertEquals(7, usage?.outputTokens)

        assertTrue(parseChatChunk("[DONE]")?.done == true)
    }

    @Test
    fun `parses tool call fragments`() {
        val chunk = parseChatChunk(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"search","arguments":"{\"q\":"}}]}}]}""",
        )
        assertEquals("call_1", chunk?.toolCall?.id)
        assertEquals("search", chunk?.toolCall?.name)
        assertEquals("{\"q\":", chunk?.toolCall?.argumentsFragment)
    }

    @Test
    fun `malformed payloads are dropped instead of throwing`() {
        assertNull(parseChatChunk("{not json"))
        assertNull(parseChatChunk("""{"choices":[]}"""))
    }
}
