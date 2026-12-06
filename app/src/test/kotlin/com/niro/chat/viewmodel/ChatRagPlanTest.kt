package com.niro.chat.viewmodel

import com.niro.chat.data.rag.Embedder
import com.niro.chat.data.rag.EmbeddingUnavailable
import com.niro.chat.data.rag.EmbeddingVector
import com.niro.chat.data.rag.RagHit
import com.niro.chat.data.rag.RagMode
import com.niro.chat.data.rag.RagResult
import com.niro.chat.data.rag.RagSettings
import com.niro.chat.data.rag.RagSource
import com.niro.data.database.EmbeddingCandidateRow
import com.niro.data.database.EmbeddingDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The indexer writes only when an embedder is configured, and the retrieval block states the mode
 * that produced it. Both are the difference between a hybrid answer and a keyword match wearing its
 * name.
 */
class ChatRagPlanTest {

    @Test
    fun `nothing is written when no embedder is configured`() = runBlocking {
        val dao = RecordingEmbeddingDao()
        var embedderCalls = 0
        val indexer = MessageEmbeddingIndexer(
            settings = { RagSettings() },
            embedder = { embedderCalls++; Embedder { Result.success(floatArrayOf(1f)) } },
            dao = { dao },
        )

        val outcome = indexer.index("m1", "c1", "p1", "hello", 5L)

        assertEquals(IndexOutcome.NOT_CONFIGURED, outcome)
        assertEquals(0, embedderCalls)
        assertTrue(dao.upserts.isEmpty())
    }

    @Test
    fun `a configured embedder stores the encoded vector with its source digest`() = runBlocking {
        val dao = RecordingEmbeddingDao()
        val vector = floatArrayOf(0.25f, -0.5f, 0.75f)
        val settings = RagSettings(enabled = true)
        val indexer = MessageEmbeddingIndexer(
            settings = { settings },
            embedder = { Embedder { Result.success(vector) } },
            dao = { dao },
        )

        val outcome = indexer.index("m1", "c1", "p1", "  hello world  ", 5L)

        assertEquals(IndexOutcome.INDEXED, outcome)
        assertNotNull(dao.upserts.singleOrNull())
        val row = dao.upserts.single()
        assertEquals("m1", row.messageId)
        assertEquals("c1", row.conversationId)
        assertEquals("p1", row.projectId)
        assertEquals(settings.model, row.model)
        assertEquals(3, row.dimension)
        assertArrayEquals(EmbeddingVector.encode(vector), row.vector)
        assertEquals(MessageEmbeddingIndexer.sourceHash("hello world"), row.sourceHash)
        assertEquals(5L, row.embeddedAtEpochMs)
    }

    @Test
    fun `blank text is skipped instead of embedding nothing`() = runBlocking {
        val dao = RecordingEmbeddingDao()
        val indexer = MessageEmbeddingIndexer(
            settings = { RagSettings(enabled = true) },
            embedder = { Embedder { Result.success(floatArrayOf(1f)) } },
            dao = { dao },
        )

        assertEquals(IndexOutcome.BLANK_TEXT, indexer.index("m1", "c1", null, "   ", 1L))
        assertTrue(dao.upserts.isEmpty())
    }

    @Test
    fun `a failed embedding writes nothing`() = runBlocking {
        val dao = RecordingEmbeddingDao()
        val indexer = MessageEmbeddingIndexer(
            settings = { RagSettings(enabled = true) },
            embedder = { Embedder { Result.failure(EmbeddingUnavailable("no key")) } },
            dao = { dao },
        )

        assertEquals(IndexOutcome.FAILED, indexer.index("m1", "c1", null, "hello", 1L))
        assertTrue(dao.upserts.isEmpty())
    }

    @Test
    fun `a hybrid result is labelled hybrid and carries no note`() {
        val block = projectContextBlock(
            RagResult(
                hits = listOf(hit(role = "assistant", snippet = "the cache is keyed by run id")),
                mode = RagMode.HYBRID,
                note = null,
            ),
        ) ?: throw AssertionError("a hybrid retrieval with hits must produce a context block")

        val text = block.text
        assertNull(block.note)
        assertTrue(text, text.contains("hybrid retrieval"))
        assertTrue(text, text.contains("1. [assistant] the cache is keyed by run id"))
    }

    @Test
    fun `a keyword-only result states its note and never reads as hybrid`() {
        val note = "Embedding request failed (EmbeddingUnavailable). Showing keyword matches only."
        val block = projectContextBlock(
            RagResult(
                hits = listOf(hit(role = "user", snippet = "cache discussion")),
                mode = RagMode.KEYWORD_ONLY_EMBEDDER_FAILED,
                note = note,
            ),
        ) ?: throw AssertionError("a keyword fallback with hits must produce a context block")

        val text = block.text
        assertEquals(note, block.note)
        assertTrue(text, text.contains("keyword only, embedding request failed - not hybrid"))
        assertTrue(text, text.contains(note))
    }

    @Test
    fun `an empty retrieval injects nothing and therefore warns about nothing`() {
        assertNull(projectContextBlock(RagResult(emptyList(), RagMode.KEYWORD_ONLY_NOT_CONFIGURED, "no embedder")))
    }

    private fun hit(role: String, snippet: String) = RagHit(
        messageId = "m1",
        conversationId = "c1",
        snippet = snippet,
        role = role,
        score = 0.9,
        sources = setOf(RagSource.KEYWORD),
    )

    private data class Upsert(
        val messageId: String,
        val model: String,
        val projectId: String?,
        val conversationId: String,
        val dimension: Int,
        val vector: ByteArray,
        val sourceHash: String,
        val embeddedAtEpochMs: Long,
    )

    private class RecordingEmbeddingDao : EmbeddingDao {
        val upserts = mutableListOf<Upsert>()

        override suspend fun upsert(
            messageId: String,
            model: String,
            projectId: String?,
            conversationId: String,
            dimension: Int,
            vector: ByteArray,
            sourceHash: String,
            embeddedAtEpochMs: Long,
        ) {
            upserts += Upsert(messageId, model, projectId, conversationId, dimension, vector, sourceHash, embeddedAtEpochMs)
        }

        override suspend fun candidates(projectId: String, model: String, hitLimit: Int): List<EmbeddingCandidateRow> =
            emptyList()

        override suspend fun countForProject(projectId: String, model: String): Int = 0
    }
}
