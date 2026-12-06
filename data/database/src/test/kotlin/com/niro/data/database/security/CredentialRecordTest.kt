package com.niro.data.database.security

import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A malformed stored credential must read as "not configured", never as an exception on the send path.
 * These are the exact failure shapes a corrupted preference file, a partial restore or a foreign writer
 * can produce.
 */
class CredentialRecordTest {

    private val random = SecureRandom()

    @Test
    fun recordRoundTrips() {
        val iv = ByteArray(12).also(random::nextBytes)
        val ciphertext = ByteArray(48).also(random::nextBytes)
        val decoded = CredentialRecord.decode(CredentialRecord.encode(iv, ciphertext))
        assertNotNull(decoded)
        assertEquals(iv.toList(), decoded!!.iv.toList())
        assertEquals(ciphertext.toList(), decoded.ciphertext.toList())
    }

    @Test
    fun malformedRecordsFailClosed() {
        val validIv = Base64.getEncoder().encodeToString(ByteArray(12))
        val validCipher = Base64.getEncoder().encodeToString(ByteArray(32))
        val malformed = listOf(
            null,
            "",
            "no-separator-at-all",
            ":",
            ":$validCipher",
            "$validIv:",
            "$validIv:$validCipher:$validCipher",
            "not base64:$validCipher",
            "$validIv:not base64",
            // IV too short / too long.
            "${Base64.getEncoder().encodeToString(ByteArray(4))}:$validCipher",
            "${Base64.getEncoder().encodeToString(ByteArray(33))}:$validCipher",
            // Ciphertext that is only the GCM tag carries no plaintext.
            "$validIv:${Base64.getEncoder().encodeToString(ByteArray(16))}",
            "x".repeat(20_000),
        )
        malformed.forEach { stored ->
            assertNull("expected fail-closed decode for: ${stored?.take(24)}", CredentialRecord.decode(stored))
        }
    }

    @Test
    fun decodeNeverThrowsOnArbitraryInput() {
        val alphabet = "abcXYZ019+/=:_- \u0000\u00e9"
        repeat(500) {
            val length = random.nextInt(64)
            val garbage = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
            CredentialRecord.decode(garbage)
        }
    }

    // ------------------------------------------- typed read (absent vs unreadable vs readable)

    @Test
    fun aMissingRecordReadsAsAbsent() {
        assertEquals(CredentialRead.Absent, CredentialRead.of(stored = null) { error("must not decrypt") })
    }

    @Test
    fun aMalformedRecordReadsAsUnreadableWithoutThrowing() {
        val malformed = listOf("", "no-separator", ":", "not base64:AAAA", "x".repeat(20_000))
        malformed.forEach { stored ->
            val read = CredentialRead.of(stored) { error("must not decrypt a malformed record") }
            assertEquals(
                "expected MALFORMED_RECORD for '${stored.take(12)}', got $read",
                CredentialRead.Unreadable(CredentialRead.Reason.MALFORMED_RECORD),
                read,
            )
        }
    }

    @Test
    fun aWellFormedRecordThatCannotBeDecryptedReadsAsUnreadable() {
        val stored = CredentialRecord.encode(ByteArray(12).also(random::nextBytes), ByteArray(48).also(random::nextBytes))

        // This is the production shape of a rotated-away Keystore key: the record parses, the cipher
        // fails, and the caller must be able to tell that apart from "no key configured".
        val read = CredentialRead.of(stored) { null }

        assertEquals(CredentialRead.Unreadable(CredentialRead.Reason.UNDECRYPTABLE), read)
    }

    @Test
    fun aReadableRecordReadsAsReadable() {
        val iv = ByteArray(12).also(random::nextBytes)
        val ciphertext = ByteArray(48).also(random::nextBytes)
        val stored = CredentialRecord.encode(iv, ciphertext)

        val read = CredentialRead.of(stored) { record -> if (record.iv.toList() == iv.toList()) "sk-round-trip" else null }

        assertEquals(CredentialRead.Readable("sk-round-trip"), read)
    }

    @Test
    fun aRejectionCarriesNoRecordBytes() {
        val secretBytes = "c2stc2VjcmV0LWNpcGhlcnRleHQ="
        val stored = "${Base64.getEncoder().encodeToString(ByteArray(12))}:$secretBytes"
        val unreadable = CredentialRead.of(stored) { null } as CredentialRead.Unreadable
        val rendered = unreadable.toString() + unreadable.reason
        assertEquals(false, rendered.contains("c2stc2VjcmV0"))
        assertEquals(false, rendered.contains(secretBytes))
    }
}
