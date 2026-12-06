package com.niro.chat.data.files

/** One captured snapshot of a file's bytes. [id] is content-addressed by the implementation. */
data class FileVersion(
    val id: String,
    val createdAtEpochMs: Long,
    val sizeBytes: Long,
)

/**
 * Snapshot history for one file, as the Files screen needs it.
 *
 * The store is a content-addressed blob store: it owns bytes and ids, the caller owns paths. That is
 * why [snapshot] takes the content and [revert] returns it instead of writing anything itself: a SAF
 * document can only be written through a tree URI, which the store must never learn about.
 *
 * Keys are `"<source>:<relativePath>"` (see `versionKey` in `FilesViewModel`), so the same store can
 * serve the tool sandbox and the workspace mount without mixing their histories.
 *
 * The implementation is being built in `tool/builtin`; the integrator binds it. Until it is bound the
 * Files screen hides the history controls rather than showing dead ones.
 */
interface FileVersionStore {

    /** Newest first. At most [HISTORY_LIMIT] entries; older snapshots are dropped by the store. */
    suspend fun versions(key: String): List<FileVersion>

    /** Captures [content] as a new version and returns it, or null when the store is at capacity. */
    suspend fun snapshot(key: String, content: ByteArray): FileVersion?

    /** Bytes of one stored version, or null when the id is unknown to [key]. */
    suspend fun revert(key: String, versionId: String): ByteArray?

    companion object {
        /** "View the 20-version snapshot history of a file": the history is bounded, not unbounded. */
        const val HISTORY_LIMIT = 20
    }
}
