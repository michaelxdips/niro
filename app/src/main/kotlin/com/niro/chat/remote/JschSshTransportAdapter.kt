package com.niro.chat.remote

import com.niro.provider.local.ssh.JschSshTransport
import com.niro.provider.local.ssh.SshCommand
import com.niro.provider.local.ssh.SshResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Adapter from the app's [SshTransport] seam to the pinned wire in `:provider:local`.
 *
 * The seam stays where it is because the app owns the policy, the credential store and the consent
 * gate; the provider module only knows how to speak SSH. Everything that makes this safe happens
 * before a byte leaves: the deny-first command floor, the stored key read through the Keystore, and
 * the pin the transport must match during key exchange. Host keys are compared before authentication,
 * so a mismatched server never sees a username.
 */
class JschSshTransportAdapter : SshTransport {

    private val wire = JschSshTransport()

    override suspend fun execute(request: SshRequest): SshOutcome = withContext(Dispatchers.IO) {
        val result = wire.execute(
            SshCommand(
                user = request.user,
                host = request.host,
                port = request.port,
                command = request.command,
                privateKeyPem = request.privateKey,
                pinnedFingerprint = request.pinnedFingerprint,
            ),
        )
        when (result) {
            is SshResult.Output -> SshOutcome.Success(result.stdout)
            is SshResult.Failure -> SshOutcome.Failure(result.reason)
        }
    }
}
