package com.niro.core.presentation

/**
 * Submission acknowledgment ledger, the non-UI half of "a rejected send must never erase the draft".
 *
 * The composer cannot know synchronously whether a send was admitted: the engine answers on a
 * coroutine. Three failures follow from that gap:
 *
 * 1. **Clearing too early**, a rejected admission (busy, no provider, no model, empty) must leave the
 *    text and attachments untouched.
 * 2. **Clearing the wrong draft**, an acknowledgment for an older submission in the same draft must
 *    not clear text or chips edited afterwards.
 * 3. **Cross-chat superseding**, a submission started in chat B must never mark an in-flight
 *    submission in chat A as stale.
 *
 * Callers scope submissions by conversation or unsent draft key via [begin(scopeKey)] and resolve
 * them with [acknowledge(scopeKey, token, accepted, queued)]. When an unsent new-chat draft is
 * persisted into a conversation, [migrate] transfers pending token ownership without losing it.
 */
class SubmissionLedger {

    /** Result the composer must act on. */
    enum class Ack {
        /** Accepted for direct generation: clear this draft once. */
        CLEAR_DRAFT,

        /** Accepted into the queue: clear this draft once (the turn is durable in the queue). */
        CLEAR_DRAFT_QUEUED,

        /** Rejected: keep the text and attachments. */
        KEEP_DRAFT,

        /** A later submission in this scope superseded this token: do not touch the draft. */
        STALE,
    }

    private data class ScopeState(
        var current: Long = 0L,
        var decided: Long = 0L,
    )

    private var nextToken: Long = 0L
    private val scopes = mutableMapOf<String, ScopeState>()

    /** Registers a submission in the default scope and returns its token. */
    fun begin(): Long = begin(DEFAULT_SCOPE)

    /** Registers a submission scoped to [scopeKey] and returns its globally unique token. */
    @Synchronized
    fun begin(scopeKey: String): Long {
        nextToken += 1
        val state = scopes.getOrPut(scopeKey) { ScopeState() }
        state.current = nextToken
        return nextToken
    }

    /** The submission the default scope is currently waiting on, or null when nothing is pending. */
    val pendingToken: Long? get() = pendingToken(DEFAULT_SCOPE)

    /** The submission [scopeKey] is currently waiting on, or null when nothing is pending. */
    @Synchronized
    fun pendingToken(scopeKey: String): Long? {
        val state = scopes[scopeKey] ?: return null
        return state.current.takeIf { it != 0L && state.decided < it }
    }

    /** Resolves one submission in the default scope. */
    fun acknowledge(token: Long, accepted: Boolean, queued: Boolean = false): Ack =
        acknowledge(DEFAULT_SCOPE, token, accepted, queued)

    /**
     * Resolves one submission in [scopeKey]. [accepted] is the engine's admission result; queued and
     * direct both mean "the turn exists durably", rejected means "the caller still owns the draft".
     */
    @Synchronized
    fun acknowledge(
        scopeKey: String,
        token: Long,
        accepted: Boolean,
        queued: Boolean = false,
    ): Ack {
        val state = scopes[scopeKey] ?: return Ack.STALE
        return when {
            token != state.current -> Ack.STALE
            token <= state.decided -> Ack.STALE
            !accepted -> {
                state.decided = token
                Ack.KEEP_DRAFT
            }
            else -> {
                state.decided = token
                if (queued) Ack.CLEAR_DRAFT_QUEUED else Ack.CLEAR_DRAFT
            }
        }
    }

    /** Transfers pending ledger state when an unsent draft becomes a persisted conversation. */
    @Synchronized
    fun migrate(fromScopeKey: String, toScopeKey: String) {
        if (fromScopeKey == toScopeKey) return
        val source = scopes.remove(fromScopeKey) ?: return
        val target = scopes[toScopeKey]
        if (target == null || source.current > target.current) {
            scopes[toScopeKey] = source
        }
    }

    /** Drops scope tracking when a conversation is deleted. */
    @Synchronized
    fun forget(scopeKey: String) {
        scopes.remove(scopeKey)
    }

    /** Forgets the pending submission in the default scope without deciding it. */
    fun cancel(token: Long) = cancel(DEFAULT_SCOPE, token)

    /** Forgets the pending submission in [scopeKey] without deciding it. */
    @Synchronized
    fun cancel(scopeKey: String, token: Long) {
        val state = scopes[scopeKey] ?: return
        if (token == state.current && state.decided < token) state.decided = token
    }

    private companion object {
        const val DEFAULT_SCOPE = ""
    }
}
