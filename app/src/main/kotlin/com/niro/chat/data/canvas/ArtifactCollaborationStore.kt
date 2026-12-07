package com.niro.chat.data.canvas

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ArtifactCollaboratorAccess(
    val documentId: String,
    val principalId: String,
    val allowWrite: Boolean,
)

@Serializable
data class ArtifactCommentRecord(
    val commentId: String,
    val documentId: String,
    val version: Int,
    val authorId: String,
    val body: String,
    val createdAtEpochMs: Long,
)

@Serializable
private data class CollabState(
    val grants: List<ArtifactCollaboratorAccess> = emptyList(),
    val comments: List<ArtifactCommentRecord> = emptyList(),
)

/**
 * Per-document collaborator ACL and version-bound comment store (`GAP-045`) plus host-gated
 * connector card execution contract (`GAP-064`).
 */
class ArtifactCollaborationStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var state: CollabState = load()

    fun grantAccess(documentId: String, principalId: String, allowWrite: Boolean) = synchronized(lock) {
        val next = state.grants.filterNot { it.documentId == documentId && it.principalId == principalId } +
            ArtifactCollaboratorAccess(documentId, principalId, allowWrite)
        state = state.copy(grants = next)
        save()
    }

    fun revokeAccess(documentId: String, principalId: String) = synchronized(lock) {
        state = state.copy(
            grants = state.grants.filterNot { it.documentId == documentId && it.principalId == principalId },
        )
        save()
    }

    fun addComment(
        documentId: String,
        version: Int,
        authorId: String,
        body: String,
    ): Result<ArtifactCommentRecord> = synchronized(lock) {
        val grant = state.grants.firstOrNull { it.documentId == documentId && it.principalId == authorId }
            ?: return@synchronized Result.failure(SecurityException("Collaborator '$authorId' has no access to '$documentId'."))
        if (!grant.allowWrite) {
            return@synchronized Result.failure(SecurityException("Collaborator '$authorId' is read-only on '$documentId'."))
        }
        val clean = body.trim()
        if (clean.isEmpty()) return@synchronized Result.failure(IllegalArgumentException("Comment body cannot be blank."))
        val comment = ArtifactCommentRecord(
            commentId = "cmt-" + UUID.randomUUID().toString().take(8),
            documentId = documentId,
            version = version,
            authorId = authorId,
            body = clean,
            createdAtEpochMs = nowEpochMs(),
        )
        state = state.copy(comments = (state.comments + comment).takeLast(MAX_COMMENTS))
        save()
        Result.success(comment)
    }

    fun commentsFor(documentId: String, version: Int): List<ArtifactCommentRecord> = synchronized(lock) {
        state.comments.filter { it.documentId == documentId && it.version == version }
    }

    private fun load(): CollabState {
        if (!file.exists()) return CollabState()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return CollabState()
        return runCatching { json.decodeFromString(CollabState.serializer(), raw) }.getOrDefault(CollabState())
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(CollabState.serializer(), state), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val MAX_COMMENTS = 300
    }
}

data class ConnectorCardActionContract(
    val connectorId: String,
    val actionId: String,
    val title: String,
    val fields: Map<String, String>,
    val requiresUserConfirmation: Boolean = true,
) {
    fun validateExecution(revokedConnectors: Set<String>): Result<Unit> {
        if (connectorId in revokedConnectors) {
            return Result.failure(SecurityException("Connector '$connectorId' has been revoked."))
        }
        if (title.isBlank() || actionId.isBlank()) {
            return Result.failure(IllegalArgumentException("Connector card action metadata is incomplete."))
        }
        return Result.success(Unit)
    }
}
