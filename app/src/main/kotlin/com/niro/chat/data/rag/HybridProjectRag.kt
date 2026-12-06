package com.niro.chat.data.rag

import kotlinx.coroutines.CancellationException

/**
 * Semantic half of project retrieval: turns a query into a vector.
 *
 * A provider adapter, not a network call: the app binds [CloudEmbedder] in production and a fake in
 * tests. `Result` is used instead of exceptions because a missing embedder is a normal state, not an
 * error the caller should crash on.
 */
fun interface Embedder {
    suspend fun embed(text: String): Result<FloatArray>
}

/** One stored vector joined with the snippet the transcript can show. */
data class EmbeddedMessage(
    val messageId: String,
    val conversationId: String,
    val snippet: String,
    val role: String,
    val vector: FloatArray,
)

/**
 * Read side of the embedding table.
 *
 * Null in [HybridProjectRag] means "no semantic index in this build", which must be visible to the
 * user rather than reported as "no semantic matches".
 */
interface EmbeddingIndex {
    suspend fun candidates(projectId: String, model: String, limit: Int): List<EmbeddedMessage>
}

/** One keyword hit, with the rank the storage layer returned it at (0 is best). */
data class KeywordMessage(
    val messageId: String,
    val conversationId: String,
    val snippet: String,
    val role: String,
    val rank: Int,
)

fun interface ProjectKeywordSearch {
    suspend fun search(projectId: String, text: String, limit: Int): List<KeywordMessage>
}

enum class RagSource { VECTOR, KEYWORD }

data class RagHit(
    val messageId: String,
    val conversationId: String,
    val snippet: String,
    val role: String,
    val score: Double,
    val sources: Set<RagSource>,
)

/**
 * How a result was produced. [HYBRID] is the only mode where both halves ran; the three
 * `KEYWORD_ONLY` values are fallbacks and every one of them carries a note, so the UI can label the
 * downgrade instead of presenting keyword matches as semantic ones.
 */
enum class RagMode {
    HYBRID,
    KEYWORD_ONLY_NOT_CONFIGURED,
    KEYWORD_ONLY_EMBEDDER_FAILED,
    KEYWORD_ONLY_INDEX_FAILED,
}

data class RagResult(
    val hits: List<RagHit>,
    val mode: RagMode,
    /** Always set for a fallback mode. Null only when the hybrid path fully ran. */
    val note: String?,
) {
    val isFallback: Boolean get() = mode != RagMode.HYBRID
}

/**
 * Project retrieval that fuses stored passage vectors with the existing keyword search.
 *
 * Ranking is a fixed weighted sum: 0.6 for the clamped cosine of the passage vector, 0.4 for
 * `1 / (keywordRank + 1)`. A passage that both sides found keeps both contributions and reports both
 * sources, which is what makes the fusion visible instead of a black box. Ties break on message id so
 * the order is stable across runs.
 *
 * Degradation is per request and never silent: no embedder, a failed embed call, or an unreadable
 * vector table each return the keyword hits with a mode and a note that name the reason. The keyword
 * half always runs, so the user still gets results when the embedder is down.
 */
