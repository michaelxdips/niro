package com.niro.chat.data.canvas

import com.niro.chat.data.artifact.ArtifactResolution
import com.niro.chat.data.artifact.ArtifactSandbox
import java.io.File

/** One saved revision of a canvas document. Versions start at 1 and are never rewritten. */
data class CanvasVersion(
    val documentId: String,
    val version: Int,
    val text: String,
    val savedAtEpochMs: Long,
    val byteSize: Long,
)

/** Every saved revision of one document, oldest first. */
data class CanvasDocument(
    val id: String,
    val versions: List<CanvasVersion>,
) {
    val latest: CanvasVersion? get() = versions.lastOrNull()
    val latestVersion: Int get() = latest?.version ?: 0
}

sealed interface CanvasSaveResult {
    data class Saved(val version: CanvasVersion) : CanvasSaveResult
    data class Refused(val reason: String) : CanvasSaveResult
}

/**
 * Versioned canvas documents, stored in the artifact sandbox that already exists.
 *
 * There is no second file store: a version is `canvas/<documentId>/v<N>.txt` under
 * [ArtifactSandbox.root], the same directory the artifact viewer and share path read through
 * [ArtifactSandbox]. Every path goes through `resolve`, so a document id can never escape the
 * sandbox, and the id grammar is stricter than the resolver needs because a directory name is also a
 * user-visible identifier.
 *
 * Versions are append only. [save] never overwrites an existing revision: the next number is derived
 * from the files present, and the write is synchronised so two saves in one frame cannot both claim
 * v2. A save that would exceed [MAX_BYTES] is refused with a reason instead of truncated, because a
 * silently shortened document is worse than a rejected one.
 */
class CanvasStore(private val sandbox: ArtifactSandbox) {

    fun documentIds(): List<String> {
        val root = File(sandbox.root, DIR_NAME)
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            .orEmpty()
            .filter { it.isDirectory && ID.matches(it.name) && versions(it.name).isNotEmpty() }
            .map { it.name }
            .sorted()
    }

    /** Version numbers present for [documentId], ascending. Empty for an unknown or invalid id. */
    fun versions(documentId: String): List<Int> {
        val directory = directory(documentId) ?: return emptyList()
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles()
            .orEmpty()
            .mapNotNull { file -> VERSION_FILE.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull() }
            .sorted()
    }

    fun read(documentId: String, version: Int): CanvasVersion? {
        if (version <= 0) return null
        return when (val resolved = sandbox.file("$DIR_NAME/$documentId/v$version.txt")) {
            is ArtifactResolution.Refused -> null
            is ArtifactResolution.Allowed -> CanvasVersion(
                documentId = documentId,
                version = version,
                text = resolved.file.readText(Charsets.UTF_8),
                savedAtEpochMs = resolved.file.lastModified(),
                byteSize = resolved.file.length(),
            )
        }
    }

    fun document(documentId: String): CanvasDocument? {
        val numbers = versions(documentId)
        if (numbers.isEmpty()) return null
        return CanvasDocument(
            id = documentId,
            versions = numbers.mapNotNull { read(documentId, it) },
        )
    }

    @Synchronized
    fun save(documentId: String, text: String): CanvasSaveResult {
        if (!ID.matches(documentId)) {
            return CanvasSaveResult.Refused(
                "Document id must be lower-case letters, digits or dashes, and start with a letter or digit",
            )
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) {
            return CanvasSaveResult.Refused("A canvas version may not exceed ${MAX_BYTES / 1024} kB")
        }
        val nextVersion = (versions(documentId).lastOrNull() ?: 0) + 1
        val path = "$DIR_NAME/$documentId/v$nextVersion.txt"
        val file = when (val resolved = sandbox.resolve(path)) {
            is ArtifactResolution.Refused -> return CanvasSaveResult.Refused(resolved.reason)
            is ArtifactResolution.Allowed -> resolved.file
        }
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            CanvasSaveResult.Saved(
                CanvasVersion(
                    documentId = documentId,
                    version = nextVersion,
                    text = text,
                    savedAtEpochMs = file.lastModified(),
                    byteSize = bytes.size.toLong(),
                ),
            )
        }.getOrElse { error ->
            CanvasSaveResult.Refused("The version could not be written: ${error::class.simpleName ?: "error"}")
        }
    }

    private fun directory(documentId: String): File? {
        if (!ID.matches(documentId)) return null
        return when (val resolved = sandbox.resolve("$DIR_NAME/$documentId")) {
            is ArtifactResolution.Refused -> null
            is ArtifactResolution.Allowed -> resolved.file
        }
    }

    companion object {
        /** Same sandbox as every other artifact, so a canvas file is readable by the viewer. */
        const val DIR_NAME = "canvas"
        const val MAX_BYTES = 512 * 1024

        private val ID = Regex("[a-z0-9][a-z0-9-]{0,62}")
        private val VERSION_FILE = Regex("v(\\d+)\\.txt")
    }
}
