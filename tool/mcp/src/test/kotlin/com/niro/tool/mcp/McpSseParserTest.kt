package com.niro.tool.mcp

import org.junit.Assert.assertEquals
import org.junit.Test

class McpSseParserTest {

    @Test
    fun `chunk split inside a field name still yields one frame`() {
        val parser = McpSseParser()
        val frames = parser.feed("event: mess") +
            parser.feed("age\ndata: {\"id\"") +
            parser.feed(":7}\n\n")
        assertEquals(listOf(McpSseFrame("message", """{"id":7}""")), frames)
    }

    @Test
    fun `CRLF line endings are stripped from event and data`() {
        val parser = McpSseParser()
        val frames = parser.feed("event: message\r\ndata: {\"jsonrpc\":\"2.0\"}\r\n\r\n")
        assertEquals(listOf(McpSseFrame("message", """{"jsonrpc":"2.0"}""")), frames)
    }

    @Test
    fun `multiple data lines join with a newline and finish flushes the tail`() {
        val parser = McpSseParser()
        val complete = parser.feed("data: line-1\ndata: line-2\n\n")
        assertEquals(listOf(McpSseFrame(null, "line-1\nline-2")), complete)

        val tail = McpSseParser()
        tail.feed("data: {\"x\":1}")
        assertEquals(listOf(McpSseFrame(null, """{"x":1}""")), tail.finish())
    }

    @Test
    fun `comment and id fields are ignored`() {
        val parser = McpSseParser()
        val frames = parser.feed(": keepalive\nid: 3\ndata: {}\n\n")
        assertEquals(listOf(McpSseFrame(null, "{}")), frames)
    }
}
