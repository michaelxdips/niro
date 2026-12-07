package com.niro.chat.data

import java.net.URI

/**
 * Policy flags governing an ephemeral/private chat session (`GAP-051`).
 */
data class EphemeralChatPolicy(
    val ephemeral: Boolean,
    val persistHistory: Boolean,
    val allowMemoryWrite: Boolean,
    val allowRagIndexing: Boolean,
    val allowBackupExport: Boolean,
    val allowConnectors: Boolean,
) {
    companion object {
        val STANDARD = EphemeralChatPolicy(
            ephemeral = false,
            persistHistory = true,
            allowMemoryWrite = true,
            allowRagIndexing = true,
            allowBackupExport = true,
            allowConnectors = true,
        )

        val EPHEMERAL = EphemeralChatPolicy(
            ephemeral = true,
            persistHistory = false,
            allowMemoryWrite = false,
            allowRagIndexing = false,
            allowBackupExport = false,
            allowConnectors = false,
        )
    }
}

data class NetworkDestinationSummary(
    val ephemeral: Boolean,
    val providerHost: String?,
    val connectorHosts: List<String>,
    val runnerHost: String?,
)

object EphemeralSessionGuard {

    fun policyFor(ephemeral: Boolean): EphemeralChatPolicy =
        if (ephemeral) EphemeralChatPolicy.EPHEMERAL else EphemeralChatPolicy.STANDARD

    fun canPersistHistory(policy: EphemeralChatPolicy): Boolean = policy.persistHistory

    fun canWriteMemory(policy: EphemeralChatPolicy): Boolean = policy.allowMemoryWrite

    fun canIndexRag(policy: EphemeralChatPolicy): Boolean = policy.allowRagIndexing

    fun canIncludeInBackup(policy: EphemeralChatPolicy): Boolean = policy.allowBackupExport

    fun canUseConnectors(policy: EphemeralChatPolicy): Boolean = policy.allowConnectors

    fun summarizeDestinations(
        ephemeral: Boolean,
        providerBaseUrl: String?,
        activeConnectorUrls: List<String> = emptyList(),
        activeRunnerUrl: String? = null,
    ): NetworkDestinationSummary {
        val providerHost = extractHostAndPort(providerBaseUrl)
        val connectorHosts = if (ephemeral) {
            emptyList()
        } else {
            activeConnectorUrls.mapNotNull(::extractHostAndPort).distinct()
        }
        val runnerHost = if (ephemeral) null else extractHostAndPort(activeRunnerUrl)
        return NetworkDestinationSummary(
            ephemeral = ephemeral,
            providerHost = providerHost,
            connectorHosts = connectorHosts,
            runnerHost = runnerHost,
        )
    }

    private fun extractHostAndPort(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        return if (uri.port > 0) "$host:${uri.port}" else host
    }
}
