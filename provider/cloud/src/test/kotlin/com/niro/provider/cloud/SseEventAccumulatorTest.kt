package com.niro.provider.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseEventAccumulatorTest {

    @Test
    fun `keeps event names and data across chunk boundaries`() {
        val accumulator = SseEventAccumulator()
        assertTrueEmpty(accumulator.feed("event: content_block_del"))
        val frames = accumulator.feed("ta\ndata: {\"a\":1}\n\nevent: message_stop\ndata: {}\n\n")
        assertEquals(
            listOf(
                SseFrame("content_block_delta", "{\"a\":1}"),
                SseFrame("message_stop", "{}"),
            ),
            frames,
        )
    }

    @Test
    fun `handles CRLF and multi-line data`() {
        val accumulator = SseEventAccumulator()
        val frames = accumulator.feed("event: x\r\ndata: one\r\ndata: two\r\n\r\n")
        assertEquals(listOf(SseFrame("x", "one\ntwo")), frames)
    }

    @Test
    fun `flushes an unterminated final event`() {
        val accumulator = SseEventAccumulator()
        assertTrueEmpty(accumulator.feed("event: x\ndata: tail"))
        assertEquals(listOf(SseFrame("x", "tail")), accumulator.finish())
    }

    @Test
    fun `event name resets after each dispatched frame`() {
        val accumulator = SseEventAccumulator()
        val frames = accumulator.feed("event: first\ndata: 1\n\ndata: 2\n\n")
        assertEquals(listOf(SseFrame("first", "1"), SseFrame(null, "2")), frames)
        assertNull(accumulator.finish().firstOrNull())
    }

    private fun assertTrueEmpty(frames: List<SseFrame>) = assertEquals(emptyList<SseFrame>(), frames)
}
