package com.niro.tool.builtin

import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Layer 2 floor. The important assertions are the negative ones: with the setting off nothing is
 * offered, and with it on, one refused command stays refused rather than being rewritten into
 * something that runs.
 */
class RemoteExecutionPolicyTest {

    /** Two real, decodable key blobs and their SHA-256 as `ssh-keygen -lf` prints them. */
    private val blob = "AAECAw=="
    private val blobPin = "SHA256:BU7ewdAhH2JP7Qy8qdT5QAsOSRxDdCryxbCr6/DJkNg"
    private val otherBlob = "AQIDBA=="
    private val otherPin = "SHA256:n2SnR+G5fxMfq7a0Rylsm28CAeefs8U1bmx36JtqgGo"
    private val host = RemoteHost(user = "niro", host = "example.test", port = 22)

    private fun enabled(denyGlobs: List<String> = emptyList(), pins: Map<String, String> = mapOf("example.test" to blobPin)) =
        RemoteExecutionPolicy(enabled = true, denyGlobs = denyGlobs, hostKeyPins = pins)

    private fun refusal(policy: RemoteExecutionPolicy, channel: RemoteChannel, command: String, target: RemoteHost? = host): String {
        val decision = policy.authorize(channel, command, target)
        assertTrue("expected a refusal for \"$command\" but got $decision", decision is RemoteDecision.Refused)
        return (decision as RemoteDecision.Refused).reason
    }

    @Test
    fun `while off nothing is offered and nothing is authorised`() {
        val off = RemoteExecutionPolicy(enabled = false)
        assertTrue(off.channels().isEmpty())
        for (channel in RemoteChannel.entries) {
            assertTrue(refusal(off, channel, "ls").contains("off"))
            assertTrue(refusal(off, channel, "echo hi").contains("off"))
        }
        assertNotNull(off.verifyHostKey(host, blob))
    }

    @Test
    fun `one plain command is allowed on both channels`() {
        val policy = enabled()
        assertEquals(RemoteDecision.Allowed("ls -la"), policy.authorize(RemoteChannel.TERMUX, "ls -la"))
        assertEquals(RemoteDecision.Allowed("ls -la"), policy.authorize(RemoteChannel.SSH, "  ls -la  ", host))
    }

    @Test
    fun `ssh is only offered once a host key is pinned`() {
        val withoutPins = RemoteExecutionPolicy(enabled = true)
        assertEquals(listOf(RemoteChannel.TERMUX), withoutPins.channels())
        assertEquals(setOf(RemoteChannel.TERMUX, RemoteChannel.SSH), enabled().channels().toSet())
    }

    @Test
    fun `shell composition is refused before any denylist is consulted`() {
        val policy = enabled()
        for (command in listOf(
            "ls; rm x",
            "ls && rm x",
            "ls || rm x",
            "ls | sh",
            "echo $(id)",
            "echo `id`",
            "cat a > b",
            "cat a < b",
            "ls\nrm x",
            "ls & ",
        )) {
            val reason = refusal(policy, RemoteChannel.TERMUX, command)
            assertTrue("$command: $reason", reason.contains("composition"))
        }
    }

    @Test
    fun `the denylist covers destruction and privilege escalation`() {
        val policy = enabled()
        val commands = listOf(
            "rm -rf /",
            "rm notes.txt",
            "sudo ls",
            "su -",
            "mkfs.ext4 /dev/block/sda",
            "dd if=/dev/zero of=/dev/block/sda",
            "reboot",
            "shutdown -h now",
            "pm uninstall com.niro",
            "am start -a android.intent.action.VIEW",
            "settings put global airplane_mode_on 1",
            "chmod 777 /data",
            "chown root /data",
            "mount -o rw,remount /system",
            "kill -9 1",
            "bash -c ls",
            "sh -c ls",
            "ssh other-host",
            "curl http://example.test",
            "wget http://example.test",
            "eval ls",
        )
        for (command in commands) {
            val reason = refusal(policy, RemoteChannel.TERMUX, command)
            assertTrue("$command should have been refused, was allowed", reason.isNotEmpty())
        }
    }

