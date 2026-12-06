package com.niro.chat.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.niro.data.database.security.CredentialRead
import com.niro.data.database.security.CredentialRecord
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * BYOK credential storage.
 *
 * A random AES-256-GCM key lives in the Android Keystore and never leaves it; only ciphertext is
 * written to disk. There is deliberately no plaintext fallback: if the keystore key cannot be
 * created or used, the call throws instead of degrading security.
 *
 * Reads fail closed instead of throwing: an unreadable record (corrupted preference file, key rotated
 * away by a device restore) reads as `null`, which is the same state as "no key configured", so a send
 * reports "provider not configured" rather than crashing. Nothing about the record, its bytes or the
 * decryption failure is logged or included in an exception message (gap matrix PV-05).
 */
class SecureCredentialStore(context: Context) {

    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun put(providerId: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        preferences.edit().putString(providerId, CredentialRecord.encode(iv, ciphertext)).apply()
    }

    /**
     * Deprecated in favour of [read]: `null` here means either "no key configured" **or** "the stored
     * key is broken", and a caller that cannot tell the two apart sends an unauthenticated request
     * instead of telling the user their key is unreadable (parity audit). Kept only so existing callers
     * keep compiling; new code should use [read] and switch on [CredentialRead].
     */
    fun get(providerId: String): String? = (read(providerId) as? CredentialRead.Readable)?.value

    /**
     * Whether a record exists for [providerId] *at all*, true for an undecryptable record too, so a
     * settings screen can show "key stored (unreadable)" instead of "no key".
     */
    fun contains(providerId: String): Boolean = preferences.contains(providerId)

    /**
     * Typed read: [CredentialRead.Absent] (never configured), [CredentialRead.Unreadable] (record
     * present but broken) or [CredentialRead.Readable]. Never throws, never logs, and a failure reason
     * never carries record bytes or provider detail.
     */
    fun read(providerId: String): CredentialRead = CredentialRead.of(
        stored = preferences.getString(providerId, null),
        decrypt = ::decrypt,
    )

    /** Returns `null` instead of throwing: the platform exception can name the keystore provider. */
    private fun decrypt(record: CredentialRecord.Decoded): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, record.iv))
        String(cipher.doFinal(record.ciphertext), Charsets.UTF_8)
    } catch (_: Exception) {
        // Fail closed. The exception type is deliberately not surfaced: it can carry keystore
        // provider detail and would turn a corrupt record into a crash path.
        null
    }

    fun remove(providerId: String) {
        preferences.edit().remove(providerId).apply()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PREFS_NAME = "niro_credentials"
        const val KEY_ALIAS = "niro_credential_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
    }
}
