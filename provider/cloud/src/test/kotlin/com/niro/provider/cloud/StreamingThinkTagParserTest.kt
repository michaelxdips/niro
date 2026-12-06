package com.niro.provider.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingThinkTagParserTest {

    private fun runChunks(vararg chunks: String): Pair<String, String> {
        val parser = StreamingThinkTagParser()
        val text = StringBuilder()
        val reasoning = StringBuilder()
        chunks.forEach { chunk ->
            val out = parser.accept(chunk)
            text.append(out.text)
            reasoning.append(out.reasoning)
        }
        val tail = parser.finish()
        text.append(tail.text)
        reasoning.append(tail.reasoning)
        return text.toString() to reasoning.toString()
    }

    @Test
    fun `a plain stream is passed through unchanged`() {
        val (text, reasoning) = runChunks("Hello", " there", ", friend")

        assertEquals("Hello there, friend", text)
        assertEquals("", reasoning)
    }

    @Test
    fun `a lone angle bracket in normal prose is not held forever`() {
        val (text, reasoning) = runChunks("1 < 2 ", "and 3 > 2")

        assertEquals("1 < 2 and 3 > 2", text)
        assertEquals("", reasoning)
    }

    @Test
    fun `a think block becomes reasoning and the answer follows`() {
        val (text, reasoning) = runChunks("Before <think>step one</think>after")

        assertEquals("Before after", text)
        assertEquals("step one", reasoning)
    }

    @Test
    fun `thinking and thought spellings both work`() {
        val thinking = runChunks("<thinking>a</thinking>visible")
        val thought = runChunks("<thought>b</thought>visible")

        assertEquals("visible" to "a", thinking)
        assertEquals("visible" to "b", thought)
    }

    @Test
    fun `a tag split across deltas still parses`() {
        val (text, reasoning) = runChunks("<thi", "nk>deep", " thought</thi", "nk>plain")

        assertEquals("plain", text)
        assertEquals("deep thought", reasoning)
    }

    @Test
    fun `the longer spelling wins when one tag prefixes another`() {
        // `<think>` is a prefix of `<thinking>`; the parser must consume the whole opening tag.
        val (text, reasoning) = runChunks("<thinking>long</thinking>ok")

        assertEquals("ok", text)
        assertEquals("long", reasoning)
    }

    @Test
    fun `an unterminated think block keeps its text as reasoning at end of stream`() {
        val (text, reasoning) = runChunks("answer <think>still thinking")

        assertEquals("answer ", text)
        assertEquals("still thinking", reasoning)
        assertTrue(reasoning.isNotEmpty())
    }

    @Test
    fun `two blocks in one reply are both separated`() {
        val (text, reasoning) = runChunks("<think>one</think>a<think>two</think>b")

        assertEquals("ab", text)
        assertEquals("onetwo", reasoning)
    }

    @Test
    fun `a partial tag that never completes is returned as text`() {
        val (text, _) = runChunks("literal <thi")

        assertEquals("literal <thi", text)
        // The parser may have held the suffix and flushed it on finish; nothing may be lost.
        assertFalse(text.contains("think>"))
    }

    @Test
    fun `the reasoning flag follows the open block`() {
        val parser = StreamingThinkTagParser()
        parser.accept("<think>")
        assertTrue(parser.inReasoning)
        parser.accept("done</think>")
        assertFalse(parser.inReasoning)
    }
}
