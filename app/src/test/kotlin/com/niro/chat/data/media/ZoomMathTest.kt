package com.niro.chat.data.media

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomMathTest {

    @Test
    fun `scale is bounded to the viewer range`() {
        assertEquals(1f, ZoomMath.clampScale(0.2f))
        assertEquals(6f, ZoomMath.clampScale(9f))
        assertEquals(3f, ZoomMath.clampScale(3f))
    }

    @Test
    fun `fit has no pan and zoom opens a symmetric range`() {
        assertEquals(0f, ZoomMath.panLimit(1000f, 1f))
        assertEquals(750f, ZoomMath.panLimit(1000f, 2.5f))
        assertEquals(0f, ZoomMath.clampPan(999f, 1000f, 1f))
        assertEquals(750f, ZoomMath.clampPan(5000f, 1000f, 2.5f))
        assertEquals(-750f, ZoomMath.clampPan(-5000f, 1000f, 2.5f))
    }

    @Test
    fun `bounds follow the fitted image, not the letterbox`() {
        val portraitInSquare = ZoomMath.fittedContentSize(1000, 2000, 1000f, 1000f)
        assertEquals(500f, portraitInSquare.first)
        assertEquals(1000f, portraitInSquare.second)

        // At 2x the portrait is still narrower than the viewport, so horizontal drag is refused.
        assertEquals(0f, ZoomMath.panLimit(1000f, portraitInSquare.first, 2f))
        assertEquals(250f, ZoomMath.panLimit(1000f, portraitInSquare.first, 3f))
        assertEquals(250f, ZoomMath.clampPan(9000f, 1000f, portraitInSquare.first, 3f))
        assertEquals(0f, ZoomMath.offsetForDoubleTap(0f, 1000f, portraitInSquare.first, 2f))
    }

    @Test
    fun `an empty image falls back to viewport bounds instead of dividing by zero`() {
        assertEquals(1000f to 1000f, ZoomMath.fittedContentSize(0, 0, 1000f, 1000f))
        assertEquals(0f, ZoomMath.panLimit(1000f, 1000f, 1f))
    }

    @Test
    fun `double tap at the centre does not pan`() {
        assertEquals(0f, ZoomMath.offsetForDoubleTap(500f, 1000f, 2.5f))
    }

    @Test
    fun `double tap at an edge pans toward that edge and stays clamped`() {
        val left = ZoomMath.offsetForDoubleTap(0f, 1000f, 2.5f)
        val right = ZoomMath.offsetForDoubleTap(1000f, 1000f, 2.5f)

        assertEquals(750f, left)
        assertEquals(-750f, right)
        assertEquals(-200f, ZoomMath.offsetForDoubleTap(700f, 1000f, 2f))
    }

    @Test
    fun `second double tap returns to fit`() {
        assertEquals(1f, ZoomMath.nextDoubleTapScale(2.5f))
        assertEquals(ZoomMath.DOUBLE_TAP_SCALE, ZoomMath.nextDoubleTapScale(1f))
    }
}
