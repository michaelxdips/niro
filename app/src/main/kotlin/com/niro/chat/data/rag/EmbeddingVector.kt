package com.niro.chat.data.rag

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Vector encoding and similarity for the embedding table.
 *
 * SQLite stores the vector as a BLOB of little-endian float32 values: four bytes per component,
 * explicit byte order so a database copied between machines keeps the same meaning. There is no
 * vector extension in this build, so cosine similarity is computed here, on the JVM.
 *
 * Every failure is explicit: a blob whose length does not match its declared dimension decodes to
 * `null`, a blob carrying NaN or infinity decodes to `null`, and a zero-norm vector compares as
 * `null` rather than `0.0`. A score of zero would claim the two passages are unrelated, which is a
 * different statement from "this vector has no direction".
 */
object EmbeddingVector {

    const val BYTES_PER_FLOAT = 4

    fun encode(values: FloatArray): ByteArray {
        require(values.all { it.isFinite() }) { "a vector may not contain NaN or infinity" }
        val buffer = ByteBuffer.allocate(values.size * BYTES_PER_FLOAT).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach(buffer::putFloat)
        return buffer.array()
    }

    /** Decodes [bytes] as [dimension] little-endian float32 values, or `null` when it cannot. */
    fun decode(bytes: ByteArray, dimension: Int): FloatArray? {
        if (dimension <= 0) return null
        if (bytes.size != dimension * BYTES_PER_FLOAT) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val values = FloatArray(dimension) { buffer.float }
        if (values.any { !it.isFinite() }) return null
        return values
    }

    /**
     * Cosine similarity in `-1..1`, or `null` when the vectors cannot be compared (different
     * lengths, or either side has zero norm).
     */
    fun cosine(left: FloatArray, right: FloatArray): Double? {
        if (left.isEmpty() || left.size != right.size) return null
        var dot = 0.0
        var leftNorm = 0.0
        var rightNorm = 0.0
        for (index in left.indices) {
            val a = left[index].toDouble()
            val b = right[index].toDouble()
            dot += a * b
            leftNorm += a * a
            rightNorm += b * b
        }
        if (leftNorm <= 0.0 || rightNorm <= 0.0) return null
        return dot / (kotlin.math.sqrt(leftNorm) * kotlin.math.sqrt(rightNorm))
    }
}
