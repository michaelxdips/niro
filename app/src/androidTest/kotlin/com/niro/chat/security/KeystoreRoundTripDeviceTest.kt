package com.niro.chat.security

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.data.database.security.CredentialRead
import com.niro.data.database.security.CredentialRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * [SecureCredentialStore] against the real Android Keystore: a round trip that proves ciphertext (not
 * plaintext) is on disk, and a tampered record that must fail closed instead of returning garbage.
 *
 * The keystore key itself is shared with the app (same alias) and is never deleted here; only a
 * uniquely named test provider entry is written and removed.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreRoundTripDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = SecureCredentialStore(context)
    private val providerId = "androidtest-${UUID.randomUUID()}"

    @After
    fun removeTestRecord() {
        store.remove(providerId)
    }

    @Test
    fun encryptThenDecryptReturnsTheOriginalSecret() {
        store.put(providerId, SECRET)

        // A second instance re-reads the same keystore key, i.e. the key survives the writer.
        val read = SecureCredentialStore(context).read(providerId)
        assertTrue("expected Readable, was $read", read is CredentialRead.Readable)
        assertEquals(SECRET, (read as CredentialRead.Readable).value)
        assertEquals(SECRET, store.get(providerId))
        assertTrue(store.contains(providerId))

        // Only an AES-GCM record is on disk; the plaintext never appears in it.
        val stored = preferences().getString(providerId, null)
        assertTrue("no record was written", stored != null)
        assertFalse("plaintext leaked into the record", stored!!.contains(SECRET))
        assertTrue("record is not a well-formed iv:ciphertext pair", CredentialRecord.decode(stored) != null)
    }

    @Test
    fun tamperedCiphertextFailsClosedAsUnreadable() {
        store.put(providerId, SECRET)
        val stored = preferences().getString(providerId, null)!!
        val decoded = CredentialRecord.decode(stored)!!

        val tampered = decoded.ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0x01).toByte()
        preferences().edit()
            .putString(providerId, CredentialRecord.encode(decoded.iv, tampered))
            .commit()

        val read = store.read(providerId)
        assertTrue("tampered record must be Unreadable, was $read", read is CredentialRead.Unreadable)
        assertEquals(
            CredentialRead.Reason.UNDECRYPTABLE,
            (read as CredentialRead.Unreadable).reason,
        )
        // The legacy accessor must not hand garbage to a caller; it degrades to "no key".
        assertNull(store.get(providerId))
        // The record is still there, so a settings screen can say "stored but unreadable".
        assertTrue(store.contains(providerId))
    }

    private fun preferences() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private companion object {
        /** Long enough that a partial or garbage decrypt would be obvious. */
        const val SECRET = "sk-androidtest-0123456789-abcdefghijklmnop"

        /** On-disk preference file name, part of the store's storage contract. */
        const val PREFS_NAME = "niro_credentials"
    }
}
