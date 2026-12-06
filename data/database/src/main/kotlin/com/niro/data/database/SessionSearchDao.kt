package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query
import com.niro.core.contracts.SessionHit
import com.niro.core.contracts.SessionSearchMode
import com.niro.core.contracts.SessionSearchPort
import com.niro.core.contracts.SessionSearchQuery
import com.niro.core.contracts.SessionSearchResult

/**
 * Search SQL over the existing tables, written as constants so the exact text Room compiles can be
 * exercised by the JVM SQLite harness (same convention as [ChatSql] and [ToolCallSql]).
 *
 * No new table and no FTS index: keyword and phrase search run on `messages.content` with SQLite's
 * default case-insensitive LIKE, tool search resolves through `tool_calls.messageId`, and the date
 * range uses the already indexed `createdAtEpochMs`. That keeps this wave free of a schema migration.
 * A message body is never returned whole: `substr` keeps a hit to a snippet.
 */
object SessionSearchSql {

    private const val SELECT_HIT = """
        SELECT m.conversationId AS conversationId,
               m.id AS messageId,
               m.role AS role,
               substr(m.content, 1, 400) AS snippet,
               m.createdAtEpochMs AS createdAtEpochMs
    """

    private const val FROM_MESSAGES = "\n        FROM messages m\n"

    private const val COMMON_FILTERS = """
        AND (:conversationId IS NULL OR m.conversationId = :conversationId)
        AND (:fromEpochMs IS NULL OR m.createdAtEpochMs >= :fromEpochMs)
        AND (:toEpochMs IS NULL OR m.createdAtEpochMs <= :toEpochMs)
    """

    const val KEYWORD = SELECT_HIT + ", NULL AS toolName, 0 AS isError" + FROM_MESSAGES + """
        WHERE (:term1 IS NULL OR m.content LIKE '%' || :term1 || '%')
          AND (:term2 IS NULL OR m.content LIKE '%' || :term2 || '%')
          AND (:term3 IS NULL OR m.content LIKE '%' || :term3 || '%')
          AND (:term4 IS NULL OR m.content LIKE '%' || :term4 || '%')
    """ + COMMON_FILTERS + """
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """

    const val PHRASE = SELECT_HIT + ", NULL AS toolName, 0 AS isError" + FROM_MESSAGES + """
        WHERE m.content LIKE '%' || :phrase || '%'
    """ + COMMON_FILTERS + """
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """

    const val TOOL_NAME = SELECT_HIT + ", tc.toolName AS toolName, tc.isError AS isError" + FROM_MESSAGES + """
        JOIN tool_calls tc ON tc.messageId = m.id
        WHERE tc.toolName = :toolName
          AND (:text IS NULL OR m.content LIKE '%' || :text || '%')
    """ + COMMON_FILTERS + """
        GROUP BY m.id
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """

    const val ROLE = SELECT_HIT + ", NULL AS toolName, 0 AS isError" + FROM_MESSAGES + """
        WHERE UPPER(m.role) = UPPER(:role)
          AND (:text IS NULL OR m.content LIKE '%' || :text || '%')
    """ + COMMON_FILTERS + """
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """

    const val DATE_RANGE = SELECT_HIT + ", NULL AS toolName, 0 AS isError" + FROM_MESSAGES + """
        WHERE (:text IS NULL OR m.content LIKE '%' || :text || '%')
    """ + COMMON_FILTERS + """
        ORDER BY m.createdAtEpochMs DESC
        LIMIT :hitLimit
    """
}

/** One hit row. `snippet` is already truncated in SQL; nothing here can exceed 400 characters. */
data class SessionSearchRow(
    val conversationId: String,
    val messageId: String,
    val role: String,
    val snippet: String,
    val createdAtEpochMs: Long,
    val toolName: String?,
    val isError: Boolean,
)

@Dao
interface SessionSearchDao {

    @Query(SessionSearchSql.KEYWORD)
    suspend fun searchKeyword(
        term1: String?,
        term2: String?,
        term3: String?,
        term4: String?,
        conversationId: String?,
        fromEpochMs: Long?,
        toEpochMs: Long?,
        hitLimit: Int,
    ): List<SessionSearchRow>

