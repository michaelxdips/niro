package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query

/**
 * SQL for the embedding table, written as constants so the JVM SQLite harness executes the exact
 * text the DAO compiles (same convention as [ChatSql] and [SessionSearchSql]).
 *
 * [UPSERT] is `INSERT OR REPLACE`, not a read-then-write: the composite primary key is the conflict
 * target, so one statement leaves exactly one row per `(messageId, model)` even when two indexer
 * passes race. The row is fully rewritten, which is why [MessageEmbeddingEntity.embeddedAtEpochMs]
 * is the caller's timestamp for this write and not a "first seen" value.
 *
 * [CANDIDATES] returns vectors only for one project and one model. It deliberately does not score
 * in SQL: SQLite has no cosine function without native extensions this build does not ship.
 */
object EmbeddingSql {

    const val UPSERT = """
        INSERT OR REPLACE INTO `message_embeddings`
            (`messageId`, `model`, `projectId`, `conversationId`, `dimension`, `vector`,
             `sourceHash`, `embeddedAtEpochMs`)
        VALUES (:messageId, :model, :projectId, :conversationId, :dimension, :vector,
                :sourceHash, :embeddedAtEpochMs)
    """

    const val CANDIDATES = """
        SELECT e.messageId AS messageId,
               e.conversationId AS conversationId,
               e.projectId AS projectId,
               e.dimension AS dimension,
               e.vector AS vector,
               e.embeddedAtEpochMs AS embeddedAtEpochMs,
               substr(m.content, 1, 400) AS snippet,
               m.role AS role
        FROM message_embeddings e
        JOIN messages m ON m.id = e.messageId
        WHERE e.projectId = :projectId
          AND e.model = :model
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """

    const val COUNT_FOR_PROJECT = """
        SELECT COUNT(*) FROM message_embeddings
        WHERE projectId = :projectId AND model = :model
    """
}

/**
 * One candidate row: the stored vector plus the snippet the transcript can show, never the whole
 * message body. `projectId` is nullable in the schema, so it is nullable here too.
 */
data class EmbeddingCandidateRow(
    val messageId: String,
    val conversationId: String,
    val projectId: String?,
    val dimension: Int,
    val vector: ByteArray,
    val embeddedAtEpochMs: Long,
    val snippet: String,
    val role: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddingCandidateRow) return false
        return messageId == other.messageId &&
            conversationId == other.conversationId &&
            projectId == other.projectId &&
            dimension == other.dimension &&
            vector.contentEquals(other.vector) &&
            embeddedAtEpochMs == other.embeddedAtEpochMs &&
            snippet == other.snippet &&
            role == other.role
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + conversationId.hashCode()
        result = 31 * result + (projectId?.hashCode() ?: 0)
        result = 31 * result + dimension
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + embeddedAtEpochMs.hashCode()
        result = 31 * result + snippet.hashCode()
        result = 31 * result + role.hashCode()
        return result
    }
}

@Dao
interface EmbeddingDao {

    @Query(EmbeddingSql.UPSERT)
    suspend fun upsert(
        messageId: String,
        model: String,
        projectId: String?,
        conversationId: String,
        dimension: Int,
        vector: ByteArray,
        sourceHash: String,
        embeddedAtEpochMs: Long,
    )

    @Query(EmbeddingSql.CANDIDATES)
    suspend fun candidates(
        projectId: String,
        model: String,
        hitLimit: Int,
    ): List<EmbeddingCandidateRow>

    @Query(EmbeddingSql.COUNT_FOR_PROJECT)
    suspend fun countForProject(projectId: String, model: String): Int
}
