package com.niro.chat.data.attachment

import com.niro.core.contracts.PendingAttachment
import com.niro.tool.builtin.Sandbox
import com.niro.tool.builtin.SandboxResolution
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Memory & payload caps applied before reading attachments into a generation turn. */
data class TurnMediaBudget(
    val maxPerFileBytes: Long = AttachmentStore.DEFAULT_MAX_BYTES,
    val maxTotalTurnBytes: Long = DEFAULT_MAX_TURN_BYTES,
    val maxAttachmentsPerTurn: Int = DEFAULT_MAX_ATTACHMENTS,
) {
    companion object {
        const val DEFAULT_MAX_TURN_BYTES: Long = 24L * 1024 * 1024
        const val DEFAULT_MAX_ATTACHMENTS: Int = 10
    }
}

/**
 * A picked file after validation, storage and (for documents) sandbox staging.
 *
 * [sandboxPath] is the path named in the prompt; it is relative to the tool sandbox, never absolute.
 * [storedName] is null only for a format [AttachmentStore] deliberately does not keep (archives,
 * which still need a sandbox copy to be readable).
 */
data class StagedAttachment(
    val kind: AttachmentKind,
    val token: String,
    val mimeType: String,
    val byteSize: Long,
    val sha256: String,
    val storedName: String?,
    val displayName: String,
    val sandboxPath: String? = null,
)

/**
 * Turns picked bytes into either a wire-ready image or a sandbox document.
 *
 * Images are downscaled before storage so every later round trip sends the small copy. Documents are
 * copied into `tool-sandbox/inbox` under a digest-prefixed name, so the prompt can name one path and
 * the model's read tool resolves it without the bytes ever entering the request.
 */
