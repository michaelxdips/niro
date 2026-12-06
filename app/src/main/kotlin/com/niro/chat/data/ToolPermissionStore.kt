package com.niro.chat.data

import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolGrant
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Remembers which tools the user has already approved, so a harness does not ask the same question
 * on every launch.
 *
 * Deliberately not the same list as the tier policy: tiers live in code and say what *may* need
 * asking, this file says what the human already answered. A tool removed from the registry keeps its
 * entry harmlessly; a tool never seen is never allowed by inheritance.
 *
 * Approvals carry the scope the user picked. [PermissionScope.ONCE] and
 * [PermissionScope.CONVERSATION] are runtime state only: they are held in memory, because a one-shot
 * approval that survived a process restart would be a permanent approval wearing a different name.
 */
class ToolPermissionStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true },
) {

    @Serializable
    private data class Document(
        val version: Int = 2,
        val always: List<String> = emptyList(),
        val conversations: Map<String, List<String>> = emptyMap(),
    )

    /** One-shot approvals. Never written to disk, by design. */
    private val once = linkedSetOf<String>()

    @Synchronized
    fun allowed(): Set<String> {
        val document = read()
        return document.always.toSet() +
            document.conversations.values.flatten().toSet() +
            once
    }

    /** Every approval whose scope outlives the call, which is what the confirmation gate consults. */
    @Synchronized
    fun isAllowed(tool: String): Boolean = tool in read().always

    /** Same question with a conversation in hand, so a CONVERSATION grant can be honoured. */
    @Synchronized
    fun isAllowed(tool: String, conversationId: String?): Boolean {
        if (tool in read().always) return true
        if (tool in once) return true
        if (conversationId == null) return false
        return tool in read().conversations[conversationId].orEmpty()
    }

    @Synchronized
    fun allow(tool: String): Set<String> = grant(tool, PermissionScope.ALWAYS)

    /** Records an approval at the scope the user chose, and returns the full allow set. */
    @Synchronized
    fun grant(tool: String, scope: PermissionScope, conversationId: String? = null): Set<String> {
        if (tool.isBlank()) return allowed()
        when (scope) {
            PermissionScope.ONCE -> once += tool
            PermissionScope.ALWAYS -> {
                val document = read()
                write(document.copy(always = (document.always + tool).distinct().sorted()))
            }
            PermissionScope.CONVERSATION -> {
                val key = conversationId ?: return allowed()
                val document = read()
                val tools = (document.conversations[key].orEmpty() + tool).distinct().sorted()
                write(document.copy(conversations = document.conversations + (key to tools)))
            }
        }
        return allowed()
    }

    /** Spends a one-shot approval. The caller runs the tool once; the next call asks again. */
    @Synchronized
    fun takeOnce(tool: String): Boolean = once.remove(tool)

    @Synchronized
    fun revoke(tool: String): Set<String> {
        once -= tool
        val document = read()
        write(
            document.copy(
                always = document.always.filterNot { it == tool },
                conversations = document.conversations
                    .mapValues { (_, tools) -> tools.filterNot { it == tool } }
                    .filterValues { it.isNotEmpty() },
            ),
        )
        return allowed()
    }

    /** Revokes exactly one stored grant, leaving the same tool approved at another scope alone. */
    @Synchronized
    fun revoke(grant: ToolGrant): Set<String> = when (grant.scope) {
        PermissionScope.ONCE -> {
            once -= grant.tool
            allowed()
        }
        PermissionScope.ALWAYS -> {
            val document = read()
            write(document.copy(always = document.always.filterNot { it == grant.tool }))
            allowed()
        }
        PermissionScope.CONVERSATION -> {
            val key = grant.conversationId ?: return allowed()
            val document = read()
            val remaining = document.conversations[key].orEmpty().filterNot { it == grant.tool }
            val conversations = if (remaining.isEmpty()) {
                document.conversations - key
            } else {
                document.conversations + (key to remaining)
            }
            write(document.copy(conversations = conversations))
            allowed()
        }
    }

    @Synchronized
    fun revokeAll(): Set<String> {
        once.clear()
        write(Document())
        return emptySet()
    }

    /** Every stored approval, newest scope included, for the Tools and permissions screen. */
    @Synchronized
    fun grants(): List<ToolGrant> {
        val document = read()
        val always = document.always.sorted().map { ToolGrant(it, PermissionScope.ALWAYS) }
        val conversations = document.conversations.toSortedMap().flatMap { (conversation, tools) ->
            tools.sorted().map { ToolGrant(it, PermissionScope.CONVERSATION, conversation) }
        }
        val oneShot = once.sorted().map { ToolGrant(it, PermissionScope.ONCE) }
        return always + conversations + oneShot
    }

    @Synchronized
    fun clear(): Set<String> = revokeAll()

    private fun read(): Document {
        if (!file.exists()) return Document()
        val raw = runCatching { file.readText() }.getOrNull() ?: return Document()
        // A v1 file is a bare JSON array of tool names. Reading it as the v2 shape keeps every
        // approval a user already gave instead of silently resetting them on upgrade.
        runCatching { json.decodeFromString<Document>(raw) }.getOrNull()?.let { document ->
            return document.copy(version = 2)
        }
        val legacy = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrNull().orEmpty()
        return Document(version = 2, always = legacy.distinct().sorted())
    }

    private fun write(document: Document): Set<String> {
        file.parentFile?.mkdirs()
        val encoded = buildString {
            append("{\n")
            append("  \"version\": 2,\n")
            append("  \"always\": ")
            append(json.encodeToString(ListSerializer(String.serializer()), document.always.sorted()))
            append(",\n  \"conversations\": ")
            append(
                json.encodeToString(
                    MapSerializer(String.serializer(), ListSerializer(String.serializer())),
                    document.conversations.mapValues { (_, tools) -> tools.sorted() }.toSortedMap(),
                ),
            )
            append("\n}\n")
        }
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(encoded)
        if (file.exists() && !file.delete()) {
            part.delete()
            return allowed()
        }
        part.renameTo(file)
        return allowed()
    }
}
