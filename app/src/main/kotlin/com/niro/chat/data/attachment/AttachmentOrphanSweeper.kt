package com.niro.chat.data.attachment

/**
 * Deletes attachment files nothing references any more.
 *
 * The reference set is supplied by the caller (the attachment table's `referencedStoredNames()`), so
 * this class owns no database knowledge and the whole policy is testable with plain files. Two guards
 * matter, and both follow the observed reference behaviour:
 *
 * - **Grace window.** A file younger than [graceMs] is kept even when nothing references it yet: the
 *   gap between "bytes written" and "reference row inserted" must never be treated as an orphan.
 * - **Store-owned names only.** Only names [AttachmentStore] would write are candidates; anything else
 *   in the directory (including `.part` leftovers) is left alone rather than guessed at.
 */
class AttachmentOrphanSweeper(
    private val store: AttachmentStore,
    private val clock: () -> Long,
    private val graceMs: Long = DEFAULT_GRACE_MS,
) {

    /** What one sweep did, so a caller can log or assert instead of inferring from a bare count. */
    data class Sweep(val deleted: List<String>, val keptUnreferenced: Int)

    fun sweep(referenced: Set<String>): Sweep {
        val cutoff = clock() - graceMs
        val deleted = mutableListOf<String>()
        var kept = 0
        store.storedNames().forEach { name ->
            if (name in referenced) return@forEach
            val lastModified = store.lastModified(name)
            // 0 means the file vanished or its timestamp is unreadable: never guess, keep it.
            if (lastModified == 0L || lastModified > cutoff) {
                kept++
                return@forEach
            }
            if (store.delete(name)) deleted += name else kept++
        }
        return Sweep(deleted = deleted, keptUnreferenced = kept)
    }

    companion object {
        /** 10 minutes: comfortably longer than a send can take to insert its reference row. */
        const val DEFAULT_GRACE_MS: Long = 10L * 60 * 1000
    }
}
