package com.niro.provider.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallTextParserTest {

    private data class Run(val text: String, val calls: List<ToolCallTextParser.ToolCall>)

    private fun runChunks(vararg chunks: String): Run {
        val parser = ToolCallTextParser()
        val text = StringBuilder()
        chunks.forEach { text.append(parser.accept(it)) }
        text.append(parser.finish())
        return Run(text.toString(), parser.toolCalls())
    }

    @Test
    fun `a plain stream is passed through unchanged`() {
        val run = runChunks("just ", "an answer")

        assertEquals("just an answer", run.text)
        assertTrue(run.calls.isEmpty())
    }

    @Test
    fun `a hermes style tool call is decoded and removed from the visible text`() {
        val run = runChunks(
            "Searching now. ",
            """<tool_call>{"name":"web_search","arguments":{"query":"kotlin"}}</tool_call>""",
        )

        assertEquals("Searching now. ", run.text)
        assertEquals(1, run.calls.size)
        assertEquals("web_search", run.calls.single().name)
        assertEquals("""{"query":"kotlin"}""", run.calls.single().argumentsJson)
    }

    @Test
    fun `a call split across deltas is buffered until its closing tag`() {
        val run = runChunks(
            "wait <tool_",
            """call>{"name":"file_read",""",
            """"arguments":{"path":"a.txt"}}</tool_""",
            "call> done",
        )

        assertEquals("wait  done", run.text)
        assertEquals("file_read", run.calls.single().name)
        assertTrue(run.calls.single().argumentsJson.contains("a.txt"))
    }

    @Test
    fun `two calls in one reply are both returned`() {
        val run = runChunks(
            """<tool_call>{"name":"a","arguments":{}}</tool_call>""",
            """<tool_call>{"name":"b","parameters":{"x":1}}</tool_call>""",
        )

        assertEquals("", run.text)
        assertEquals(listOf("a", "b"), run.calls.map { it.name })
        assertEquals("""{"x":1}""", run.calls[1].argumentsJson)
    }

    @Test
    fun `a wrapped tool_calls array is decoded`() {
        val run = runChunks(
            """<tool_call>{"tool_calls":[{"function":{"name":"a","arguments":"{\"k\":1}"}}]}</tool_call>""",
        )

        assertEquals("a", run.calls.single().name)
        assertEquals("""{"k":1}""", run.calls.single().argumentsJson)
    }

    @Test
    fun `a fenced json block is decoded`() {
        val run = runChunks("<tool_call>```json\n{\"name\":\"ping\",\"arguments\":{\"n\":2}}\n```</tool_call>")

        assertEquals("ping", run.calls.single().name)
        assertEquals("""{"n":2}""", run.calls.single().argumentsJson)
    }

    @Test
    fun `an unterminated block is shown as text instead of guessed into a call`() {
        val run = runChunks("oops <tool_call>{\"name\":\"x\"")

        assertTrue("the literal marker must not be lost", run.text.contains("<tool_call>"))
        assertTrue(run.calls.isEmpty())
    }

    @Test
    fun `malformed json inside complete tags yields no call but is not emitted as text`() {
        val run = runChunks("a<tool_call>not json</tool_call>b")

        assertEquals("ab", run.text)
        assertTrue(run.calls.isEmpty())
    }

    @Test
    fun `arguments default to an empty object`() {
        val run = runChunks("""<tool_call>{"name":"ping"}</tool_call>""")

        assertEquals("{}", run.calls.single().argumentsJson)
    }
}
