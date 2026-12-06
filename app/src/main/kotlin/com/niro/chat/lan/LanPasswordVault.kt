package com.niro.chat.lan

import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead

/**
 * Where the PBKDF2 record lives.
 *
 * The interface exists so the controller and the handler can be tested with an in-memory vault, and
 * so the only production implementation is the Keystore-backed one. A plaintext password never
 * enters this type: [store] hashes before writing, [readHash] returns the derived record.
 */
interface LanPasswordVault {

    fun readHash(): String?

    /** Returns null when stored, or the refusal reason. A refused password is not written. */
    fun store(password: CharArray): PasswordProblem?

    fun clear()

    fun hasUsablePassword(): Boolean = LanPassword.isUsableRecord(readHash())
}

/**
 * Stores the derived record through [SecureCredentialStore] (AES-256-GCM, Android Keystore).
 *
 * Even though a PBKDF2 record is not reversible, it is treated as a secret: an attacker with the
 * file plus a weak password can still grind it offline, and the store already exists.
 */
class KeystoreLanPasswordVault(
    private val credentials: SecureCredentialStore,
    private val credentialId: String = DEFAULT_CREDENTIAL_ID,
) : LanPasswordVault {

    override fun readHash(): String? =
        (credentials.read(credentialId) as? CredentialRead.Readable)?.value

    override fun store(password: CharArray): PasswordProblem? {
        val problem = LanPassword.validate(password)
        if (problem != null) return problem
        val record = LanPassword.hash(password) ?: return PasswordProblem.EMPTY
        credentials.put(credentialId, record)
        return null
    }

    override fun clear() {
        credentials.remove(credentialId)
    }

    companion object {
        const val DEFAULT_CREDENTIAL_ID = "lan:server-password"
    }
}

/**
 * Per-address login throttle.
 *
 * Five failures inside five minutes blocks an address for the rest of the window. The check and the
 * failure record are separate calls so a successful login can clear a stale count, and every value
 * is derived from the injected clock so the behaviour is testable.
 */
class LanLoginThrottle(
    private val maxFailures: Int = 5,
    private val windowMs: Long = 5L * 60L * 1_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private class Entry(val failures: Int, val firstFailureAtMs: Long)

    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    fun isBlocked(key: String): Boolean = failures(key) >= maxFailures

    fun retryAfterSeconds(key: String): Long {
        val entry = entries[key] ?: return 0
        val remaining = entry.firstFailureAtMs + windowMs - clock()
        return if (remaining <= 0) 0 else (remaining + 999) / 1_000
    }

    fun recordFailure(key: String) {
        val now = clock()
        entries.compute(key) { _, existing ->
            when {
                existing == null || existing.firstFailureAtMs + windowMs <= now -> Entry(1, now)
                else -> Entry(existing.failures + 1, existing.firstFailureAtMs)
            }
        }
    }

    fun recordSuccess(key: String) {
        entries.remove(key)
    }

    private fun failures(key: String): Int {
        val entry = entries[key] ?: return 0
        if (entry.firstFailureAtMs + windowMs <= clock()) {
            entries.remove(key)
            return 0
        }
        return entry.failures
    }
}
