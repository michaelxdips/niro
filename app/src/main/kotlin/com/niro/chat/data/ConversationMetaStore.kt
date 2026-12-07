package com.niro.chat.data

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class ConversationMeta(
    val conversationId: String,
    val projectId: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val unread: Boolean = false,
)

/**
 * Restart-safe pin/archive/unread flags per conversation plus project-scoped bulk actions and
 * sharp in-conversation message search (`GAP-050`).
 */
class ConversationMetaStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private var entries: MutableMap<String, ConversationMeta> = load().associateBy { it.conversationId }.toMutableMap()

    fun metaFor(conversationId: String): ConversationMeta = synchronized(lock) {
        entries[conversationId] ?: ConversationMeta(conversationId = conversationId)
    }

    fun setProject(conversationId: String, projectId: String?) = synchronized(lock) {
        val cur = metaFor(conversationId)
        entries[conversationId] = cur.copy(projectId = projectId)
        save()
    }

    fun setPinned(conversationId: String, projectId: String? = null, pinned: Boolean) = synchronized(lock) {
        val cur = metaFor(conversationId)
        entries[conversationId] = cur.copy(projectId = projectId ?: cur.projectId, pinned = pinned)
        save()
    }

    fun setArchived(conversationId: String, archived: Boolean) = synchronized(lock) {
        val cur = metaFor(conversationId)
        entries[conversationId] = cur.copy(archived = archived)
        save()
    }

    fun setUnread(conversationId: String, projectId: String? = null, unread: Boolean) = synchronized(lock) {
        val cur = metaFor(conversationId)
        entries[conversationId] = cur.copy(projectId = projectId ?: cur.projectId, unread = unread)
        save()
    }

    /** Archives only candidate chats belonging to [projectId], leaving other projects untouched. */
    fun bulkArchiveForProject(projectId: String, candidateConversationIds: List<String>) = synchronized(lock) {
        var changed = false
        for (id in candidateConversationIds) {
            val cur = entries[id] ?: continue
            if (cur.projectId == projectId && !cur.archived) {
                entries[id] = cur.copy(archived = true)
                changed = true
            }
        }
        if (changed) save()
    }

    fun findMatchingMessages(messages: List<Pair<String, String>>, query: String): List<String> {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        return messages.filter { (_, body) -> body.lowercase().contains(clean) }.map { it.first }
    }

    private fun load(): List<ConversationMeta> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(ConversationMeta.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save() {
        val list = entries.values.toList()
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(ConversationMeta.serializer()), list), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }
}
