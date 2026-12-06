package com.niro.chat.lan

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory session tokens for the LAN surface.
 *
 * Tokens exist only in this process (a restart logs every browser out, which is the wanted
 * behaviour for an opt-in LAN UI) and are 256 random bits of base64url. Nothing is written to disk
 * and nothing is derived from the password.
 *
 * Expiry is absolute rather than sliding: a session that keeps being used still ends, so a phone
 * left on a desk stops serving after [ttlMs].
 */
class LanSessionStore(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxSessions: Int = MAX_SESSIONS,
    private val tokenFactory: () -> String = ::newToken,
) {

    private class Session(val expiresAtMs: Long)

    private val sessions = ConcurrentHashMap<String, Session>()

    fun issue(): String {
        pruneExpired()
        // Oldest first: a burst of logins cannot grow the map past the bound.
        while (sessions.size >= maxSessions) {
            val oldest = sessions.entries.minByOrNull { it.value.expiresAtMs }?.key ?: break
            sessions.remove(oldest)
        }
        val token = tokenFactory()
        sessions[token] = Session(clock() + ttlMs)
        return token
    }

    fun isValid(token: String?): Boolean {
        if (token.isNullOrEmpty() || !TOKEN_PATTERN.matches(token)) return false
        val session = sessions[token] ?: return false
        if (session.expiresAtMs <= clock()) {
            sessions.remove(token)
            return false
        }
        return true
    }

    fun revoke(token: String?) {
        if (token != null) sessions.remove(token)
    }

    fun revokeAll() {
        sessions.clear()
    }

    fun activeCount(): Int {
        pruneExpired()
        return sessions.size
    }

    private fun pruneExpired() {
        val now = clock()
        sessions.entries.removeIf { it.value.expiresAtMs <= now }
    }

    companion object {
        const val DEFAULT_TTL_MS = 12L * 60L * 60L * 1_000L
        const val MAX_SESSIONS = 8
        private val TOKEN_PATTERN = Regex("^[A-Za-z0-9_-]{20,128}$")

        fun newToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
