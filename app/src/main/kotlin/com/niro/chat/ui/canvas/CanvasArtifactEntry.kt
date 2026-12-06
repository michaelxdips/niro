package com.niro.chat.ui.canvas

import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactContent
import com.niro.chat.data.artifact.ArtifactKind
import com.niro.chat.data.canvas.CanvasSaveResult
import com.niro.chat.data.canvas.CanvasStore
import java.io.File
import java.security.MessageDigest

/**
 * Artifact kinds the canvas can hold. A PDF or an image has no text to revise, so offering "Open in
 * Canvas" for it would be a control that cannot do its job.
 */
val CANVAS_ARTIFACT_KINDS: Set<ArtifactKind> = setOf(
    ArtifactKind.CODE,
    ArtifactKind.MARKDOWN,
    ArtifactKind.HTML,
)

fun artifactSupportsCanvas(artifact: Artifact): Boolean = artifact.kind in CANVAS_ARTIFACT_KINDS

/** File paths are sandbox-relative; inline block paths repeat in each source message. */
fun canvasDocumentIdFor(artifact: Artifact, sourceMessageId: String? = null): String? {
    if (!artifactSupportsCanvas(artifact)) return null
    val sourceKey = when (val content = artifact.content) {
        is ArtifactContent.File -> "file\u0000${artifact.path}"
        is ArtifactContent.Inline -> if (sourceMessageId.isNullOrBlank()) {
            "inline-body\u0000${artifact.path}\u0000${content.language}\u0000${content.body}"
        } else {
            "inline-message\u0000$sourceMessageId\u0000${artifact.path}"
        }
    }
    val suffix = MessageDigest.getInstance("SHA-256")
        .digest(sourceKey.toByteArray(Charsets.UTF_8))
        .take(12)
        .joinToString("") { "%02x".format(it) }
    val stem = artifact.path.substringAfterLast('/').substringBeforeLast('.')
    val slug = stem.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        .take(63 - 1 - suffix.length).trimEnd('-').ifEmpty { "doc" }
    return "$slug-$suffix"
}

/** What "Open in Canvas" did, so the caller can navigate or explain the refusal. */
sealed interface CanvasSeedResult {
    /** [createdVersion] is `null` when the document already had versions and was reused. */
    data class Ready(val documentId: String, val createdVersion: Int?) : CanvasSeedResult

    data class Unsupported(val reason: String) : CanvasSeedResult
    data class Refused(val reason: String) : CanvasSeedResult
}

/** Opens the existing document or seeds v1 once, including when two opens race. */
fun seedCanvasFromArtifact(
    store: CanvasStore,
    artifact: Artifact,
    sourceMessageId: String? = null,
): CanvasSeedResult {
    val documentId = canvasDocumentIdFor(artifact, sourceMessageId)
        ?: return CanvasSeedResult.Unsupported("A ${artifact.kind.name.lowercase()} artifact has no text to revise")
    return synchronized(store) {
        if (store.versions(documentId).isNotEmpty()) {
            return@synchronized CanvasSeedResult.Ready(documentId, createdVersion = null)
        }
        val text = artifactText(artifact)
            ?: return@synchronized CanvasSeedResult.Unsupported("This artifact could not be read as text")
        when (val saved = store.save(documentId, text)) {
            is CanvasSaveResult.Saved -> CanvasSeedResult.Ready(documentId, saved.version.version)
            is CanvasSaveResult.Refused -> CanvasSeedResult.Refused(saved.reason)
        }
    }
}

private fun artifactText(artifact: Artifact): String? = when (val content = artifact.content) {
    is ArtifactContent.Inline -> content.body
    is ArtifactContent.File -> {
        if (artifact.byteSize > CanvasStore.MAX_BYTES) {
            null
        } else {
            runCatching { File(content.absolutePath).readText(Charsets.UTF_8) }.getOrNull()
        }
    }
}
