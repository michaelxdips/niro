package com.niro.data.database.security

import java.util.Base64

/**
 * On-disk format of one stored provider credential: `base64(iv):base64(ciphertext)`.
 *
 * The format lives in the data module (not next to the Keystore code) so it can be unit-tested on the
 * JVM: the crypto needs Android, the *record* does not. [decode] fails closed, a malformed,
 * truncated or foreign record returns `null` instead of throwing, because a corrupted preference file
 * must read as "no credential configured" and never as a crash on the send path (gap matrix PV-05).
 *
 * It never logs, and no returned value or thrown message contains the stored bytes.
 */
object CredentialRecord {

    private const val SEPARATOR = ':'

    /** Upper bound on a plausible record; anything larger is garbage, not a key. */
    private const val MAX_RECORD_CHARS = 16 * 1024

    /** AES-GCM nonce sizes Android Keystore produces (12 bytes today, 16 tolerated for older files). */
    private const val MIN_IV_BYTES = 12
    private const val MAX_IV_BYTES = 16

    /** AES-GCM appends a 16-byte tag; a record at or below that carries no plaintext. */
    private const val GCM_TAG_BYTES = 16

    class Decoded(val iv: ByteArray, val ciphertext: ByteArray)

    fun encode(iv: ByteArray, ciphertext: ByteArray): String =
        Base64.getEncoder().encodeToString(iv) + SEPARATOR + Base64.getEncoder().encodeToString(ciphertext)

    fun decode(stored: String?): Decoded? {
        if (stored == null || stored.isEmpty() || stored.length > MAX_RECORD_CHARS) return null
        val separator = stored.indexOf(SEPARATOR)
        if (separator <= 0) return null
        if (stored.indexOf(SEPARATOR, separator + 1) >= 0) return null
        val iv = decodeBase64(stored.substring(0, separator)) ?: return null
        val ciphertext = decodeBase64(stored.substring(separator + 1)) ?: return null
        if (iv.size !in MIN_IV_BYTES..MAX_IV_BYTES) return null
        if (ciphertext.size <= GCM_TAG_BYTES) return null
        return Decoded(iv, ciphertext)
    }

    private fun decodeBase64(text: String): ByteArray? = try {
        // The basic decoder (strict, padded) is the same alphabet android.util.Base64.NO_WRAP writes.
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}
