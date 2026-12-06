package com.niro.core.contracts

/**
 * The five ways `session_search` may look into history. Each one has a different SQL shape, so the
 * mode is an explicit enum instead of a bag of optional flags the caller could combine into a query
 * nobody can reason about.
 */
enum class SessionSearchMode {
    /** Every word appears somewhere in the message body. */
    KEYWORD,

    /** The exact phrase appears, including its spacing. */
    PHRASE,

    /** Messages that carry the result of the named tool. */
    TOOL_NAME,

    /** Messages written by one role: user, assistant, tool or system. */
    ROLE,

    /** Messages inside a created-at range. */
    DATE_RANGE,
}

data class SessionSearchQuery(
    val mode: SessionSearchMode,
    val text: String? = null,
    val role: String? = null,
    val toolName: String? = null,
    val fromEpochMs: Long? = null,
    val toEpochMs: Long? = null,
    val conversationId: String? = null,
    val limit: Int = DEFAULT_SESSION_SEARCH_LIMIT,
) {
    companion object {
        const val DEFAULT_SESSION_SEARCH_LIMIT: Int = 20
        const val MAX_SESSION_SEARCH_LIMIT: Int = 100
    }
}

/** One history row, already trimmed for the model: a snippet, never a whole 50 KB tool output. */
data class SessionHit(
    val conversationId: String,
    val messageId: String,
    val role: String,
    val snippet: String,
    val createdAtEpochMs: Long,
    val toolName: String? = null,
    val isError: Boolean = false,
)

data class SessionSearchResult(
    val mode: SessionSearchMode,
    val hits: List<SessionHit>,
    val truncated: Boolean = false,
)

/**
 * History access owned by `data:database`.
 *
 * The tool lives in `tool:builtin` and must not open a Room database itself, so the search travels
 * through this port. A missing implementation means "history search is not wired in this build" and
 * the tool says exactly that instead of returning an empty list that would read as "no matches".
 */
interface SessionSearchPort {
    suspend fun search(query: SessionSearchQuery): SessionSearchResult
}
