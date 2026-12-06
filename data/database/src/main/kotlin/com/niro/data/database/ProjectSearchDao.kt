package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query

/**
 * Keyword half of project retrieval, scoped by `conversations.projectId`.
 *
 * This is the same shape as [SessionSearchSql.KEYWORD] (case-insensitive LIKE, four fixed terms,
 * `substr` snippet) with one join added, because `messages` carries no project column and adding one
 * would need a rewrite of the hottest table. No new table and no FTS index: schema 7 already has the
 * message and conversation indices this query uses, so the keyword path keeps working on a database
 * that has never seen an embedding.
 */
object ProjectKeywordSql {

    const val KEYWORD = """
        SELECT m.id AS messageId,
               m.conversationId AS conversationId,
               m.role AS role,
               substr(m.content, 1, 400) AS snippet,
               m.createdAtEpochMs AS createdAtEpochMs
        FROM messages m
        JOIN conversations c ON c.id = m.conversationId
        WHERE c.projectId = :projectId
          AND (:term1 IS NULL OR m.content LIKE '%' || :term1 || '%')
          AND (:term2 IS NULL OR m.content LIKE '%' || :term2 || '%')
          AND (:term3 IS NULL OR m.content LIKE '%' || :term3 || '%')
          AND (:term4 IS NULL OR m.content LIKE '%' || :term4 || '%')
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """
}

/** One project-scoped keyword hit. [snippet] is already truncated in SQL to 400 characters. */
data class ProjectKeywordRow(
    val messageId: String,
    val conversationId: String,
    val role: String,
    val snippet: String,
    val createdAtEpochMs: Long,
)

@Dao
interface ProjectSearchDao {

    @Query(ProjectKeywordSql.KEYWORD)
    suspend fun keyword(
        projectId: String,
        term1: String?,
        term2: String?,
        term3: String?,
        term4: String?,
        hitLimit: Int,
    ): List<ProjectKeywordRow>
}
