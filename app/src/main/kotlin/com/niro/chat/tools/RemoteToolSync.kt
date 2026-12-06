package com.niro.chat.tools

import com.niro.chat.remote.Layer2Settings
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.clampUtf8
import com.niro.tool.builtin.OutputLimits
import com.niro.tool.builtin.RemoteChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Keeps Layer 2 remote execution tools (`termux_exec` and `ssh_exec`) in step with
 * [Layer2Settings].
 *
 * Off by default means absent: when [Layer2Settings.enabled] is false, zero tools are registered
 * and [termuxInstalled] is never probed, so PackageManager is untouched until explicit opt-in.
 */
class RemoteToolSync(
    private val registry: ToolRegistry,
    private val sshTransportAvailable: Boolean,
    private val termuxInstalled: () -> Boolean,
    private val runner: suspend (channel: RemoteChannel, command: String, targetHost: String?) -> Result<String>,
    private val limits: OutputLimits = OutputLimits(),
) {

    fun apply(settings: Layer2Settings): List<String> {
        if (!settings.enabled) {
            registry.unregister(TERMUX_EXEC)
            registry.unregister(SSH_EXEC)
            return emptyList()
        }
        val registered = ArrayList<String>(2)
        if (settings.termuxEnabled && termuxInstalled()) {
            registry.register(TermuxExecTool())
            registered += TERMUX_EXEC
        } else {
            registry.unregister(TERMUX_EXEC)
        }
        val hasPinnedSsh = sshTransportAvailable && settings.sshTargets.any { it.pinnedFingerprint.isNotBlank() }
        if (hasPinnedSsh) {
            registry.register(SshExecTool())
            registered += SSH_EXEC
        } else {
            registry.unregister(SSH_EXEC)
        }
        return registered
    }

    private inner class TermuxExecTool : ToolProvider {
        override val name: String = TERMUX_EXEC

        override val description: String =
            "Run a single non-chained shell command via Termux on this device. Subject to the Layer 2 deny floor."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "command":{"type":"string","description":"Single command to run in Termux (no pipes, chains, or redirects)."}
            },"required":["command"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult =
            executeRemote(RemoteChannel.TERMUX, argumentsJson, includeHost = false)
    }

    private inner class SshExecTool : ToolProvider {
        override val name: String = SSH_EXEC

        override val description: String =
            "Run a single non-chained command on a pinned SSH host. Subject to host-key pinning and the Layer 2 deny floor."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "command":{"type":"string","description":"Single command to run on the SSH host (no pipes, chains, or redirects)."},
              "host":{"type":"string","description":"Optional pinned SSH host name or IP when multiple targets exist."}
            },"required":["command"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult =
            executeRemote(RemoteChannel.SSH, argumentsJson, includeHost = true)
    }

    private suspend fun executeRemote(
        channel: RemoteChannel,
        argumentsJson: String,
        includeHost: Boolean,
    ): ToolResult {
        val args = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("arguments are not a JSON object")
        val command = args.stringArg("command")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.Failure("missing required argument: command")
        val host = if (includeHost) args.stringArg("host")?.takeIf { it.isNotBlank() } else null
        return runner(channel, command, host).fold(
            onSuccess = { output -> ToolResult.Success(clampUtf8(output, limits.maxBytes)) },
            onFailure = { error -> ToolResult.Failure(error.message ?: "remote execution failed") },
        )
    }

    private fun JsonObject.stringArg(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull
    }

    companion object {
        const val TERMUX_EXEC: String = "termux_exec"
        const val SSH_EXEC: String = "ssh_exec"
    }
}
