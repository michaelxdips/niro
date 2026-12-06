package com.niro.chat.data.rag

import com.niro.data.database.EmbeddingDao
import com.niro.data.database.ProjectSearchDao

/**
 * Room-backed read side of the embedding index.
 *
 * Thin on purpose: the only logic here is decoding the stored blob, and a row whose declared
 * dimension does not match its bytes is dropped instead of scored. Similarity lives in
 * [EmbeddingVector], which is unit-tested without a database.
 */
class RoomEmbeddingIndex(
    private val dao: EmbeddingDao,
    private val maxCandidates: Int = 200,
) : EmbeddingIndex {

    override suspend fun candidates(projectId: String, model: String, limit: Int): List<EmbeddedMessage> {
        val bounded = limit.coerceIn(1, maxCandidates)
        return dao.candidates(projectId = projectId, model = model, hitLimit = bounded).mapNotNull { row ->
            val vector = EmbeddingVector.decode(row.vector, row.dimension) ?: return@mapNotNull null
            EmbeddedMessage(
                messageId = row.messageId,
                conversationId = row.conversationId,
                snippet = row.snippet,
                role = row.role.lowercase(),
                vector = vector,
            )
        }
    }
}

/**
 * Room-backed keyword half, scoped by the conversation's project.
 *
 * A blank query returns no hits: the SQL turns an empty term list into "every row of the project",
 * which would be a search that answers a question nobody asked.
 */
class RoomProjectKeywordSearch(
    private val dao: ProjectSearchDao,
    private val maxHits: Int = 200,
) : ProjectKeywordSearch {

    override suspend fun search(projectId: String, text: String, limit: Int): List<KeywordMessage> {
        val terms = projectKeywordTerms(text)
        if (terms.isEmpty()) return emptyList()
        val rows = dao.keyword(
            projectId = projectId,
            term1 = terms.getOrNull(0),
            term2 = terms.getOrNull(1),
            term3 = terms.getOrNull(2),
            term4 = terms.getOrNull(3),
            hitLimit = limit.coerceIn(1, maxHits),
        )
        return rows.mapIndexed { index, row ->
            KeywordMessage(
                messageId = row.messageId,
                conversationId = row.conversationId,
                snippet = row.snippet,
                role = row.role.lowercase(),
                rank = index,
            )
        }
    }
}
