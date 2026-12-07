package com.niro.chat.remote

import java.net.URI
import kotlinx.serialization.Serializable

/** Supported ACP/CLI harness adapters hosted by the user's desktop daemon. */
@Serializable
enum class RunnerAdapterKind(val label: String, val wireId: String) {
    OPENCODE_ACP("OpenCode ACP", "opencode-acp"),
    MINIMAX_ACP("MiniMax ACP", "minimax-acp"),
    HERMES_ACP("Hermes ACP", "hermes-acp"),
    DEEPSEEK_ACP("DeepSeek ACP", "deepseek-acp"),
}

/**
 * Paired user-managed desktop/server runner configuration.
 *
 * Stores ONLY metadata and fingerprint pin; the bearer pairing token lives exclusively in
 * [com.niro.chat.security.SecureCredentialStore] under [credentialId].
 */
@Serializable
data class DesktopRunnerConfig(
    val id: String,
    val displayName: String,
    val endpointUrl: String,
    val pinnedFingerprint: String,
    val credentialId: String,
    val workspaceId: String,
    val workspaceRoot: String,
    val adapterKind: RunnerAdapterKind = RunnerAdapterKind.OPENCODE_ACP,
    val revoked: Boolean = false,
)

/** Explicit pairing validation and constant-time host-fingerprint comparison. */
object RunnerPairingPolicy {

    fun validate(config: DesktopRunnerConfig): String? {
        if (config.id.isBlank()) return "runner id is blank"
        if (config.displayName.isBlank()) return "runner display name is blank"
        val uri = runCatching { URI(config.endpointUrl.trim()) }.getOrNull()
            ?: return "endpoint URL is malformed"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return "endpoint URL must use http or https"
        }
        val host = uri.host
        if (host.isNullOrBlank()) return "endpoint URL has no host"
        if (config.pinnedFingerprint.isBlank()) {
            return "host fingerprint pin is required"
        }
        val normalizedFp = normalizeFingerprint(config.pinnedFingerprint)
        if (!normalizedFp.startsWith("sha256:") || normalizedFp.removePrefix("sha256:").isBlank()) {
            return "host fingerprint pin must use SHA256:<digest> format"
        }
        if (config.credentialId.isBlank()) return "pairing credential id is required"
        if (config.workspaceId.isBlank()) return "workspace id is required"
        if (config.workspaceRoot.isBlank()) return "workspace root is required"
        return null
    }

    fun constantTimeEquals(expected: String, actual: String): Boolean {
        val left = normalizeFingerprint(expected)
        val right = normalizeFingerprint(actual)
        if (left.isEmpty() || left.length != right.length) return false
        var diff = 0
        for (i in left.indices) {
            diff = diff or (left[i].code xor right[i].code)
        }
        return diff == 0
    }

    private fun normalizeFingerprint(value: String): String =
        value.trim().lowercase()
}
