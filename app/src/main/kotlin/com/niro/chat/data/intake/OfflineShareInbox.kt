package com.niro.chat.data.intake

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class OfflineInboxKind {
    TEXT,
    URL,
    IMAGE,
    PDF,
    VOICE,
}

@Serializable
enum class OfflineInboxStatus {
    PENDING,
    SUBMITTING,
    SUBMITTED,
    FAILED,
}

@Serializable
data class OfflineInboxItem(
    val itemId: String,
    val contentHash: String,
    val kind: OfflineInboxKind,
    val payloadOrUri: String,
    val sourceApp: String?,
    val projectId: String?,
    val note: String = "",
    val capturedAtEpochMs: Long,
    val status: OfflineInboxStatus = OfflineInboxStatus.PENDING,
    val submissionId: String? = null,
    val lastError: String? = null,
)

data class OfflineDrainSummary(
    val submittedCount: Int,
    val failedCount: Int,
)

/**
 * Restart-safe offline Share Sheet intake store (`GAP-053`, X-04).
 * Deduplicates repeated captures across restarts by `(kind, payloadOrUri, projectId)` content hash
 * and tracks idempotent `submissionId` transitions so draining never duplicates sends.
 */
class OfflineShareInboxStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val fileLock = Any()
    private val drainMutex = Mutex()

    fun list(): List<OfflineInboxItem> = synchronized(fileLock) { readLocked() }

    fun enqueue(
        kind: OfflineInboxKind,
        payloadOrUri: String,
        sourceApp: String?,
        projectId: String?,
        note: String = "",
        nowEpochMs: Long = System.currentTimeMillis(),
    ): OfflineInboxItem = synchronized(fileLock) {
        val current = readLocked()
        val digest = contentDigest(kind, payloadOrUri, projectId)
        val existing = current.firstOrNull {
            it.contentHash == digest && it.status != OfflineInboxStatus.FAILED
        }
        if (existing != null) return@synchronized existing

        val created = OfflineInboxItem(
            itemId = "inbox-" + UUID.randomUUID().toString().take(8),
            contentHash = digest,
            kind = kind,
            payloadOrUri = payloadOrUri,
            sourceApp = sourceApp,
            projectId = projectId,
            note = note,
            capturedAtEpochMs = nowEpochMs,
        )
        writeLocked((current + created).takeLast(MAX_ITEMS))
        created
    }

    suspend fun drainPending(
        submit: suspend (OfflineInboxItem) -> Result<String>,
    ): OfflineDrainSummary = drainMutex.withLock {
        var submitted = 0
        var failed = 0
        val pending = synchronized(fileLock) {
            readLocked().filter { it.status == OfflineInboxStatus.PENDING || it.status == OfflineInboxStatus.FAILED }
        }
        for (item in pending) {
            val fresh = synchronized(fileLock) { readLocked().firstOrNull { it.itemId == item.itemId } }
                ?: continue
            if (fresh.status == OfflineInboxStatus.SUBMITTED) continue

            updateItem(fresh.itemId) { it.copy(status = OfflineInboxStatus.SUBMITTING, lastError = null) }
            val result = try {
                submit(fresh)
            } catch (cancelled: CancellationException) {
                updateItem(fresh.itemId) { it.copy(status = OfflineInboxStatus.PENDING) }
                throw cancelled
            } catch (err: Exception) {
                Result.failure(err)
            }
            result.fold(
                onSuccess = { submissionId ->
                    submitted++
                    updateItem(fresh.itemId) {
                        it.copy(
                            status = OfflineInboxStatus.SUBMITTED,
                            submissionId = submissionId,
                            lastError = null,
                        )
                    }
                },
                onFailure = { error ->
                    failed++
                    updateItem(fresh.itemId) {
                        it.copy(
                            status = OfflineInboxStatus.FAILED,
                            lastError = error.message ?: "Submission failed",
                        )
                    }
                },
            )
        }
        OfflineDrainSummary(submittedCount = submitted, failedCount = failed)
    }

    private fun updateItem(itemId: String, transform: (OfflineInboxItem) -> OfflineInboxItem) = synchronized(fileLock) {
        val next = readLocked().map { item -> if (item.itemId == itemId) transform(item) else item }
        writeLocked(next)
    }

    private fun contentDigest(kind: OfflineInboxKind, payloadOrUri: String, projectId: String?): String {
        val raw = "${kind.name}\u0000${payloadOrUri.trim()}\u0000${projectId.orEmpty().trim()}"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun readLocked(): List<OfflineInboxItem> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(OfflineInboxItem.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun writeLocked(items: List<OfflineInboxItem>) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(OfflineInboxItem.serializer()), items))
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    private companion object {
        const val MAX_ITEMS = 200
    }
}
