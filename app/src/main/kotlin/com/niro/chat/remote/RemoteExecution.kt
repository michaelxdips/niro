package com.niro.chat.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead
import com.niro.tool.builtin.RemoteChannel
import com.niro.tool.builtin.RemoteDecision
import com.niro.tool.builtin.RemoteExecutionPolicy
import com.niro.tool.builtin.RemoteHost
import kotlinx.coroutines.flow.first

/**
 * The Termux `RUN_COMMAND` bridge.
 *
 * Nothing is probed or built until [RemoteExecutionPolicy] has allowed the command: while Layer 2 is
 * off, `intentFor` is unreachable because the controller never calls it, and even if it were called
 * the policy refuses first. The intent carries the command as a single `sh -c` argument, which the
 * policy has already proven contains no chaining or redirection.
 */
class TermuxRunCommand(private val context: Context) {

    /** True when the Termux app is visible to this app's `<queries>` entry. */
    fun installed(): Boolean = runCatching {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
    }.isSuccess

    fun intentFor(command: String, policy: RemoteExecutionPolicy): Result<Intent> {
        val decision = policy.authorize(RemoteChannel.TERMUX, command)
        if (decision is RemoteDecision.Refused) return Result.failure(IllegalStateException(decision.reason))
        return runCatching {
            Intent()
                .setComponent(ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE))
                .setAction(TERMUX_RUN_COMMAND_ACTION)
                .putExtra(EXTRA_PATH, TERMUX_SHELL)
                .putExtra(EXTRA_ARGUMENTS, arrayOf("-c", (decision as RemoteDecision.Allowed).command))
                .putExtra(EXTRA_BACKGROUND, true)
                .putExtra(EXTRA_SESSION_ACTION, "1")
        }
    }

    /** Starts the service. A platform refusal is reported, never retried through another path. */
    fun launch(command: String, policy: RemoteExecutionPolicy): Result<Unit> {
        val intent = intentFor(command, policy).getOrElse { return Result.failure(it) }
        if (!installed()) return Result.failure(IllegalStateException("Termux is not installed or not visible to Niro"))
        return runCatching { context.startService(intent) }
            .map { }
            .recoverCatching { error ->
                throw IllegalStateException(
                    "the platform refused to start Termux's command service: " +
                        (error.message ?: error::class.simpleName),
                )
            }
    }

    companion object {
        const val TERMUX_PACKAGE: String = "com.termux"
        const val TERMUX_RUN_COMMAND_SERVICE: String = "com.termux.app.RunCommandService"
        const val TERMUX_RUN_COMMAND_ACTION: String = "com.termux.RUN_COMMAND"
        const val TERMUX_SHELL: String = "/data/data/com.termux/files/usr/bin/sh"

        const val EXTRA_PATH: String = "com.termux.RUN_COMMAND_PATH"
        const val EXTRA_ARGUMENTS: String = "com.termux.RUN_COMMAND_ARGUMENTS"
        const val EXTRA_BACKGROUND: String = "com.termux.RUN_COMMAND_BACKGROUND"
        const val EXTRA_SESSION_ACTION: String = "com.termux.RUN_COMMAND_SESSION_ACTION"
    }
}

/** One SSH execution. The private key is materialised from the secure store, never from settings. */
data class SshRequest(
    val user: String,
    val host: String,
    val port: Int,
    val command: String,
    val privateKey: String,
    /** The pin the transport MUST compare the presented host key against before authenticating. */
    val pinnedFingerprint: String,
)

sealed interface SshOutcome {
    data class Success(val stdout: String) : SshOutcome

    data class Failure(val reason: String) : SshOutcome
}

/**
 * The wire. There is no implementation in this build: the SSH protocol needs a library that is not
 * on the classpath, and adding one is an integration decision, not something to fake.
 *
 * A transport that does not verify the presented host key against
 * [SshRequest.pinnedFingerprint] before sending the private key violates the only property that makes
 * this channel safe, and must not be installed.
 */
interface SshTransport {
    suspend fun execute(request: SshRequest): SshOutcome
}

