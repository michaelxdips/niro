package com.niro.chat.ui.theme

/**
 * Picks one accent out of a decoded photo.
 *
 * Pure integer maths on ARGB pixels, so the behaviour is testable without a bitmap, a device or an
 * image library: the screen decodes the picture, this decides which colour it is "about". Pixels are
 * bucketed to 5 bits per channel. A bucket qualifies as an accent only if it carries real chroma and
 * at least 1% of the opaque pixels, which is what stops one stray magenta pixel from repainting the
 * app; when no bucket qualifies the most common colour wins, which is the honest answer for a grey
 * photo.
 */
object SeedExtractor {

    /** Chroma (max channel minus min channel) a bucket needs before it can be the seed. */
    private const val MIN_CHROMA = 30.0

    /** Null when there is no opaque pixel at all. */
    fun fromPixels(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null
        val counts = IntArray(BUCKETS)
        val reds = LongArray(BUCKETS)
        val greens = LongArray(BUCKETS)
        val blues = LongArray(BUCKETS)
        val chroma = LongArray(BUCKETS)
        var opaque = 0

        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha < 0x80) continue
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
            counts[key]++
            reds[key] += r.toLong()
            greens[key] += g.toLong()
            blues[key] += b.toLong()
            chroma[key] += (maxOf(r, g, b) - minOf(r, g, b)).toLong()
            opaque++
        }
        if (opaque == 0) return null

        val minCount = maxOf(1, opaque / 100)
        var accent = -1
        var accentScore = 0.0
        var commonest = -1
        var commonestCount = 0
        for (index in 0 until BUCKETS) {
            val count = counts[index]
            if (count == 0) continue
            if (count > commonestCount) {
                commonestCount = count
                commonest = index
            }
            val averageChroma = chroma[index].toDouble() / count
            if (count < minCount || averageChroma < MIN_CHROMA) continue
            val score = count * averageChroma
            if (score > accentScore) {
                accentScore = score
                accent = index
            }
        }

        val chosen = if (accent >= 0) accent else commonest
        if (chosen < 0) return null
        val count = counts[chosen]
        val r = (reds[chosen] / count).toInt().coerceIn(0, 255)
        val g = (greens[chosen] / count).toInt().coerceIn(0, 255)
        val b = (blues[chosen] / count).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private const val BUCKETS = 32 * 32 * 32
}
