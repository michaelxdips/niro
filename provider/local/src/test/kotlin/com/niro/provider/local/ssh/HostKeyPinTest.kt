package com.niro.provider.local.ssh

import com.jcraft.jsch.HostKeyRepository
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pin is the only thing standing between a private key and an unknown server, so it is checked
 * in isolation as well as through the repository JSch consults during key exchange.
 */
class HostKeyPinTest {

    private val key = ByteArray(64) { (it * 7).toByte() }
    private val otherKey = ByteArray(64) { (it * 11 + 3).toByte() }

    private fun digestOf(blob: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(blob)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    @Test
    fun `the fingerprint is the ssh-keygen shape`() {
        val fingerprint = HostKeyPin.fingerprint(key)

        assertEquals(digestOf(key), fingerprint)
        assertTrue(fingerprint.startsWith("SHA256:"))
        assertFalse(fingerprint.contains("="))
    }

    @Test
    fun `a pin is accepted with or without its prefix and padding`() {
        val canonical = HostKeyPin.fingerprint(key)
        val bare = canonical.removePrefix("SHA256:")

        assertEquals(canonical, HostKeyPin.normalize(canonical))
        assertEquals(canonical, HostKeyPin.normalize(bare))
        assertEquals(canonical, HostKeyPin.normalize("sha256:$bare"))
        assertTrue(HostKeyPin.matches(bare, key))
    }

    @Test
    fun `a pin that is not a digest is not usable`() {
        assertNull(HostKeyPin.normalize(""))
        assertNull(HostKeyPin.normalize("   "))
        assertNull(HostKeyPin.normalize("SHA256:"))
        assertNull(HostKeyPin.normalize("not base64 !!"))
        assertFalse(HostKeyPin.matches("", key))
    }

    @Test
    fun `a mismatched host key is refused by the repository JSch consults`() {
        val repository = PinnedHostKeyRepository(HostKeyPin.fingerprint(key))

        // Session.connect() calls exactly this during key exchange, before userauth begins.
        assertEquals(HostKeyRepository.NOT_INCLUDED, repository.check("example.test", otherKey))
        assertEquals(HostKeyRepository.OK, repository.check("example.test", key))
    }

    @Test
    fun `a repository built without a pin refuses every key`() {
        val repository = PinnedHostKeyRepository("")

        assertEquals(HostKeyRepository.NOT_INCLUDED, repository.check("example.test", key))
        assertEquals(HostKeyRepository.NOT_INCLUDED, repository.check("example.test", otherKey))
        assertEquals(0, repository.getHostKey().size)
    }

    @Test
    fun `the transport refuses to dial when no pin is set`() {
        val started = System.currentTimeMillis()

        val result = JschSshTransport().execute(
            SshCommand(
                user = "root",
                // TEST-NET-1: unroutable on purpose, so a dial attempt would hang rather than pass.
                host = "192.0.2.1",
                port = 22,
                command = "uptime",
                privateKeyPem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\n",
                pinnedFingerprint = "",
            ),
        )

        assertTrue(result is SshResult.Failure)
        assertTrue((result as SshResult.Failure).reason.contains("host key pin"))
        assertTrue("refusal must not open a socket", System.currentTimeMillis() - started < 2_000)
    }

    @Test
    fun `unreadable key material fails instead of authenticating`() {
        val result = JschSshTransport(connectTimeoutMs = 2_000).execute(
            SshCommand(
                user = "root",
                host = "127.0.0.1",
                port = 1,
                command = "uptime",
                privateKeyPem = "not a private key",
                pinnedFingerprint = HostKeyPin.fingerprint(key),
            ),
        )

        assertTrue(result is SshResult.Failure)
        assertNotEquals("", (result as SshResult.Failure).reason)
    }
}