    @Test
    fun `an empty or absurdly long command is refused`() {
        val policy = enabled()
        assertTrue(refusal(policy, RemoteChannel.TERMUX, "   ").contains("empty"))
        assertTrue(refusal(policy, RemoteChannel.TERMUX, "ls " + "a".repeat(4_001)).contains("longer than"))
    }

    @Test
    fun `a user deny glob still wins`() {
        val policy = enabled(denyGlobs = listOf("*git push*"))
        assertTrue(refusal(policy, RemoteChannel.TERMUX, "git push origin main").contains("deny list"))
        assertEquals(RemoteDecision.Allowed("git status"), policy.authorize(RemoteChannel.TERMUX, "git status"))
    }

    @Test
    fun `ssh without a pinned host key is refused`() {
        val policy = RemoteExecutionPolicy(enabled = true, hostKeyPins = emptyMap())
        assertTrue(refusal(policy, RemoteChannel.SSH, "ls").contains("pinned host key"))
    }

    @Test
    fun `ssh with an unpinned host is refused even when other hosts are pinned`() {
        val policy = enabled()
        val elsewhere = RemoteHost(user = "niro", host = "other.test", port = 22)
        assertTrue(refusal(policy, RemoteChannel.SSH, "ls", elsewhere).contains("other.test"))
    }

    @Test
    fun `an ssh target with shell-hostile fields is refused`() {
        val policy = enabled()
        for (target in listOf(
            RemoteHost(user = "niro host.invalid", host = "example.test"),
            RemoteHost(user = "niro", host = "example.test; rm -rf /"),
            RemoteHost(user = "niro", host = "example.test", port = 0),
            RemoteHost(user = "niro", host = "example.test", port = 65_536),
            RemoteHost(user = "", host = "example.test"),
        )) {
            assertTrue(target.toString(), refusal(policy, RemoteChannel.SSH, "ls", target).isNotEmpty())
        }
    }

    @Test
    fun `a pinned host key verifies and a changed one does not`() {
        val policy = enabled()
        assertNull(policy.verifyHostKey(host, blob))
        assertNotNull(policy.verifyHostKey(host, otherBlob))
        assertTrue(policy.verifyHostKey(host, otherBlob)!!.contains("does not match the pin"))
    }

    @Test
    fun `a host that was never pinned cannot verify`() {
        val policy = enabled()
        val elsewhere = RemoteHost(user = "niro", host = "other.test")
        assertTrue(policy.verifyHostKey(elsewhere, blob)!!.contains("no pinned host key"))
    }

    @Test
    fun `a fingerprint is the sha256 of the key blob in ssh-keygen form`() {
        assertEquals(blobPin, SshHostKey.fingerprint(blob))
        assertEquals(otherPin, SshHostKey.fingerprint(otherBlob))
        assertNull(SshHostKey.fingerprint("not base64 %%%"))
        assertNull(SshHostKey.fingerprint(""))
        // Cross-check against an independent computation instead of trusting the helper twice.
        val expected = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(blob)))
        assertEquals(expected, SshHostKey.fingerprint(blob))
    }

    @Test
    fun `a known_hosts line parses to a pin and unusable lines are refused`() {
        val parsed = SshHostKey.parseKnownHostsLine("example.test,10.0.0.5 ssh-ed25519 $blob")
        assertNotNull(parsed)
        assertEquals(listOf("example.test", "10.0.0.5"), parsed!!.hosts)
        assertEquals("ssh-ed25519", parsed.keyType)
        assertEquals(blobPin, parsed.fingerprint)

        for (line in listOf(
            "",
            "# comment",
            "example.test ssh-ed25519",
            "|1|hash|hash ssh-ed25519 $blob",
            "@revoked * ssh-ed25519 $blob",
            "example.test garbage $blob",
        )) {
            assertNull("\"$line\" must not parse", SshHostKey.parseKnownHostsLine(line))
        }
    }
}
