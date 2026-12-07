package com.niro.chat.data.rag

import com.niro.chat.data.projects.ProjectReferenceStore
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class IndexedDocChunk(
    val projectId: String,
    val fileName: String,
    val chunkIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val contentHash: String,
    val text: String,
)

data class DocSearchHit(
    val projectId: String,
    val fileName: String,
    val chunkIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val contentHash: String,
    val snippet: String,
    val score: Double,
)

/**
 * Per-project document indexer over [ProjectReferenceStore] files (`GAP-036`).
 * Stores chunk provenance (file name, chunk index, char offsets, SHA-256 hash), invalidates on edit,
 * prunes deleted files, and isolates every query strictly by `projectId`.
 */
class ProjectDocumentIndexer(
    private val referenceStore: ProjectReferenceStore,
    private val indexFile: File,
    private val chunkSizeChars: Int = DEFAULT_CHUNK_SIZE_CHARS,
    private val overlapChars: Int = DEFAULT_OVERLAP_CHARS,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private var chunks: List<IndexedDocChunk> = load()

    /** Re-indexes files in [projectId], updating changed hashes and pruning deleted files. Returns total project chunks. */
    fun syncProject(projectId: String): Int = synchronized(lock) {
        val dir = referenceStore.directory(projectId)
        val existingForProject = chunks.filter { it.projectId == projectId }
        val existingByFile = existingForProject.groupBy { it.fileName }
        val otherProjects = chunks.filterNot { it.projectId == projectId }

        if (dir == null || !dir.isDirectory) {
            chunks = otherProjects
            save(chunks)
            return 0
        }

        val nextForProject = mutableListOf<IndexedDocChunk>()
        val files = dir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.length() <= ProjectReferenceStore.MAX_BYTES }
            .sortedBy { it.name.lowercase() }

        for (file in files) {
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            // Refuse binary blobs containing null bytes so index stays clean UTF-8 text.
            if (bytes.any { it == 0.toByte() }) continue
            val hash = sha256(bytes)
            val previous = existingByFile[file.name].orEmpty()
            if (previous.isNotEmpty() && previous.all { it.contentHash == hash }) {
                nextForProject += previous
            } else {
                val text = bytes.toString(Charsets.UTF_8)
                nextForProject += chunkText(projectId, file.name, hash, text)
            }
        }

        chunks = otherProjects + nextForProject
        save(chunks)
        nextForProject.size
    }

    fun removeProject(projectId: String) = synchronized(lock) {
        val filtered = chunks.filterNot { it.projectId == projectId }
        if (filtered.size != chunks.size) {
            chunks = filtered
            save(filtered)
        }
    }

    fun search(projectId: String, query: String, limit: Int = 8): List<DocSearchHit> = synchronized(lock) {
        val terms = query.lowercase()
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (terms.isEmpty()) return emptyList()
        val effectiveLimit = limit.coerceIn(1, MAX_SEARCH_LIMIT)

        return chunks.asSequence()
            .filter { it.projectId == projectId }
            .mapNotNull { chunk ->
                val lowered = chunk.text.lowercase()
                var matchedTerms = 0
                var occurrences = 0
                for (term in terms) {
                    var idx = lowered.indexOf(term)
                    if (idx >= 0) matchedTerms++
                    while (idx >= 0) {
                        occurrences++
                        idx = lowered.indexOf(term, idx + term.length)
                    }
                }
                if (matchedTerms == 0) {
                    null
                } else {
                    val coverage = matchedTerms.toDouble() / terms.size.toDouble()
                    val score = coverage * 10.0 + occurrences.toDouble()
                    DocSearchHit(
                        projectId = chunk.projectId,
                        fileName = chunk.fileName,
                        chunkIndex = chunk.chunkIndex,
                        charStart = chunk.charStart,
                        charEnd = chunk.charEnd,
                        contentHash = chunk.contentHash,
                        snippet = chunk.text.take(SNIPPET_LIMIT),
                        score = score,
                    )
                }
            }
            .sortedWith(
                compareByDescending<DocSearchHit> { it.score }
                    .thenBy { it.fileName }
                    .thenBy { it.chunkIndex },
            )
            .take(effectiveLimit)
            .toList()
    }

    private fun chunkText(
        projectId: String,
        fileName: String,
        hash: String,
        text: String,
    ): List<IndexedDocChunk> {
        if (text.isBlank()) return emptyList()
        val size = chunkSizeChars.coerceAtLeast(32)
        val step = (size - overlapChars.coerceIn(0, size - 1)).coerceAtLeast(1)
        val result = mutableListOf<IndexedDocChunk>()
        var start = 0
        var idx = 0
        while (start < text.length) {
            val end = (start + size).coerceAtMost(text.length)
            val slice = text.substring(start, end)
            if (slice.isNotBlank()) {
                result += IndexedDocChunk(
                    projectId = projectId,
                    fileName = fileName,
                    chunkIndex = idx++,
                    charStart = start,
                    charEnd = end,
                    contentHash = hash,
                    text = slice,
                )
            }
            if (end >= text.length) break
            start += step
        }
        return result
    }

    private fun load(): List<IndexedDocChunk> {
        if (!indexFile.exists()) return emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(IndexedDocChunk.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save(items: List<IndexedDocChunk>) {
        indexFile.parentFile?.mkdirs()
        val part = File(indexFile.parentFile, indexFile.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(IndexedDocChunk.serializer()), items), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), indexFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_CHUNK_SIZE_CHARS = 800
        const val DEFAULT_OVERLAP_CHARS = 120
        private const val MAX_SEARCH_LIMIT = 50
        private const val SNIPPET_LIMIT = 240
    }
}