class AttachmentStager(
    private val store: AttachmentStore,
    private val sandbox: Sandbox,
    private val downscale: (ByteArray, String) -> Result<ImageDownscaler.Result> = ImageDownscaler::downscale,
) {

    fun stage(bytes: ByteArray, fileName: String?, declaredMime: String?): Result<StagedAttachment> {
        val type = AttachmentTypes.classify(fileName, declaredMime)
            ?: return Result.failure(
                AttachmentStore.Rejected("unsupported attachment type: ${declaredMime.orEmpty().ifBlank { "unknown" }}"),
            )
        if (bytes.isEmpty()) return Result.failure(AttachmentStore.Rejected("attachment is empty"))

        val payload: ByteArray
        val mimeType: String
        if (type.isImage) {
            val scaled = downscale(bytes, type.mimeType).getOrElse { error ->
                return Result.failure(AttachmentStore.Rejected(error.message ?: "image could not be downscaled"))
            }
            payload = scaled.bytes
            mimeType = scaled.mimeType
        } else {
            payload = bytes
            mimeType = type.mimeType
        }

        val storedName = if (type.isImage || mimeType != ZIP) {
            store.store(payload, mimeType).getOrElse { return Result.failure(it) }.storedName
        } else {
            // Archives are readable from the sandbox but are not part of the media store's allow-list.
            null
        }
        val sha256 = AttachmentStore.sha256Hex(payload)
        val sandboxPath = if (type.isImage) null else {
            stageInSandbox(payload, sha256, fileName).getOrElse { return Result.failure(it) }
        }

        return Result.success(
            StagedAttachment(
                kind = type.kind,
                token = sha256,
                mimeType = mimeType,
                byteSize = payload.size.toLong(),
                sha256 = sha256,
                storedName = storedName,
                displayName = fileName?.trim()?.take(120)?.ifBlank { null } ?: "attachment",
                sandboxPath = sandboxPath,
            ),
        )
    }

    /**
     * Streaming ingestion path (`GAP-066`) that validates MIME and [declaredSize] before reading from
     * [input] and streams document bytes through temp `.part` files into storage and `tool-sandbox/inbox`.
     */
    fun stageStream(
        input: InputStream,
        fileName: String?,
        declaredMime: String?,
        declaredSize: Long? = null,
        maxBytes: Long = AttachmentStore.DEFAULT_MAX_BYTES,
    ): Result<StagedAttachment> {
        val type = AttachmentTypes.classify(fileName, declaredMime)
            ?: return Result.failure(
                AttachmentStore.Rejected("unsupported attachment type: ${declaredMime.orEmpty().ifBlank { "unknown" }}"),
            )
        if (declaredSize != null) {
            if (declaredSize <= 0L) return Result.failure(AttachmentStore.Rejected("attachment is empty"))
            if (declaredSize > maxBytes) {
                return Result.failure(AttachmentStore.Rejected("attachment is larger than $maxBytes bytes"))
            }
        }
        val cleanDisplayName = fileName?.trim()?.take(120)?.ifBlank { null } ?: "attachment"

        if (type.isImage) {
            val raw = readBounded(input, maxBytes).getOrElse { return Result.failure(it) }
            return stage(raw, cleanDisplayName, type.mimeType)
        }

        if (type.mimeType != ZIP) {
            val stored = store.storeStream(input, type.mimeType, declaredSize)
                .getOrElse { return Result.failure(it) }
            if (stored.byteSize > maxBytes) {
                return Result.failure(AttachmentStore.Rejected("attachment is larger than $maxBytes bytes"))
            }
            val sandboxPath = stageStoredDocumentInSandbox(stored.storedName, stored.sha256, fileName, stored.byteSize)
                .getOrElse { return Result.failure(it) }
            return Result.success(
                StagedAttachment(
                    kind = type.kind,
                    token = stored.sha256,
                    mimeType = stored.mimeType,
                    byteSize = stored.byteSize,
                    sha256 = stored.sha256,
                    storedName = stored.storedName,
                    displayName = cleanDisplayName,
                    sandboxPath = sandboxPath,
                ),
            )
        }

        return stageZipStreamInSandbox(input, fileName, cleanDisplayName, maxBytes)
    }

    /** Returns every attachment whose underlying stored blob or sandbox file is missing. */
    fun findMissing(staged: List<StagedAttachment>): List<StagedAttachment> =
        staged.filter { attachment ->
            val blobMissing = attachment.storedName != null && !store.exists(attachment.storedName)
            val sandboxMissing = attachment.sandboxPath != null && run {
                val resolved = sandbox.resolve(attachment.sandboxPath)
                resolved !is SandboxResolution.Allowed || !resolved.file.isFile
            }
            blobMissing || sandboxMissing
        }

    /**
     * Pending payloads for one turn. Documents are not included: the model reads them through the
     * sandbox path in the prompt.
     *
     * Enforces [budget] before reading/encoding blobs and uses chunked streaming Base64.
     */
    fun pendingPayload(
        staged: List<StagedAttachment>,
        budget: TurnMediaBudget = TurnMediaBudget(),
    ): Result<List<PendingAttachment>> = runCatching {
        if (staged.size > budget.maxAttachmentsPerTurn) {
            throw AttachmentStore.Rejected(
                "too many attachments (${staged.size}); maximum per turn is ${budget.maxAttachmentsPerTurn}",
            )
        }
        val missing = findMissing(staged)
        if (missing.isNotEmpty()) {
            val names = missing.joinToString(", ") { it.displayName }
            throw AttachmentStore.Rejected("attached file(s) missing from storage: $names")
        }
        var totalImageBytes = 0L
        val images = staged.filter { it.kind == AttachmentKind.IMAGE }
        images.forEach { image ->
            val storedName = image.storedName ?: error("image attachment has no stored copy")
            val size = store.fileSize(storedName)
                ?: throw AttachmentStore.Rejected("attachment is missing: ${image.displayName}")
            if (size > budget.maxPerFileBytes) {
                throw AttachmentStore.Rejected(
                    "${image.displayName} ($size bytes) exceeds per-file limit (${budget.maxPerFileBytes} bytes)",
                )
            }
            totalImageBytes += size
            if (totalImageBytes > budget.maxTotalTurnBytes) {
                throw AttachmentStore.Rejected(
                    "turn attachments ($totalImageBytes bytes) exceed memory budget (${budget.maxTotalTurnBytes} bytes)",
                )
            }
        }
        images.map { attachment ->
            val storedName = attachment.storedName ?: error("image attachment has no stored copy")
            val base64 = store.encodeBase64Streaming(storedName, maxBytes = budget.maxPerFileBytes).getOrThrow()
            PendingAttachment(
                token = attachment.token,
                mimeType = attachment.mimeType,
                base64 = base64,
                displayName = attachment.displayName,
            )
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Long): Result<ByteArray> = runCatching {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buf)
            if (count < 0) break
            if (count == 0) continue
            total += count
            if (total > maxBytes) {
                throw AttachmentStore.Rejected("attachment is larger than $maxBytes bytes")
            }
            out.write(buf, 0, count)
        }
        val bytes = out.toByteArray()
        if (bytes.isEmpty()) throw AttachmentStore.Rejected("attachment is empty")
        bytes
    }

    private fun stageStoredDocumentInSandbox(
        storedName: String,
        sha256: String,
        fileName: String?,
        expectedSize: Long,
    ): Result<String> {
        val name = "${sha256.take(12)}-${AttachmentTypes.sanitizeFileName(fileName)}"
        val target = when (val resolved = sandbox.resolve("inbox/$name")) {
            is SandboxResolution.Allowed -> resolved.file
            is SandboxResolution.Refused -> return Result.failure(AttachmentStore.Rejected(resolved.reason))
        }
        if (!target.isFile || target.length() != expectedSize) {
            store.copyToFile(storedName, target).getOrElse { return Result.failure(it) }
        }
        return Result.success(sandbox.displayName(target).replace('\\', '/'))
    }

    private fun stageZipStreamInSandbox(
        input: InputStream,
        fileName: String?,
        cleanDisplayName: String,
        maxBytes: Long,
    ): Result<StagedAttachment> {
        val inboxTemp = when (val resolved = sandbox.resolve("inbox/.zip-${UUID.randomUUID()}.part")) {
            is SandboxResolution.Allowed -> resolved.file
            is SandboxResolution.Refused -> return Result.failure(AttachmentStore.Rejected(resolved.reason))
        }
        return runCatching {
            inboxTemp.parentFile?.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            var total = 0L
            FileOutputStream(inboxTemp).use { output ->
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    if (total > maxBytes) {
                        throw AttachmentStore.Rejected("attachment is larger than $maxBytes bytes")
                    }
                    digest.update(buf, 0, count)
                    output.write(buf, 0, count)
                }
                output.flush()
            }
            if (total <= 0L) throw AttachmentStore.Rejected("attachment is empty")
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val name = "${sha256.take(12)}-${AttachmentTypes.sanitizeFileName(fileName)}"
            val target = when (val resolved = sandbox.resolve("inbox/$name")) {
                is SandboxResolution.Allowed -> resolved.file
                is SandboxResolution.Refused -> throw AttachmentStore.Rejected(resolved.reason)
            }
            if (!target.isFile || target.length() != total) {
                if (!inboxTemp.renameTo(target)) {
                    inboxTemp.delete()
                    if (!target.isFile || target.length() != total) {
                        error("could not stage zip archive")
                    }
                }
            } else {
                inboxTemp.delete()
            }
            StagedAttachment(
                kind = AttachmentKind.DOCUMENT,
                token = sha256,
                mimeType = ZIP,
                byteSize = total,
                sha256 = sha256,
                storedName = null,
                displayName = cleanDisplayName,
                sandboxPath = sandbox.displayName(target).replace('\\', '/'),
            )
        }.recoverCatching { error ->
            inboxTemp.delete()
            if (error is AttachmentStore.Rejected) throw error
            throw AttachmentStore.Rejected(error.message ?: "could not stage archive")
        }.also {
            if (inboxTemp.exists()) inboxTemp.delete()
        }
    }

    private fun stageInSandbox(bytes: ByteArray, sha256: String, fileName: String?): Result<String> {
        val name = "${sha256.take(12)}-${AttachmentTypes.sanitizeFileName(fileName)}"
        val target = when (val resolved = sandbox.resolve("inbox/$name")) {
            is SandboxResolution.Allowed -> resolved.file
            is SandboxResolution.Refused -> return Result.failure(AttachmentStore.Rejected(resolved.reason))
        }
        if (!target.isFile || target.length() != bytes.size.toLong()) {
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }
        return Result.success(sandbox.displayName(target).replace('\\', '/'))
    }

    /**
     * Deletes staged files and sandbox copies belonging to a deleted/abandoned draft unless another
     * live draft or persisted message still references them.
     */
    fun deleteUnreferenced(
        attachments: List<StagedAttachment>,
        keepStoredNames: Set<String> = emptySet(),
        keepSandboxPaths: Set<String> = emptySet(),
    ) {
        attachments.forEach { attachment ->
            attachment.storedName
                ?.takeIf { it !in keepStoredNames }
                ?.let { store.delete(it) }
            attachment.sandboxPath
                ?.takeIf { it.startsWith("inbox/") && it !in keepSandboxPaths }
                ?.let { path ->
                    val resolved = sandbox.resolve(path)
                    if (resolved is SandboxResolution.Allowed && resolved.file.isFile) {
                        resolved.file.delete()
                    }
                }
        }
    }

    private companion object {
        const val ZIP = "application/zip"
    }
}
