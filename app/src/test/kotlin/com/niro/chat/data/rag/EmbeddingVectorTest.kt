package com.niro.chat.data.rag

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vector encoding and similarity, the two pieces that decide whether a stored passage can be
 * compared to a query at all.
 */
class EmbeddingVectorTest {

    @Test
    fun `encode and decode round trip the exact components`() {
        val values = floatArrayOf(0.5f, -1.25f, 0f, 3f)

        val decoded = EmbeddingVector.decode(EmbeddingVector.encode(values), values.size)

        assertNotNull(decoded)
        assertArrayEquals(values, decoded!!, 0f)
    }

    @Test
    fun `decode refuses a blob whose length disagrees with the declared dimension`() {
        val blob = EmbeddingVector.encode(floatArrayOf(1f, 2f, 3f))

        assertNull(EmbeddingVector.decode(blob, 2))
        assertNull(EmbeddingVector.decode(blob, 4))
        assertNull(EmbeddingVector.decode(blob, 0))
    }

    @Test
    fun `encode refuses a non-finite component`() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { bad ->
            val failure = runCatching { EmbeddingVector.encode(floatArrayOf(1f, bad)) }.exceptionOrNull()
            assertTrue("$bad should be refused", failure is IllegalArgumentException)
        }
    }

    @Test
    fun `identity is one and orthogonal is zero`() {
        val left = floatArrayOf(1f, 0f, 0f)

        assertEquals(1.0, EmbeddingVector.cosine(left, floatArrayOf(2f, 0f, 0f))!!, 1e-9)
        assertEquals(0.0, EmbeddingVector.cosine(left, floatArrayOf(0f, 1f, 0f))!!, 1e-9)
        assertEquals(-1.0, EmbeddingVector.cosine(left, floatArrayOf(-3f, 0f, 0f))!!, 1e-9)
    }

    @Test
    fun `incomparable vectors answer null instead of a fake score`() {
        assertNull("different lengths", EmbeddingVector.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)))
        assertNull("empty", EmbeddingVector.cosine(FloatArray(0), FloatArray(0)))
        assertNull("zero norm", EmbeddingVector.cosine(floatArrayOf(0f, 0f), floatArrayOf(1f, 1f)))
    }
}