    @Query(SessionSearchSql.PHRASE)
    suspend fun searchPhrase(
        phrase: String,
        conversationId: String?,
        fromEpochMs: Long?,
        toEpochMs: Long?,
        hitLimit: Int,
    ): List<SessionSearchRow>

    @Query(SessionSearchSql.TOOL_NAME)
    suspend fun searchToolName(
        toolName: String,
        text: String?,
        conversationId: String?,
        fromEpochMs: Long?,
        toEpochMs: Long?,
        hitLimit: Int,
    ): List<SessionSearchRow>

    @Query(SessionSearchSql.ROLE)
    suspend fun searchRole(
        role: String,
        text: String?,
        conversationId: String?,
        fromEpochMs: Long?,
        toEpochMs: Long?,
        hitLimit: Int,
    ): List<SessionSearchRow>

    @Query(SessionSearchSql.DATE_RANGE)
    suspend fun searchDateRange(
        text: String?,
        conversationId: String?,
        fromEpochMs: Long?,
        toEpochMs: Long?,
        hitLimit: Int,
    ): List<SessionSearchRow>
}

/**
 * Adapts the DAO to the tool-facing port.
 *
 * One extra row is requested to answer "there are more matches" honestly, then dropped. Keyword
 * terms are capped at four because the SQL has four fixed predicates; extra words are ignored rather
 * than silently changing the meaning of a mode.
 */
class RoomSessionSearch(private val dao: SessionSearchDao) : SessionSearchPort {

    override suspend fun search(query: SessionSearchQuery): SessionSearchResult {
        val limit = query.limit.coerceIn(1, SessionSearchQuery.MAX_SESSION_SEARCH_LIMIT)
        val rows = when (query.mode) {
            SessionSearchMode.KEYWORD -> {
                val terms = query.text.orEmpty().trim().split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                    .take(MAX_KEYWORD_TERMS)
                dao.searchKeyword(
                    term1 = terms.getOrNull(0),
                    term2 = terms.getOrNull(1),
                    term3 = terms.getOrNull(2),
                    term4 = terms.getOrNull(3),
                    conversationId = query.conversationId,
                    fromEpochMs = query.fromEpochMs,
                    toEpochMs = query.toEpochMs,
                    hitLimit = limit + 1,
                )
            }
            SessionSearchMode.PHRASE -> dao.searchPhrase(
                phrase = query.text.orEmpty(),
                conversationId = query.conversationId,
                fromEpochMs = query.fromEpochMs,
                toEpochMs = query.toEpochMs,
                hitLimit = limit + 1,
            )
            SessionSearchMode.TOOL_NAME -> dao.searchToolName(
                toolName = query.toolName.orEmpty(),
                text = query.text,
                conversationId = query.conversationId,
                fromEpochMs = query.fromEpochMs,
                toEpochMs = query.toEpochMs,
                hitLimit = limit + 1,
            )
            SessionSearchMode.ROLE -> dao.searchRole(
                role = query.role.orEmpty(),
                text = query.text,
                conversationId = query.conversationId,
                fromEpochMs = query.fromEpochMs,
                toEpochMs = query.toEpochMs,
                hitLimit = limit + 1,
            )
            SessionSearchMode.DATE_RANGE -> dao.searchDateRange(
                text = query.text,
                conversationId = query.conversationId,
                fromEpochMs = query.fromEpochMs,
                toEpochMs = query.toEpochMs,
                hitLimit = limit + 1,
            )
        }
        val truncated = rows.size > limit
        return SessionSearchResult(
            mode = query.mode,
            hits = rows.take(limit).map { row ->
                SessionHit(
                    conversationId = row.conversationId,
                    messageId = row.messageId,
                    role = row.role.lowercase(),
                    snippet = row.snippet,
                    createdAtEpochMs = row.createdAtEpochMs,
                    toolName = row.toolName,
                    isError = row.isError,
                )
            },
            truncated = truncated,
        )
    }

    private companion object {
        const val MAX_KEYWORD_TERMS: Int = 4
    }
}
