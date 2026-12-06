package com.niro.data.database.security

/**
 * What a credential lookup actually found (parity audit: "corrupt key silently becomes no key").
 *
 * [SecureCredentialStore.get] answers with `null` for both "the user never configured a provider" and
 * "a record exists but cannot be read". The first is normal, the second must surface as
 * "the stored key could not be read" instead of sending an unauthenticated request. This type is the
 * distinction, and it carries no ciphertext, no plaintext and no exception message: only a value the
 * caller already had a right to see, or a reason *kind*.
 *
 * The classification itself is pure, so it is unit-tested on the JVM in
 * `CredentialRecordTest` (the decryption step is injected; on device it is the Keystore cipher).
 */
sealed interface CredentialRead {

    /** No record stored for this provider. Same state as a provider that was never configured. */
    data object Absent : CredentialRead

    /** A record exists but is not usable. [reason] is a fixed enum, never record content. */
    data class Unreadable(val reason: Reason) : CredentialRead

    /** The decrypted secret. Only callers that are about to authenticate should look at it. */
    data class Readable(val value: String) : CredentialRead

    enum class Reason {
        /** The stored string is not a well-formed `base64(iv):base64(ciphertext)` record. */
        MALFORMED_RECORD,

        /** The record parses but the cipher could not decrypt it (key rotated away, corrupt tag). */
        UNDECRYPTABLE,
    }

    companion object {
        /**
         * Classifies a stored record without touching Android: [decrypt] returns `null` when it cannot
         * produce plaintext (the production implementation swallows the platform exception and returns
         * `null`, so no provider/keystore detail reaches a log or a message).
         */
        fun of(stored: String?, decrypt: (CredentialRecord.Decoded) -> String?): CredentialRead {
            if (stored == null) return Absent
            val record = CredentialRecord.decode(stored) ?: return Unreadable(Reason.MALFORMED_RECORD)
            val plaintext = decrypt(record) ?: return Unreadable(Reason.UNDECRYPTABLE)
            return Readable(plaintext)
        }
    }
}
