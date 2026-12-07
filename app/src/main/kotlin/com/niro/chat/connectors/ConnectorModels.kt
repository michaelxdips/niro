package com.niro.chat.connectors

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class ConnectorKind {
    INTENT_DRAFT,
    DRIVE_PICKER,
    GITHUB_APP,
}

sealed class ConnectorError(message: String) : IllegalStateException(message) {
    class NotAuthorized(connectorId: String) :
        ConnectorError("Connector '$connectorId' is not authorized.")

    class OutOfScope(connectorId: String, target: String) :
        ConnectorError("Connector '$connectorId' denied access outside its granted scope: $target")

    class Revoked(connectorId: String) :
        ConnectorError("Connector '$connectorId' access was revoked.")

    class InvalidInput(reason: String) : ConnectorError(reason)
    class TransportFailure(reason: String) : ConnectorError(reason)
}

@Serializable
data class DriveFileGrant(
    val fileId: String,
    val displayName: String,
    val mimeType: String,
    val accountHint: String? = null,
    val grantedAtEpochMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ConnectorAuditEntry(
    val connectorId: String,
    val action: String,
    val target: String,
    val allowed: Boolean,
    val timestampEpochMs: Long,
    val detail: String = "",
)

@Serializable
data class ConnectorCatalogState(
    val driveGrants: List<DriveFileGrant> = emptyList(),
    val githubAllowedRepos: List<String> = emptyList(),
    val githubRevoked: Boolean = false,
    val auditLog: List<ConnectorAuditEntry> = emptyList(),
)

/**
 * Atomic non-secret persistence for connector grants, scopes, and access audit log.
 * OAuth / GitHub tokens NEVER enter this file; they live strictly in Keystore.
 */
class ConnectorCatalogStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()

    fun read(): ConnectorCatalogState = synchronized(lock) { readLocked() }

    fun update(transform: (ConnectorCatalogState) -> ConnectorCatalogState): ConnectorCatalogState = synchronized(lock) {
        val next = transform(readLocked())
        writeLocked(next)
        next
    }

    fun recordAudit(
        connectorId: String,
        action: String,
        target: String,
        allowed: Boolean,
        detail: String = "",
        timestampEpochMs: Long = System.currentTimeMillis(),
    ) {
        update { current ->
            val entry = ConnectorAuditEntry(
                connectorId = connectorId,
                action = action,
                target = target,
                allowed = allowed,
                timestampEpochMs = timestampEpochMs,
                detail = detail,
            )
            current.copy(auditLog = (current.auditLog + entry).takeLast(MAX_AUDIT_ENTRIES))
        }
    }

    fun readAuditLog(): List<ConnectorAuditEntry> = read().auditLog

    private fun readLocked(): ConnectorCatalogState {
        if (!file.exists()) return ConnectorCatalogState()
        val raw = runCatching { file.readText() }.getOrNull() ?: return ConnectorCatalogState()
        return runCatching { json.decodeFromString<ConnectorCatalogState>(raw) }
            .getOrDefault(ConnectorCatalogState())
    }

    private fun writeLocked(state: ConnectorCatalogState) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ConnectorCatalogState.serializer(), state))
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    private companion object {
        const val MAX_AUDIT_ENTRIES = 100
    }
}
