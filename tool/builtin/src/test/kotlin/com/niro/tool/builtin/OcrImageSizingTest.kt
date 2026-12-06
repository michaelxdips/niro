package com.niro.tool.builtin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sampling is the only part of the recogniser that can be checked without an Android runtime, and
 * getting it wrong is invisible: the text is either still legible or it is not.
 */
class OcrImageSizingTest {

    @Test
    fun `an image inside the cap keeps full resolution`() {
        assertEquals(1, OcrImageSizing.sampleSize(800, 600, 2_048))
        assertEquals(1, OcrImageSizing.sampleSize(2_048, 1_000, 2_048))
    }

    @Test
    fun `a large screenshot is halved until it fits`() {
        assertEquals(2, OcrImageSizing.sampleSize(4_000, 3_000, 2_048))
        assertEquals(8, OcrImageSizing.sampleSize(9_000, 100, 2_048))
    }

    @Test
    fun `the long edge never stays above the cap`() {
        val cases = listOf(
            Triple(1, 1, 2_048),
            Triple(4_096, 4_096, 2_048),
            Triple(10_000, 6_000, 1_600),
            Triple(2_049, 10, 2_048),
        )
        for ((width, height, cap) in cases) {
            val sample = OcrImageSizing.sampleSize(width, height, cap)
            assertTrue(
                "sampling $width x $height by $sample stays over $cap",
                maxOf(width, height) / sample <= cap,
            )
        }
    }

    @Test
    fun `nonsense dimensions fall back to full resolution`() {
        assertEquals(1, OcrImageSizing.sampleSize(0, 600, 2_048))
        assertEquals(1, OcrImageSizing.sampleSize(-4, 600, 2_048))
        assertEquals(1, OcrImageSizing.sampleSize(800, 600, 0))
    }
}
