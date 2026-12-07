package com.niro.chat.tools

import com.niro.chat.remote.Layer2Settings
import com.niro.core.contracts.ToolEffect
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
interface DesktopRunnerToolBridge {
    suspend fun status(runnerId: String?): Result<String>
    suspend fun diff(runnerId: String?, runId: String?): Result<String>
    suspend fun startSession(runnerId: String?, prompt: String, worktreeBranch: String?): Result<String>
    suspend fun runTests(runnerId: String?, command: String): Result<String>
}

class RemoteToolSync(
    private val registry: ToolRegistry,
    private val sshTransportAvailable: Boolean,
    private val termuxInstalled: () -> Boolean,
    private val runner: suspend (channel: RemoteChannel, command: String, targetHost: String?) -> Result<String>,
    private val limits: OutputLimits = OutputLimits(),
    private val runnerBridge: DesktopRunnerToolBridge? = null,
) {

    fun apply(settings: Layer2Settings): List<String> {
        if (!settings.enabled) {
            registry.unregister(TERMUX_EXEC)
            registry.unregister(SSH_EXEC)
            unregisterRunnerTools()
            return emptyList()
        }
        val registered = ArrayList<String>(6)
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
        val bridge = runnerBridge
        if (bridge != null && settings.runners.any { !it.revoked && it.pinnedFingerprint.isNotBlank() }) {
            registry.register(RunnerStatusTool(bridge))
            registry.register(RunnerDiffTool(bridge))
            registry.register(RunnerStartSessionTool(bridge))
            registry.register(RunnerRunTestsTool(bridge))
            registered += listOf(RUNNER_STATUS, RUNNER_DIFF, RUNNER_START_SESSION, RUNNER_RUN_TESTS)
        } else {
            unregisterRunnerTools()
        }
        return registered
    }

    private fun unregisterRunnerTools() {
        registry.unregister(RUNNER_STATUS)
        registry.unregister(RUNNER_DIFF)
        registry.unregister(RUNNER_START_SESSION)
        registry.unregister(RUNNER_RUN_TESTS)
    }

    private inner class TermuxExecTool : ToolProvider {
        override val name: String = TERMUX_EXEC
        override val effect: ToolEffect = ToolEffect.EXTERNAL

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
        override val effect: ToolEffect = ToolEffect.EXTERNAL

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

    private inner class RunnerStatusTool(
        private val bridge: DesktopRunnerToolBridge,
    ) : ToolProvider {
        override val name: String = RUNNER_STATUS
        override val effect: ToolEffect = ToolEffect.READ_ONLY

        override val description: String =
            "Read git workspace status (branch, worktree, dirty files) from a paired desktop runner."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "runner_id":{"type":"string","description":"Optional paired runner id; defaults to the first active runner."}
            }}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            return bridge.status(args.stringArg("runner_id")).toClampedResult()
        }
    }

    private inner class RunnerDiffTool(
        private val bridge: DesktopRunnerToolBridge,
    ) : ToolProvider {
        override val name: String = RUNNER_DIFF
        override val effect: ToolEffect = ToolEffect.READ_ONLY

        override val description: String =
            "Read-only summary of git diff changes on a paired desktop runner."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "runner_id":{"type":"string","description":"Optional paired runner id."},
              "run_id":{"type":"string","description":"Optional desktop run id."}
            }}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            return bridge.diff(args.stringArg("runner_id"), args.stringArg("run_id")).toClampedResult()
        }
    }

    private inner class RunnerStartSessionTool(
        private val bridge: DesktopRunnerToolBridge,
    ) : ToolProvider {
        override val name: String = RUNNER_START_SESSION
        override val effect: ToolEffect = ToolEffect.EXTERNAL

        override val description: String =
            "Start an audited ACP coding session on a paired desktop runner."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "runner_id":{"type":"string","description":"Optional paired runner id."},
              "prompt":{"type":"string","description":"Task prompt for the desktop harness."},
              "worktree_branch":{"type":"string","description":"Optional isolated git worktree branch name."}
            },"required":["prompt"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val prompt = args.stringArg("prompt")?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("missing required argument: prompt")
            return bridge.startSession(args.stringArg("runner_id"), prompt, args.stringArg("worktree_branch")).toClampedResult()
        }
    }

    private inner class RunnerRunTestsTool(
        private val bridge: DesktopRunnerToolBridge,
    ) : ToolProvider {
        override val name: String = RUNNER_RUN_TESTS
        override val effect: ToolEffect = ToolEffect.EXTERNAL

        override val description: String =
            "Execute an explicit build or test command on the paired desktop runner workspace."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "runner_id":{"type":"string","description":"Optional paired runner id."},
              "command":{"type":"string","description":"Test or build command to run."}
            },"required":["command"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val command = args.stringArg("command")?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("missing required argument: command")
            return bridge.runTests(args.stringArg("runner_id"), command).toClampedResult()
        }
    }

    private fun parseObject(argumentsJson: String): JsonObject? =
        if (argumentsJson.isBlank()) JsonObject(emptyMap())
        else runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()

    private fun Result<String>.toClampedResult(): ToolResult = fold(
        onSuccess = { output -> ToolResult.Success(clampUtf8(output, limits.maxBytes)) },
        onFailure = { error -> ToolResult.Failure(error.message ?: "remote runner call failed") },
    )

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
        return runner(channel, command, host).toClampedResult()
    }

    private fun JsonObject.stringArg(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull
    }

    companion object {
        const val TERMUX_EXEC: String = "termux_exec"
        const val SSH_EXEC: String = "ssh_exec"
        const val RUNNER_STATUS: String = "runner_status"
        const val RUNNER_DIFF: String = "runner_diff"
        const val RUNNER_START_SESSION: String = "runner_start_session"
        const val RUNNER_RUN_TESTS: String = "runner_run_tests"
    }
}
