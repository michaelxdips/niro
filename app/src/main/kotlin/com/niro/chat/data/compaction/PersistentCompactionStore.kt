package com.niro.chat.data.compaction

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class PersistedCompactionCapsule(
    val conversationId: String,
    val branchId: String,
    val coveredMessageIds: List<String>,
    val sourceHash: String,
    val summaryText: String,
    val createdAtEpochMs: Long,
)

/**
 * Persists branch-scoped compaction capsules with source-hash invalidation (`GAP-030`).
 */
class PersistentCompactionStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var capsules: List<PersistedCompactionCapsule> = load()

    fun saveCapsule(
        conversationId: String,
        branchId: String,
        coveredMessageIds: List<String>,
        sourceHash: String,
        summaryText: String,
    ): PersistedCompactionCapsule = synchronized(lock) {
        val capsule = PersistedCompactionCapsule(
            conversationId = conversationId,
            branchId = branchId,
            coveredMessageIds = coveredMessageIds,
            sourceHash = sourceHash,
            summaryText = summaryText,
            createdAtEpochMs = nowEpochMs(),
        )
        capsules = (capsules.filterNot { it.conversationId == conversationId && it.branchId == branchId } + capsule)
            .takeLast(MAX_CAPSULES)
        save(capsules)
        capsule
    }

    fun validCapsuleFor(
        conversationId: String,
        branchId: String,
        currentSourceHash: String,
    ): PersistedCompactionCapsule? = synchronized(lock) {
        val existing = capsules.firstOrNull { it.conversationId == conversationId && it.branchId == branchId }
            ?: return@synchronized null
        if (existing.sourceHash == currentSourceHash) existing else null
    }

    fun invalidateBranch(conversationId: String, branchId: String) = synchronized(lock) {
        val next = capsules.filterNot { it.conversationId == conversationId && it.branchId == branchId }
        if (next.size != capsules.size) {
            capsules = next
            save(next)
        }
    }

    private fun load(): List<PersistedCompactionCapsule> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(PersistedCompactionCapsule.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save(items: List<PersistedCompactionCapsule>) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(PersistedCompactionCapsule.serializer()), items), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val MAX_CAPSULES = 100
    }
}
