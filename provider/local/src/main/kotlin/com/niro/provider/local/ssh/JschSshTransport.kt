package com.niro.provider.local.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** One command already authorised by the caller's deny-first policy. */
data class SshCommand(
    val user: String,
    val host: String,
    val port: Int,
    val command: String,
    /** PEM/OpenSSH private key material, read by the caller from the Keystore-backed store. */
    val privateKeyPem: String,
    /** `SHA256:...` pin from the user's settings. Empty is refused, never trusted on first use. */
    val pinnedFingerprint: String,
)

sealed interface SshResult {
    /** The remote command ran; [stdout] is what it printed. */
    data class Output(val stdout: String) : SshResult

    data class Failure(val reason: String) : SshResult
}

/**
 * OpenSSH-style host key pinning.
 *
 * A pin is the SHA-256 digest of the raw key blob, base64 encoded without padding and prefixed with
 * `SHA256:`, the same value `ssh-keygen -lf` prints. Only the digest is compared: a server that
 * presents a different key is refused, and there is no trust-on-first-use branch to fall into.
 */
object HostKeyPin {

    private const val PREFIX = "SHA256:"

    /** Canonical `SHA256:<base64>` form, or null when [pin] is not a usable digest. */
    fun normalize(pin: String): String? {
        val trimmed = pin.trim()
        val bare = trimmed.removePrefix(PREFIX).removePrefix("sha256:")
        if (bare.isEmpty()) return null
        val digest = runCatching { Base64.getDecoder().decode(bare) }.getOrNull() ?: return null
        if (digest.isEmpty()) return null
        return PREFIX + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /** `SHA256:...` for one raw host key blob. */
    fun fingerprint(keyBlob: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
        return PREFIX + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    fun matches(pin: String, keyBlob: ByteArray): Boolean {
        val expected = normalize(pin) ?: return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.US_ASCII),
            fingerprint(keyBlob).toByteArray(Charsets.US_ASCII),
        )
    }
}

/**
 * The repository JSch consults during key exchange.
 *
 * `check` runs while the transport layer is still negotiating and before any credential is offered,
 * so a mismatch ends the connection with no authentication attempt. Returning [NOT_INCLUDED] rather
 * than [CHANGED] keeps a changed key and an unknown key on the same refusal path: both are "not the
 * pinned key", and the session is configured with `StrictHostKeyChecking=yes` so either one aborts.
 */
class PinnedHostKeyRepository(pin: String) : HostKeyRepository {

    private val expected: String = HostKeyPin.normalize(pin) ?: ""

    override fun check(host: String, key: ByteArray): Int =
        if (expected.isNotEmpty() && HostKeyPin.matches(expected, key)) {
            HostKeyRepository.OK
        } else {
            HostKeyRepository.NOT_INCLUDED
        }

    override fun add(hostkey: HostKey, ui: UserInfo) = Unit

    override fun remove(host: String, type: String) = Unit

    override fun remove(host: String, type: String, key: ByteArray) = Unit

    override fun getKnownHostsRepositoryID(): String = "niro-pinned-host-key"

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(host: String, type: String): Array<HostKey> = emptyArray()
}

/**
 * The SSH wire: JSch, one connection per command, host key pinned before authentication.
 *
 * Ordering is the safety property, not a detail. [JSch.hostKeyRepository] is installed before the
 * session exists, `StrictHostKeyChecking=yes` leaves JSch no "ask the user" path, and only
 * `publickey` is offered, so the private key never travels to an unverified peer. The command text
 * arrives already authorised by the caller's policy and is sent verbatim; this class does not
 * compose, quote or retry it.
 *
 * Nothing here persists the key. The caller owns where it came from and how it is wiped.
 */
class JschSshTransport(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val commandTimeoutMs: Int = DEFAULT_COMMAND_TIMEOUT_MS,
) {

    fun execute(request: SshCommand): SshResult {
        if (HostKeyPin.normalize(request.pinnedFingerprint) == null) {
            return SshResult.Failure("no usable host key pin for ${request.host}; refusing to connect")
        }
        if (request.privateKeyPem.isBlank()) {
            return SshResult.Failure("no private key material for ${request.host}")
        }
        val jsch = JSch()
        jsch.hostKeyRepository = PinnedHostKeyRepository(request.pinnedFingerprint)
        var session: Session? = null
        return try {
            jsch.addIdentity(IDENTITY, request.privateKeyPem.toByteArray(Charsets.UTF_8), null, null)
            val opened = jsch.getSession(request.user, request.host, request.port)
            session = opened
            opened.setConfig("StrictHostKeyChecking", "yes")
            opened.setConfig("PreferredAuthentications", "publickey")
            opened.timeout = commandTimeoutMs
            // Key exchange first: a key that does not match the pin ends the connection here,
            // before any authentication method is offered to the peer.
            opened.connect(connectTimeoutMs)
            runCommand(opened, request.command)
        } catch (e: JSchException) {
            SshResult.Failure(describe(e, request.host))
        } catch (e: IOException) {
            SshResult.Failure("the SSH connection to ${request.host} failed: ${e.message ?: "I/O error"}")
        } finally {
            runCatching { session?.disconnect() }
        }
    }

    private fun runCommand(session: Session, command: String): SshResult {
        val channel = session.openChannel("exec") as ChannelExec
        val stderr = ByteArrayOutputStream()
        return try {
            channel.setCommand(command)
            channel.setErrStream(stderr)
            val stdout = channel.inputStream
            channel.connect(commandTimeoutMs)
            val text = stdout.use { it.readBytes().toString(Charsets.UTF_8) }
            val exit = awaitExit(channel)
            if (exit != 0) {
                val detail = stderr.toString(Charsets.UTF_8.name()).trim()
                SshResult.Failure(
                    "the remote command exited with status $exit" + if (detail.isEmpty()) "" else ": $detail",
                )
            } else {
                SshResult.Output(text)
            }
        } finally {
            runCatching { channel.disconnect() }
        }
    }

    private fun awaitExit(channel: ChannelExec): Int {
        val deadline = System.currentTimeMillis() + commandTimeoutMs
        while (!channel.isClosed && System.currentTimeMillis() < deadline) {
            Thread.sleep(EXIT_POLL_MS)
        }
        return channel.exitStatus
    }

    private fun describe(error: JSchException, host: String): String {
        val message = error.message ?: ""
        return if (message.contains("HostKey") || message.contains("host key")) {
            "the host key for $host does not match the pin; the connection was refused before authentication"
        } else {
            "the SSH connection to $host failed: ${message.ifBlank { error::class.simpleName ?: "unknown error" }}"
        }
    }

    private companion object {
        const val IDENTITY: String = "niro-ssh"
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 15_000
        const val DEFAULT_COMMAND_TIMEOUT_MS: Int = 30_000
        const val EXIT_POLL_MS: Long = 20L
    }
}
