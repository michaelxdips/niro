package com.niro.chat.data.media

/**
 * Where the frames of a video are sampled from, as a pure rule.
 *
 * Sampling the middle of equally sized slices avoids the first and last frame, which are the two
 * places a `MediaMetadataRetriever` most often returns a black or duplicated frame. The extractor
 * only executes this plan; it does not decide it.
 */
object VideoFramePlan {

    /** Above this, the answer is "watch the video", not six near-identical stills. */
    const val MAX_FRAMES: Int = 6

    fun frameCount(requested: Int): Int = requested.coerceIn(1, MAX_FRAMES)

    /** Middle timestamp of each equal slice, in microseconds, never at or past the end. */
    fun frameTimesUs(durationUs: Long, requested: Int): List<Long> {
        if (durationUs <= 0L) return emptyList()
        val count = frameCount(requested)
        val last = durationUs - 1L
        return (0 until count).map { index ->
            ((durationUs * (2L * index + 1L)) / (2L * count)).coerceIn(0L, last)
        }
    }
}
