package com.niro.chat.data.attachment

import com.niro.core.contracts.PendingAttachment
import com.niro.tool.builtin.Sandbox
import com.niro.tool.builtin.SandboxResolution
import java.util.Base64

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
     * Pending payloads for one turn. Documents are not included: the model reads them through the
     * sandbox path in the prompt.
     *
     * No message id is minted here; the engine owns that id and binds these inside admission.
     */
    fun pendingPayload(staged: List<StagedAttachment>): Result<List<PendingAttachment>> = runCatching {
        staged.filter { it.kind == AttachmentKind.IMAGE }.map { attachment ->
            val storedName = attachment.storedName ?: error("image attachment has no stored copy")
            val bytes = store.read(storedName).getOrThrow()
            PendingAttachment(
                token = attachment.token,
                mimeType = attachment.mimeType,
                base64 = Base64.getEncoder().encodeToString(bytes),
                displayName = attachment.displayName,
            )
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
