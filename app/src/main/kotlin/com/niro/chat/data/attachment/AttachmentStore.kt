package com.niro.chat.data.attachment

import java.io.File
import java.security.MessageDigest

/**
 * Content-addressed media store for attachments.
 *
 * Files live under [root] and are named by their SHA-256 plus an extension derived from the validated
 * MIME type, so identical uploads share one file and the database row never carries a path. Writing
 * goes through a `.part` file and a rename: a process death mid-write leaves a temp file the store does
 * not list, never a truncated file under the final name.
 *
 * Deliberate ceilings (extend when a provider path needs it): no video and no archives, a zip is
 * staged into the tool sandbox instead, and there are no thumbnails; the caller decodes the stored
 * bytes.
 */
class AttachmentStore(
    private val root: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val allowedMimeTypes: Set<String> = DEFAULT_ALLOWED_MIME_TYPES,
) {

    /** A file the store owns. [storedName] is a bare file name, never a path. */
    data class Stored(
        val storedName: String,
        val sha256: String,
        val byteSize: Long,
        val mimeType: String,
    )

    /** Rejection reason surfaced to the caller, so the UI can say why instead of "failed". */
    class Rejected(message: String) : IllegalArgumentException(message)

    fun store(bytes: ByteArray, mimeType: String): Result<Stored> {
        val normalized = mimeType.substringBefore(';').trim().lowercase()
        if (normalized !in allowedMimeTypes) {
            return Result.failure(Rejected("unsupported attachment type: ${normalized.ifEmpty { "unknown" }}"))
        }
        if (bytes.isEmpty()) return Result.failure(Rejected("attachment is empty"))
        if (bytes.size.toLong() > maxBytes) {
            return Result.failure(Rejected("attachment is larger than ${maxBytes} bytes"))
        }
        val extension = EXTENSIONS.getValue(normalized)
        val sha256 = sha256Hex(bytes)
        val storedName = "$sha256.$extension"
        val target = File(root, storedName)
        if (target.isFile && target.length() == bytes.size.toLong()) {
            // Content-addressed: the same digest means the same bytes, so nothing to rewrite.
            return Result.success(Stored(storedName, sha256, bytes.size.toLong(), normalized))
        }
        return runCatching {
            if (!root.isDirectory && !root.mkdirs()) error("attachment directory is not writable: $root")
            val part = File(root, "$storedName.part")
            part.writeBytes(bytes)
            if (!part.renameTo(target)) {
                part.delete()
                // Another writer may have won the rename for identical content; that is still a success.
                if (!target.isFile || target.length() != bytes.size.toLong()) {
                    error("could not finalise attachment $storedName")
                }
            }
            Stored(storedName, sha256, bytes.size.toLong(), normalized)
        }.recoverCatching { error -> throw Rejected(error.message ?: "could not store attachment") }
    }

    fun read(storedName: String): Result<ByteArray> {
        if (!isStoredName(storedName)) return Result.failure(Rejected("not a stored attachment name: $storedName"))
        val file = File(root, storedName)
        if (!file.isFile) return Result.failure(Rejected("attachment is missing: $storedName"))
        return runCatching { file.readBytes() }
            .recoverCatching { error -> throw Rejected(error.message ?: "could not read attachment") }
    }

    fun delete(storedName: String): Boolean =
        isStoredName(storedName) && File(root, storedName).delete()

    /** Last-modified epoch millis of a stored file, or 0 when it is gone or not a stored name. */
    fun lastModified(storedName: String): Long =
        if (isStoredName(storedName)) File(root, storedName).lastModified() else 0L

    /** Files the store actually owns; `.part` leftovers and foreign names are excluded. */
    fun storedNames(): List<String> =
        (root.listFiles() ?: emptyArray()).map { it.name }.filter(::isStoredName).sorted()

    private fun isStoredName(name: String): Boolean = STORED_NAME.matches(name)

    companion object {
        /** 20 MB: above every provider's practical inline-image ceiling, below "phone fills up". */
        const val DEFAULT_MAX_BYTES: Long = 20L * 1024 * 1024

        val DEFAULT_ALLOWED_MIME_TYPES: Set<String> = setOf(
            "image/png",
            "image/jpeg",
            "image/webp",
            "image/gif",
            "text/plain",
            "text/markdown",
            "text/csv",
            "application/json",
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        )

        private val EXTENSIONS = mapOf(
            "image/png" to "png",
            "image/jpeg" to "jpg",
            "image/webp" to "webp",
            "image/gif" to "gif",
            "text/plain" to "txt",
            "text/markdown" to "md",
            "text/csv" to "csv",
            "application/json" to "json",
            "application/pdf" to "pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        )

        /** Exactly the names this store writes: 64 hex chars, a dot, an allowed extension. */
        private val STORED_NAME = Regex("^[0-9a-f]{64}\\.(${EXTENSIONS.values.distinct().joinToString("|")})$")

        internal fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