class HybridProjectRag(
    private val keywords: ProjectKeywordSearch,
    private val index: EmbeddingIndex? = null,
    private val embedder: Embedder? = null,
    private val embeddingModel: String = "",
) {

    /** True only when both halves exist and a model id ties the query vector to the stored vectors. */
    val semanticConfigured: Boolean
        get() = index != null && embedder != null && embeddingModel.isNotBlank()

    suspend fun search(query: String, projectId: String, limit: Int = DEFAULT_LIMIT): RagResult {
        val clean = query.trim()
        val effectiveLimit = limit.coerceIn(1, MAX_LIMIT)
        val keywordHits = keywords.search(projectId, clean, keywordPool(effectiveLimit))

        if (!semanticConfigured) {
            return RagResult(
                hits = fuse(emptyList(), keywordHits, effectiveLimit),
                mode = RagMode.KEYWORD_ONLY_NOT_CONFIGURED,
                note = NOTE_NOT_CONFIGURED,
            )
        }

        val queryVector = embedQuery(clean)
        if (queryVector.isFailure) {
            val reason = queryVector.exceptionOrNull()?.let { it::class.simpleName ?: "error" } ?: "error"
            return RagResult(
                hits = fuse(emptyList(), keywordHits, effectiveLimit),
                mode = RagMode.KEYWORD_ONLY_EMBEDDER_FAILED,
                note = "Embedding request failed ($reason). Showing keyword matches only.",
            )
        }

        val candidates = try {
            index!!.candidates(projectId, embeddingModel, vectorPool(effectiveLimit))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return RagResult(
                hits = fuse(emptyList(), keywordHits, effectiveLimit),
                mode = RagMode.KEYWORD_ONLY_INDEX_FAILED,
                note = "Stored vectors could not be read (${error::class.simpleName ?: "error"}). " +
                    "Showing keyword matches only.",
            )
        }

        val vector = queryVector.getOrThrow()
        val scored = candidates.mapNotNull { candidate ->
            val similarity = EmbeddingVector.cosine(vector, candidate.vector) ?: return@mapNotNull null
            candidate to similarity
        }

        return RagResult(
            hits = fuse(scored, keywordHits, effectiveLimit),
            mode = RagMode.HYBRID,
            note = if (scored.isEmpty()) {
                "No stored vectors matched this project yet. Keyword matches only."
            } else {
                null
            },
        )
    }

    private suspend fun embedQuery(clean: String): Result<FloatArray> = try {
        embedder!!.embed(clean).mapCatching { values ->
            require(values.isNotEmpty()) { "embedder returned an empty vector" }
            values
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private fun fuse(
        vectorHits: List<Pair<EmbeddedMessage, Double>>,
        keywordHits: List<KeywordMessage>,
        limit: Int,
    ): List<RagHit> {
        val scoreById = LinkedHashMap<String, RagHit>()
        vectorHits.forEach { (message, similarity) ->
            val contribution = VECTOR_WEIGHT * similarity.coerceAtLeast(0.0)
            val previous = scoreById[message.messageId]
            scoreById[message.messageId] = RagHit(
                messageId = message.messageId,
                conversationId = message.conversationId,
                snippet = message.snippet,
                role = message.role,
                score = (previous?.score ?: 0.0) + contribution,
                sources = (previous?.sources ?: emptySet()) + RagSource.VECTOR,
            )
        }
        keywordHits.forEach { hit ->
            val contribution = KEYWORD_WEIGHT * (1.0 / (hit.rank + 1))
            val previous = scoreById[hit.messageId]
            scoreById[hit.messageId] = RagHit(
                messageId = hit.messageId,
                conversationId = hit.conversationId,
                snippet = hit.snippet,
                role = hit.role,
                score = (previous?.score ?: 0.0) + contribution,
                sources = (previous?.sources ?: emptySet()) + RagSource.KEYWORD,
            )
        }
        return scoreById.values
            .sortedWith(compareByDescending<RagHit> { it.score }.thenBy { it.messageId })
            .take(limit)
    }

    private fun vectorPool(limit: Int): Int = (limit * VECTOR_POOL_FACTOR).coerceIn(limit, MAX_POOL)
    private fun keywordPool(limit: Int): Int = (limit * KEYWORD_POOL_FACTOR).coerceIn(limit, MAX_POOL)

    companion object {
        const val DEFAULT_LIMIT: Int = 8
        const val MAX_LIMIT: Int = 50

        /** Fixed weights, measured by the fusion test: a vector-only hit at cosine 1 still beats a rank 0 keyword hit. */
        const val VECTOR_WEIGHT: Double = 0.6
        const val KEYWORD_WEIGHT: Double = 0.4

        const val NOTE_NOT_CONFIGURED: String =
            "No embedder is configured. Showing keyword matches only."

        private const val VECTOR_POOL_FACTOR = 4
        private const val KEYWORD_POOL_FACTOR = 2
        private const val MAX_POOL = 200
    }
}

/**
 * Keyword terms for the project query. Four is the number of predicates the SQL has; extra words are
 * dropped here instead of silently changing the meaning of the query.
 */
fun projectKeywordTerms(text: String): List<String> =
    text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(4)
