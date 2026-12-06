package com.niro.chat.data.rag

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hybrid retrieval: both halves fuse into one ranking, and every way the semantic half can fail is
 * reported as a fallback with a reason instead of a keyword answer wearing a semantic label.
 */
class HybridProjectRagTest {

    private class RecordingKeywords(private val hits: List<KeywordMessage>) : ProjectKeywordSearch {
        var requestedText: String? = null
        var requestedProject: String? = null

        override suspend fun search(projectId: String, text: String, limit: Int): List<KeywordMessage> {
            requestedProject = projectId
            requestedText = text
            return hits
        }
    }

    private class FixedEmbedder(private val result: Result<FloatArray>) : Embedder {
        var calls = 0

        override suspend fun embed(text: String): Result<FloatArray> {
            calls++
            return result
        }
    }

    private class FixedIndex(private val hits: List<EmbeddedMessage>) : EmbeddingIndex {
        var requestedModel: String? = null

        override suspend fun candidates(projectId: String, model: String, limit: Int): List<EmbeddedMessage> {
            requestedModel = model
            return hits
        }
    }

    private fun keywordHits(): List<KeywordMessage> = listOf(
        KeywordMessage("m1", "c1", "quarterly budget", "user", rank = 0),
        KeywordMessage("m3", "c1", "budget and forecast", "assistant", rank = 1),
    )

    private fun embedded(id: String, snippet: String, vector: FloatArray): EmbeddedMessage =
        EmbeddedMessage(id, "c1", snippet, "assistant", vector)

    @Test
    fun `a message found by both halves outranks either half alone`() = runTest {
        val keywords = RecordingKeywords(keywordHits())
        val index = FixedIndex(
            listOf(
                embedded("m2", "vector only", floatArrayOf(1f, 0f)),
                embedded("m3", "both halves", floatArrayOf(1f, 0f)),
            ),
        )
        val rag = HybridProjectRag(
            keywords = keywords,
            index = index,
            embedder = FixedEmbedder(Result.success(floatArrayOf(1f, 0f))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("  budget  ", projectId = "p1", limit = 5)

        assertEquals(RagMode.HYBRID, result.mode)
        assertNull("the hybrid path must not claim a fallback", result.note)
        assertFalse(result.isFallback)
        assertEquals(listOf("m3", "m2", "m1"), result.hits.map { it.messageId })
        assertEquals(setOf(RagSource.VECTOR, RagSource.KEYWORD), result.hits[0].sources)
        assertEquals(setOf(RagSource.VECTOR), result.hits[1].sources)
        assertEquals(setOf(RagSource.KEYWORD), result.hits[2].sources)
        assertEquals("budget", keywords.requestedText)
        assertEquals("p1", keywords.requestedProject)
        assertEquals("embed-a", index.requestedModel)
    }

    @Test
    fun `no embedder is a labelled keyword fallback`() = runTest {
        val rag = HybridProjectRag(keywords = RecordingKeywords(keywordHits()))

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.KEYWORD_ONLY_NOT_CONFIGURED, result.mode)
        assertTrue(result.isFallback)
        assertNotNull(result.note)
        assertEquals(2, result.hits.size)
        assertTrue(result.hits.all { it.sources == setOf(RagSource.KEYWORD) })
    }

    @Test
    fun `a failed embed call keeps the keyword hits and says why`() = runTest {
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(keywordHits()),
            index = FixedIndex(emptyList()),
            embedder = FixedEmbedder(Result.failure(EmbeddingUnavailable("Embedding endpoint returned HTTP 401"))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.KEYWORD_ONLY_EMBEDDER_FAILED, result.mode)
        assertEquals(2, result.hits.size)
        assertTrue(result.note!!.contains("Embedding request failed"))
        assertTrue(result.note!!.contains("EmbeddingUnavailable"))
    }

    @Test
    fun `an embedder that throws is a fallback and not a crash`() = runTest {
        val throwing = object : Embedder {
            override suspend fun embed(text: String): Result<FloatArray> =
                throw IllegalStateException("socket closed")
        }
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(keywordHits()),
            index = FixedIndex(emptyList()),
            embedder = throwing,
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.KEYWORD_ONLY_EMBEDDER_FAILED, result.mode)
        assertEquals(2, result.hits.size)
    }

    @Test
    fun `a throwing index falls back instead of dropping every keyword hit`() = runTest {
        val index = object : EmbeddingIndex {
            override suspend fun candidates(projectId: String, model: String, limit: Int): List<EmbeddedMessage> =
                throw IllegalStateException("database closed")
        }
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(keywordHits()),
            index = index,
            embedder = FixedEmbedder(Result.success(floatArrayOf(1f, 0f))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.KEYWORD_ONLY_INDEX_FAILED, result.mode)
        assertEquals(2, result.hits.size)
        assertTrue(result.note!!.contains("Stored vectors could not be read"))
    }

    @Test
    fun `an empty query vector is a failure not a zero score`() = runTest {
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(keywordHits()),
            index = FixedIndex(emptyList()),
            embedder = FixedEmbedder(Result.success(FloatArray(0))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.KEYWORD_ONLY_EMBEDDER_FAILED, result.mode)
        assertEquals(2, result.hits.size)
    }

    @Test
    fun `a vector of another dimension is skipped while the rest still rank`() = runTest {
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(emptyList()),
            index = FixedIndex(
                listOf(
                    embedded("bad", "wrong dimension", floatArrayOf(1f, 0f, 0f)),
                    embedded("good", "right dimension", floatArrayOf(1f, 0f)),
                ),
            ),
            embedder = FixedEmbedder(Result.success(floatArrayOf(1f, 0f))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.HYBRID, result.mode)
        assertEquals(listOf("good"), result.hits.map { it.messageId })
    }

    @Test
    fun `an empty index is an honest hybrid with a note`() = runTest {
        val rag = HybridProjectRag(
            keywords = RecordingKeywords(keywordHits()),
            index = FixedIndex(emptyList()),
            embedder = FixedEmbedder(Result.success(floatArrayOf(1f, 0f))),
            embeddingModel = "embed-a",
        )

        val result = rag.search("budget", projectId = "p1")

        assertEquals(RagMode.HYBRID, result.mode)
        assertNotNull(result.note)
        assertTrue(result.note!!.contains("No stored vectors"))
        assertEquals(2, result.hits.size)
    }

    @Test
    fun `the requested limit bounds the fused result`() = runTest {
        val rag = HybridProjectRag(keywords = RecordingKeywords(keywordHits()))

        val result = rag.search("budget", projectId = "p1", limit = 1)

        assertEquals(1, result.hits.size)
        assertEquals("m1", result.hits.single().messageId)
    }

    @Test
    fun `keyword terms are capped at the four SQL predicates`() {
        assertEquals(listOf("a", "b", "c", "d"), projectKeywordTerms("  a b   c d e f  "))
        assertEquals(emptyList<String>(), projectKeywordTerms("   "))
    }
}
