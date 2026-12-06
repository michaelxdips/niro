package com.niro.tool.builtin

import java.io.File

/**
 * Content addressed undo history for sandbox files.
 *
 * Two properties matter. First, the id is the content digest, so the same bytes are stored once no
 * matter how many times or from how many paths they are saved; [snapshot] of unchanged content does
 * not grow the history. Second, the index is pruned to the newest [maxVersions] entries per path and
 * unreferenced blobs are deleted in the same call, so a long editing session cannot fill the disk.
 *
 * Pure JVM on purpose: no Android type appears here, which is what lets the history be tested without
 * a device.
 */
class FileSnapshotStore(
    private val root: File,
    private val maxVersions: Int = MAX_VERSIONS,
) {

    data class Version(
        val id: String,
        val path: String,
        val byteSize: Int,
        val createdAtEpochMs: Long,
    )

    private val blobs = File(root, "blobs")
    private val indexes = File(root, "index")

    /** Saves [content] as a version of [path] and returns the recorded version. */
    @Synchronized
    fun snapshot(path: String, content: ByteArray, now: Long = System.currentTimeMillis()): Version {
        require(path.isNotBlank()) { "snapshot path is blank" }
        require(!path.contains('\n') && !path.contains('\r')) { "snapshot path has a line break" }

        val id = sha256Hex(content)
        val history = versions(path)
        val newest = history.lastOrNull()
        if (newest != null && newest.id == id) return newest

        writeBlob(id, content)
        val kept = (history + Version(id, path, content.size, now)).takeLast(maxVersions)
        writeIndex(path, kept)
        pruneBlobs()
        return kept.last()
    }

    /** Oldest first, so `last()` is always the newest version. */
    @Synchronized
    fun versions(path: String): List<Version> {
        val file = indexFile(path)
        if (!file.isFile) return emptyList()
        return file.readLines().drop(1).mapNotNull { line ->
            val parts = line.split(' ')
            if (parts.size != 3) return@mapNotNull null
            Version(
                id = parts[1],
                path = path,
                byteSize = parts[2].toIntOrNull() ?: return@mapNotNull null,
                createdAtEpochMs = parts[0].toLongOrNull() ?: return@mapNotNull null,
            )
        }
    }

    /** Bytes behind one snapshot id, or null when the blob is gone. */
    @Synchronized
    fun content(id: String): ByteArray? {
        val file = blobFile(id)
        return if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
    }

    /**
     * Restores snapshot [id] of [path] onto [target], atomically: a crash leaves the old content or
     * the new one, never half of either. Returns false instead of throwing when the id is unknown.
     */
    @Synchronized
    fun restore(path: String, id: String, target: File): Boolean {
        if (versions(path).none { it.id == id }) return false
        val bytes = content(id) ?: return false
        return writeFileAtomically(target, bytes)
    }

    private fun writeBlob(id: String, content: ByteArray) {
        val file = blobFile(id)
        if (file.isFile) return
        blobs.mkdirs()
        writeFileAtomically(file, content)
    }

    private fun writeIndex(path: String, history: List<Version>) {
        indexes.mkdirs()
        val body = buildString {
            append(path).append('\n')
            history.forEach { version ->
                append(version.createdAtEpochMs).append(' ')
                    .append(version.id).append(' ')
                    .append(version.byteSize).append('\n')
            }
        }
        writeFileAtomically(indexFile(path), body.toByteArray(Charsets.UTF_8))
    }

    /** Deletes every blob no index still names. Called after each snapshot, so the cap is real. */
    private fun pruneBlobs() {
        if (!blobs.isDirectory) return
        val referenced = HashSet<String>()
        indexes.listFiles()?.forEach { file ->
            file.readLines().drop(1).forEach { line ->
                line.split(' ').getOrNull(1)?.let(referenced::add)
            }
        }
        blobs.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in referenced) file.delete()
        }
    }

    private fun blobFile(id: String): File = File(blobs, id)

    private fun indexFile(path: String): File = File(indexes, sha256Hex(path.toByteArray(Charsets.UTF_8)) + ".idx")

    companion object {
        const val MAX_VERSIONS: Int = 20
    }
}
