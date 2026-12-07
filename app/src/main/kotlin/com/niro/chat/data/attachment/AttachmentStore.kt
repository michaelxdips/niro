package com.niro.chat.data.attachment

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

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

    fun exists(storedName: String): Boolean =
        isStoredName(storedName) && File(root, storedName).isFile

    fun fileSize(storedName: String): Long? {
        if (!isStoredName(storedName)) return null
        val file = File(root, storedName)
        return if (file.isFile) file.length() else null
    }

    /**
     * Streams [input] to a temporary `.part` file while hashing SHA-256, enforcing [maxBytes] both
     * upfront via [declaredSize] and during reads so oversized streams never enter heap or linger.
     */
    fun storeStream(
        input: InputStream,
        mimeType: String,
        declaredSize: Long? = null,
    ): Result<Stored> {
        val normalized = mimeType.substringBefore(';').trim().lowercase()
        if (normalized !in allowedMimeTypes) {
            return Result.failure(Rejected("unsupported attachment type: ${normalized.ifEmpty { "unknown" }}"))
        }
        if (declaredSize != null) {
            if (declaredSize <= 0L) return Result.failure(Rejected("attachment is empty"))
            if (declaredSize > maxBytes) {
                return Result.failure(Rejected("attachment is larger than $maxBytes bytes"))
            }
        }
        val extension = EXTENSIONS.getValue(normalized)
        if (!root.isDirectory && !root.mkdirs()) {
            return Result.failure(Rejected("attachment directory is not writable: $root"))
        }
        val tempPart = File(root, "upload-${UUID.randomUUID()}.$extension.part")
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var total = 0L
            FileOutputStream(tempPart).use { output ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    if (total > maxBytes) {
                        throw Rejected("attachment is larger than $maxBytes bytes")
                    }
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
                output.flush()
            }
            if (total <= 0L) {
                throw Rejected("attachment is empty")
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val storedName = "$sha256.$extension"
            val target = File(root, storedName)
            if (target.isFile && target.length() == total) {
                tempPart.delete()
                return@runCatching Stored(storedName, sha256, total, normalized)
            }
            if (!tempPart.renameTo(target)) {
                tempPart.delete()
                if (!target.isFile || target.length() != total) {
                    error("could not finalise attachment $storedName")
                }
            }
            Stored(storedName, sha256, total, normalized)
        }.recoverCatching { error ->
            tempPart.delete()
            if (error is Rejected) throw error
            throw Rejected(error.message ?: "could not store attachment")
        }.also {
            if (tempPart.exists()) tempPart.delete()
        }
    }

    /**
     * Streams a stored file into Base64 using 48 KiB (multiple of 3) chunks so peak memory does not
     * hold both raw bytes and encoded characters simultaneously.
     */
    fun encodeBase64Streaming(
        storedName: String,
        maxBytes: Long = this.maxBytes,
    ): Result<String> {
        if (!isStoredName(storedName)) return Result.failure(Rejected("not a stored attachment name: $storedName"))
        val file = File(root, storedName)
        if (!file.isFile) return Result.failure(Rejected("attachment is missing: $storedName"))
        val length = file.length()
        if (length > maxBytes) {
            return Result.failure(Rejected("attachment ($length bytes) exceeds turn limit ($maxBytes bytes)"))
        }
        return runCatching {
            val encoder = Base64.getEncoder()
            val expectedChars = (((length + 2L) / 3L) * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val out = StringBuilder(expectedChars)
            val chunk = ByteArray(BASE64_CHUNK_BYTES)
            FileInputStream(file).use { input ->
                var filled = 0
                while (true) {
                    val count = input.read(chunk, filled, chunk.size - filled)
                    if (count < 0) {
                        if (filled > 0) {
                            out.append(encoder.encodeToString(chunk.copyOf(filled)))
                        }
                        break
                    }
                    filled += count
                    if (filled == chunk.size) {
                        out.append(encoder.encodeToString(chunk))
                        filled = 0
                    }
                }
            }
            out.toString()
        }.recoverCatching { error ->
            throw Rejected(error.message ?: "could not encode attachment")
        }
    }

    fun copyToFile(storedName: String, destination: File): Result<Unit> {
        if (!isStoredName(storedName)) return Result.failure(Rejected("not a stored attachment name: $storedName"))
        val file = File(root, storedName)
        if (!file.isFile) return Result.failure(Rejected("attachment is missing: $storedName"))
        return runCatching {
            destination.parentFile?.mkdirs()
            val part = File(destination.parentFile, destination.name + ".part")
            try {
                FileInputStream(file).use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > 0) output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                }
                if (!part.renameTo(destination)) {
                    part.delete()
                    if (!destination.isFile || destination.length() != file.length()) {
                        error("could not stage ${destination.name}")
                    }
                }
            } finally {
                if (part.exists()) part.delete()
            }
        }.recoverCatching { error ->
            throw Rejected(error.message ?: "could not stage attachment")
        }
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
        private const val STREAM_BUFFER_BYTES: Int = 64 * 1024
        /** Exact multiple of 3 so every full chunk emits unpadded Base64. */
        private const val BASE64_CHUNK_BYTES: Int = 48 * 1024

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
