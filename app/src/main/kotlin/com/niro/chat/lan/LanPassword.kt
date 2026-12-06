package com.niro.chat.lan

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Why a candidate password was refused. A refusal is final: nothing is stored. */
enum class PasswordProblem {
    EMPTY,
    TOO_SHORT,
    TOO_LONG,
    TOO_COMMON,
}

/**
 * PBKDF2-HMAC-SHA256 password handling for the opt-in LAN server.
 *
 * The server never stores or compares a plaintext password. [hash] produces
 * `pbkdf2-sha256$<iterations>$<salt>$<hash>`; [verify] recomputes the derivation and compares with
 * [MessageDigest.isEqual], so a wrong password costs the same as a right one.
 *
 * This class holds no state and no secret: a caller writes the resulting string through
 * [com.niro.chat.security.SecureCredentialStore]. There is no default password anywhere in this
 * file, by design.
 */
object LanPassword {

    /** OWASP 2023 floor for PBKDF2-HMAC-SHA256; the cookie makes brute force offline only. */
    const val DEFAULT_ITERATIONS = 210_000

    /** Shorter than this and a LAN guest could guess it between coffee refills. */
    const val MIN_LENGTH = 12

    /** Bounded so a paste of a novel cannot turn into an unbounded key derivation. */
    const val MAX_LENGTH = 1024

    private const val SCHEME = "pbkdf2-sha256"
    private const val SALT_BYTES = 16

    /**
     * A small deny list of values that ship as device defaults or appear in every wordlist first
     * page. Case-insensitive exact match only: this is a floor, not a strength meter.
     */
    private val common = setOf(
        "password",
        "password123",
        "password1234",
        "123456789012",
        "qwertyuiop12",
        "letmein12345",
        "administrator",
        "changeme1234",
        "niro",
        "niro12345678",
    )

    fun validate(password: CharArray): PasswordProblem? = when {
        password.isEmpty() -> PasswordProblem.EMPTY
        password.size < MIN_LENGTH -> PasswordProblem.TOO_SHORT
        password.size > MAX_LENGTH -> PasswordProblem.TOO_LONG
        common.contains(String(password).lowercase()) -> PasswordProblem.TOO_COMMON
        else -> null
    }

    /**
     * Derives a storable record. Returns null when the password fails [validate]: a weak password is
     * never hashed and never persisted, so "enabled without a usable password" cannot happen by
     * accident.
     */
    fun hash(password: CharArray, iterations: Int = DEFAULT_ITERATIONS): String? {
        if (validate(password) != null) return null
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return hashWithSalt(password, salt, iterations)
    }

    /** Test seam: same derivation with a fixed salt, so an encoded record is reproducible. */
    fun hashWithSalt(password: CharArray, salt: ByteArray, iterations: Int = DEFAULT_ITERATIONS): String {
        require(iterations >= 1_000) { "iteration count below the floor" }
        val derived = derive(password, salt, iterations)
        val encoder = Base64.getEncoder().withoutPadding()
        return "$SCHEME\$$iterations\$${encoder.encodeToString(salt)}\$${encoder.encodeToString(derived)}"
    }

    /**
     * True only for the exact password that produced [encoded]. A malformed or foreign record is a
     * refusal, never an exception: a corrupted preference must not crash the server thread.
     */
    fun verify(password: CharArray, encoded: String?): Boolean {
        val parts = encoded?.split('$') ?: return false
        if (parts.size != 4 || parts[0] != SCHEME) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1_000..2_000_000 } ?: return false
        if (password.isEmpty() || password.size > MAX_LENGTH) return false
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return false
        if (salt.isEmpty() || expected.isEmpty()) return false
        val actual = derive(password, salt, iterations)
        return MessageDigest.isEqual(expected, actual)
    }

    /** True when [encoded] is a record this build's [verify] can consume at all. */
    fun isUsableRecord(encoded: String?): Boolean {
        val parts = encoded?.split('$') ?: return false
        if (parts.size != 4 || parts[0] != SCHEME) return false
        parts[1].toIntOrNull()?.let { if (it in 1_000..2_000_000) Unit else return false } ?: return false
        return parts[2].isNotEmpty() && parts[3].isNotEmpty()
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
