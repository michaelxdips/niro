package com.niro.chat.data.media

import kotlin.math.min

/**
 * Pan and zoom arithmetic for the fullscreen media viewer.
 *
 * Pure so the bounds can be tested: a viewer that lets the photo be dragged off screen, or zooms past
 * its own ceiling, is a bug that a screenshot will not catch reliably. Bounds are computed against the
 * *fitted* image, not the viewport, so a letterboxed portrait photo cannot be panned into the margin.
 */
object ZoomMath {

    const val MIN_SCALE: Float = 1f
    const val MAX_SCALE: Float = 6f
    const val DOUBLE_TAP_SCALE: Float = 2.5f

    fun clampScale(value: Float): Float = value.coerceIn(MIN_SCALE, MAX_SCALE)

    /** Size the image occupies inside the viewport under `ContentScale.Fit`. */
    fun fittedContentSize(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Float,
        viewportHeight: Float,
    ): Pair<Float, Float> {
        if (imageWidth <= 0 || imageHeight <= 0 || viewportWidth <= 0f || viewportHeight <= 0f) {
            return viewportWidth to viewportHeight
        }
        val fit = min(viewportWidth / imageWidth.toFloat(), viewportHeight / imageHeight.toFloat())
        return imageWidth * fit to imageHeight * fit
    }

    /** How far the scaled image may be dragged before its edge would leave the viewport. */
    fun panLimit(viewportPx: Float, contentPx: Float, scale: Float): Float =
        ((contentPx * clampScale(scale) - viewportPx) / 2f).coerceAtLeast(0f)

    /** Convenience for content that fills the viewport on this axis. */
    fun panLimit(viewportPx: Float, scale: Float): Float = panLimit(viewportPx, viewportPx, scale)

    fun clampPan(offset: Float, viewportPx: Float, contentPx: Float, scale: Float): Float {
        val clamped = offset.coerceIn(-panLimit(viewportPx, contentPx, scale), panLimit(viewportPx, contentPx, scale))
        // Normalize negative zero: it is the same position but compares unequal to 0f in float tests.
        return if (clamped == 0f) 0f else clamped
    }

    fun clampPan(offset: Float, viewportPx: Float, scale: Float): Float =
        clampPan(offset, viewportPx, viewportPx, scale)

    /** Double tap at [tap] keeps that point under the finger when zooming from 1x. */
    fun offsetForDoubleTap(tap: Float, viewportPx: Float, contentPx: Float, targetScale: Float): Float =
        clampPan(
            -(tap - viewportPx / 2f) * (clampScale(targetScale) - MIN_SCALE),
            viewportPx,
            contentPx,
            targetScale,
        )

    fun offsetForDoubleTap(tap: Float, viewportPx: Float, targetScale: Float): Float =
        offsetForDoubleTap(tap, viewportPx, viewportPx, targetScale)

    /** Second double tap always returns to fit, whatever the previous scale was. */
    fun nextDoubleTapScale(current: Float): Float =
        if (current > MIN_SCALE + 0.01f) MIN_SCALE else DOUBLE_TAP_SCALE
}
