package com.niro.chat.agent

import com.niro.chat.data.EphemeralChatPolicy
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class ScopedMemoryNote(
    val noteId: String,
    val projectId: String?,
    val content: String,
    val provenance: String,
    val approved: Boolean = false,
    val expiresAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
)

sealed interface MemoryNoteWriteOutcome {
    data class Proposed(val note: ScopedMemoryNote) : MemoryNoteWriteOutcome
    data class BlockedByPolicy(val reason: String) : MemoryNoteWriteOutcome
}

/**
 * Single-source project/global memory store with write-approval gating, provenance tracking, TTL
 * expiry, and ephemeral-session blocking (`GAP-031`).
 */
class ScopedMemoryStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var notes: List<ScopedMemoryNote> = load()

    fun propose(
        projectId: String?,
        content: String,
        provenance: String,
        expiresAtEpochMs: Long? = null,
        policy: EphemeralChatPolicy = EphemeralChatPolicy.STANDARD,
    ): MemoryNoteWriteOutcome = synchronized(lock) {
        if (!policy.allowMemoryWrite) {
            return@synchronized MemoryNoteWriteOutcome.BlockedByPolicy("Ephemeral session forbids writing memory.")
        }
        val clean = content.trim()
        require(clean.isNotEmpty()) { "Memory note content cannot be blank." }
        val note = ScopedMemoryNote(
            noteId = "mem-" + UUID.randomUUID().toString().take(8),
            projectId = projectId,
            content = clean,
            provenance = provenance.trim(),
            approved = false,
            expiresAtEpochMs = expiresAtEpochMs,
            createdAtEpochMs = nowEpochMs(),
        )
        notes = (notes + note).takeLast(MAX_NOTES)
        save()
        MemoryNoteWriteOutcome.Proposed(note)
    }

    fun approve(noteId: String): Boolean = synchronized(lock) {
        val exists = notes.any { it.noteId == noteId }
        if (!exists) return@synchronized false
        notes = notes.map { if (it.noteId == noteId) it.copy(approved = true) else it }
        save()
        true
    }

    fun delete(noteId: String): Boolean = synchronized(lock) {
        val next = notes.filterNot { it.noteId == noteId }
        if (next.size == notes.size) return@synchronized false
        notes = next
        save()
        true
    }

    fun activeNotesForProject(projectId: String?, nowEpochMs: Long = nowEpochMs()): List<ScopedMemoryNote> =
        synchronized(lock) {
            notes.filter { note ->
                note.approved &&
                    note.projectId == projectId &&
                    (note.expiresAtEpochMs == null || note.expiresAtEpochMs > nowEpochMs)
            }
        }

    private fun load(): List<ScopedMemoryNote> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(ScopedMemoryNote.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(ScopedMemoryNote.serializer()), notes), Charsets.UTF_8)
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
        private const val MAX_NOTES = 200
    }
}