/** Resolves the pinned target, checks the policy, reads the key from the secure store, then runs. */
class RemoteSshRunner(
    private val transport: SshTransport?,
    private val credentials: SecureCredentialStore,
) {

    suspend fun run(target: SshTargetConfig, command: String, policy: RemoteExecutionPolicy): Result<String> {
        val host = RemoteHost(target.user, target.host, target.port)
        host.validate()?.let { return Result.failure(IllegalArgumentException(it)) }
        val decision = policy.authorize(RemoteChannel.SSH, command, host)
        if (decision is RemoteDecision.Refused) return Result.failure(IllegalStateException(decision.reason))
        if (target.pinnedFingerprint.isBlank()) {
            return Result.failure(IllegalStateException("no host key is pinned for ${target.host}"))
        }
        val wire = transport
            ?: return Result.failure(
                IllegalStateException(
                    "this build has no SSH transport; the host key pin and the credential path are " +
                        "ready, but nothing can open a connection",
                ),
            )
        if (target.credentialId.isBlank()) {
            return Result.failure(IllegalStateException("no private key is stored for ${target.host}"))
        }
        val key = (credentials.read(target.credentialId) as? CredentialRead.Readable)?.value
            ?: return Result.failure(IllegalStateException("the stored private key for ${target.host} is unreadable"))
        return when (
            val outcome = wire.execute(
                SshRequest(
                    user = target.user,
                    host = target.host,
                    port = target.port,
                    command = (decision as RemoteDecision.Allowed).command,
                    privateKey = key,
                    pinnedFingerprint = target.pinnedFingerprint,
                ),
            )
        ) {
            is SshOutcome.Success -> Result.success(outcome.stdout)
            is SshOutcome.Failure -> Result.failure(IllegalStateException(outcome.reason))
        }
    }
}

/**
 * The only entry point a UI or a tool uses.
 *
 * It reads the settings first and returns an empty channel list while the master switch is off, so
 * no picker can show an entry and no probe runs: `PackageManager` is not touched, no intent is
 * built, no socket is opened, until the user has enabled the channel.
 */
class RemoteExecutionController(
    context: Context,
    private val store: Layer2SettingsStore,
    private val credentials: SecureCredentialStore,
    private val sshTransport: SshTransport? = null,
) {

    private val appContext = context.applicationContext
    // Built on first use, which cannot happen while the master switch is off: no Termux code is
    // touched, no package query is made, and nothing is handed to another app before then.
    private val termux: TermuxRunCommand by lazy { TermuxRunCommand(appContext) }
    private val ssh = RemoteSshRunner(sshTransport, credentials)

    suspend fun current(): Layer2Settings = store.settings.first()

    /** What a picker may offer. Empty when Layer 2 is off, and no probe is performed in that case. */
    suspend fun channels(): List<RemoteChannel> {
        val settings = current()
        if (!settings.enabled) return emptyList()
        return settings.channels(sshTransport != null).filter { channel ->
            channel != RemoteChannel.TERMUX || termux.installed()
        }
    }

    suspend fun run(
        channel: RemoteChannel,
        command: String,
        targetHost: String? = null,
    ): Result<String> {
        val settings = current()
        if (!settings.enabled) return Result.failure(IllegalStateException(OFF_MESSAGE))
        val policy = settings.policy()
        return when (channel) {
            RemoteChannel.TERMUX -> {
                if (!settings.termuxEnabled) {
                    return Result.failure(IllegalStateException("Termux execution is off in Settings"))
                }
                termux.launch(command, policy).map { "the command was handed to Termux" }
            }
            RemoteChannel.SSH -> {
                val requested = targetHost?.trim()?.takeIf { it.isNotEmpty() }
                val target = if (requested == null) {
                    settings.sshTargets.firstOrNull { it.pinnedFingerprint.isNotBlank() }
                        ?: return Result.failure(IllegalStateException("no SSH target with a pinned host key"))
                } else {
                    settings.sshTargets.firstOrNull {
                        it.host.equals(requested, ignoreCase = true) && it.pinnedFingerprint.isNotBlank()
                    } ?: return Result.failure(IllegalStateException("no pinned SSH target matching $requested"))
                }
                ssh.run(target, command, policy)
            }
        }
    }

    private companion object {
        const val OFF_MESSAGE = "execution on this device is off in Settings"
    }
}
