package com.niro.chat.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sizing and sampling rules, both pure and both able to attach a wrong or oversized image if broken. */
class MediaPreparationTest {

    @Test
    fun `fit keeps small images untouched and caps the long edge`() {
        assertEquals(400 to 300, MediaSizing.fitLongEdge(400, 300))
        assertEquals(1568 to 784, MediaSizing.fitLongEdge(3136, 1568))
        assertEquals(1568 to 1568, MediaSizing.fitLongEdge(4000, 4000))
        assertEquals(1568 to 1, MediaSizing.fitLongEdge(10_000, 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `fit rejects zero width`() {
        MediaSizing.fitLongEdge(0, 100)
    }

    @Test
    fun `the frame count is clamped to the ceiling`() {
        assertEquals(1, VideoFramePlan.frameCount(0))
        assertEquals(1, VideoFramePlan.frameCount(1))
        assertEquals(4, VideoFramePlan.frameCount(4))
        assertEquals(VideoFramePlan.MAX_FRAMES, VideoFramePlan.frameCount(50))
    }

    @Test
    fun `frames are sampled in the middle of equal slices and never past the end`() {
        val duration = 10_000_000L
        val times = VideoFramePlan.frameTimesUs(duration, 4)

        assertEquals(4, times.size)
        assertEquals(listOf(1_250_000L, 3_750_000L, 6_250_000L, 8_750_000L), times)
        assertTrue(times.zipWithNext().all { (a, b) -> a < b })
        assertTrue(times.all { it in 0 until duration })
    }

    @Test
    fun `a one microsecond video still yields one frame inside it`() {
        assertEquals(listOf(0L), VideoFramePlan.frameTimesUs(1L, 1))
    }

    @Test
    fun `no duration yields no plan`() {
        assertEquals(emptyList<Long>(), VideoFramePlan.frameTimesUs(0, 3))
        assertEquals(emptyList<Long>(), VideoFramePlan.frameTimesUs(-1, 3))
    }

    @Test
    fun `prepared media is identity based so two picks stay two chips`() {
        val bytes = byteArrayOf(1, 2, 3)
        val first = PreparedMedia(bytes, "image/png", "a.png")
        val second = PreparedMedia(bytes, "image/png", "a.png")

        assertNotEquals(first, second)
        assertEquals("a.png", first.displayName)
    }
}
