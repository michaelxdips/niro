package com.niro.chat.data.portability

import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Importer for ChatGPT and Claude account export archives.
 *
 * Both products export one JSON file whose shape differs from Niro's archive. This class converts
 * either shape into a [PortableArchive] with linear parent links and no Runs, then hands it to the
 * same [PortableTransfer] path a native archive uses: same size caps, same structural rules, same
 * validate-then-write transaction. There is no second writer and no second set of rules.
 *
 * What is deliberately not preserved: branching (both products export a tree, this maps the visible
 * answer chain in timestamp order), tool call payloads, attachments and any product-specific
 * metadata. What is preserved: conversation title, role, message text, timestamps and order.
 *
 * No rejection message quotes archive content. [FrontierImport.Rejected.reason] describes the shape
 * that was missing, never a value found in the file.
 */
enum class FrontierArchive(val label: String) {
    CHATGPT("ChatGPT"),
    CLAUDE("Claude"),
}

sealed interface FrontierImport {

    /** [archive] is ready for [PortableTransfer.import] after [PortableArchiveCodec.encode]. */
    data class Converted(val archive: PortableArchive, val skippedMessages: Int) : FrontierImport

    data class Rejected(val reason: String) : FrontierImport
}

object FrontierImporter {

    private const val MAX_CONVERSATIONS = 5_000
    private const val MAX_MESSAGES_PER_CONVERSATION = 20_000

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Null when the file looks like neither export. Detection never throws. */
    fun detect(text: String): FrontierArchive? {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
        val conversations = conversationsArray(root) ?: return null
        val first = conversations.firstOrNull() as? JsonObject ?: return null
        return when {
            "mapping" in first -> FrontierArchive.CHATGPT
            "chat_messages" in first -> FrontierArchive.CLAUDE
            else -> null
        }
    }

    fun convert(text: String): FrontierImport {
        val source = detect(text) ?: return FrontierImport.Rejected(
            "This file is neither a ChatGPT nor a Claude export. Nothing was imported.",
        )
        return convert(text, source)
    }

    fun convert(text: String, source: FrontierArchive): FrontierImport {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: return FrontierImport.Rejected("The file is not JSON. Nothing was imported.")
        val conversations = conversationsArray(root)
            ?: return FrontierImport.Rejected("The file has no conversation list. Nothing was imported.")
        if (conversations.size > MAX_CONVERSATIONS) {
            return FrontierImport.Rejected(
                "This export holds ${conversations.size} conversations; the limit is $MAX_CONVERSATIONS. " +
                    "Nothing was imported.",
            )
        }
        return when (source) {
            FrontierArchive.CHATGPT -> convertChatGpt(conversations)
            FrontierArchive.CLAUDE -> convertClaude(conversations)
        }
    }

    private fun conversationsArray(root: JsonElement): JsonArray? = when (root) {
        is JsonArray -> root
        is JsonObject -> root["conversations"] as? JsonArray
        else -> null
    }

    private fun convertChatGpt(conversations: JsonArray): FrontierImport {
        val converted = ArrayList<PortableConversation>()
        var skipped = 0
        conversations.forEachIndexed { index, element ->
            val conversation = element as? JsonObject ?: return@forEachIndexed
            val conversationId = conversation["id"].string()?.takeIf { it.isNotBlank() } ?: "chatgpt-$index"
            val nodes = conversation["mapping"] as? JsonObject
            if (nodes == null) {
                skipped += 1
                return@forEachIndexed
            }
            val ordered = nodes.entries.mapNotNull { (nodeId, node) ->
                val body = (node as? JsonObject)?.get("message") as? JsonObject ?: return@mapNotNull null
                val role = ((body["author"] as? JsonObject)?.get("role")).string()
                val text = chatGptText(body)
                if (role == null || text.isBlank()) {
                    skipped += 1
                    return@mapNotNull null
                }
                if (role != "user" && role != "assistant") {
                    skipped += 1
                    return@mapNotNull null
                }
                TimedNode(
                    id = nodeId,
                    role = if (role == "user") "USER" else "ASSISTANT",
                    text = text,
                    atMs = (body["create_time"]).secondsToMs() ?: 0L,
                )
            }.sortedWith(compareBy({ it.atMs }, { it.id }))
            if (ordered.size > MAX_MESSAGES_PER_CONVERSATION) {
                return FrontierImport.Rejected(
                    "Conversation $conversationId holds ${ordered.size} messages; the limit is " +
                        "$MAX_MESSAGES_PER_CONVERSATION. Nothing was imported.",
                )
            }
            if (ordered.isEmpty()) {
                skipped += 1
                return@forEachIndexed
            }
            val createdAt = (conversation["create_time"]).secondsToMs() ?: ordered.first().atMs
            val updatedAt = (conversation["update_time"]).secondsToMs() ?: ordered.last().atMs
            converted += linearConversation(
                id = "chatgpt-$conversationId",
                title = conversation["title"].string(),
                createdAt = createdAt,
                updatedAt = updatedAt,
                nodes = ordered,
                idPrefix = "chatgpt-$conversationId",
            )
        }
        return finish(converted, skipped)
    }

    private fun convertClaude(conversations: JsonArray): FrontierImport {
        val converted = ArrayList<PortableConversation>()
        var skipped = 0
        conversations.forEachIndexed { index, element ->
            val conversation = element as? JsonObject ?: return@forEachIndexed
            val conversationId = conversation["uuid"].string()?.takeIf { it.isNotBlank() } ?: "claude-$index"
            val messages = conversation["chat_messages"] as? JsonArray
            if (messages == null) {
                skipped += 1
                return@forEachIndexed
            }
            val ordered = messages.mapIndexedNotNull { messageIndex, item ->
                val body = item as? JsonObject ?: return@mapIndexedNotNull null
                val sender = body["sender"].string()
                val role = when (sender) {
                    "human", "user" -> "USER"
                    "assistant" -> "ASSISTANT"
                    else -> null
                }
                if (role == null) {
                    skipped += 1
                    return@mapIndexedNotNull null
                }
                val text = claudeText(body)
                if (text.isBlank()) {
                    skipped += 1
                    return@mapIndexedNotNull null
                }
                TimedNode(
                    id = body["uuid"].string()?.takeIf { it.isNotBlank() } ?: "m$messageIndex",
                    role = role,
                    text = text,
                    atMs = isoToEpochMs(body["created_at"].string()) ?: 0L,
                )
            }
            if (ordered.size > MAX_MESSAGES_PER_CONVERSATION) {
                return FrontierImport.Rejected(
                    "Conversation $conversationId holds ${ordered.size} messages; the limit is " +
                        "$MAX_MESSAGES_PER_CONVERSATION. Nothing was imported.",
                )
            }
            if (ordered.isEmpty()) {
                skipped += 1
                return@forEachIndexed
            }
            val createdAt = isoToEpochMs(conversation["created_at"].string()) ?: ordered.first().atMs
            val updatedAt = isoToEpochMs(conversation["updated_at"].string()) ?: ordered.last().atMs
            converted += linearConversation(
                id = "claude-$conversationId",
                title = conversation["name"].string(),
                createdAt = createdAt,
                updatedAt = updatedAt,
                nodes = ordered,
                idPrefix = "claude-$conversationId",
            )
        }
        return finish(converted, skipped)
    }

    private fun finish(converted: List<PortableConversation>, skipped: Int): FrontierImport {
        if (converted.isEmpty()) {
            return FrontierImport.Rejected(
                "No readable conversation was found in this export. Nothing was imported.",
            )
        }
        val exportedAt = converted.maxOfOrNull { it.updatedAtEpochMs } ?: 0L
        return FrontierImport.Converted(
            archive = PortableArchive(
                formatVersion = PortableArchiveCodec.FORMAT_VERSION,
                exportedAtEpochMs = exportedAt,
                appVersionName = "frontier-import",
                appVersionCode = 0,
                conversations = converted,
            ),
            skippedMessages = skipped,
        )
    }

    /**
     * One linear branch: every message hangs off the previous one, so the imported conversation has
     * exactly the order the export showed. Runs stay empty and `runId` stays null on purpose: the
     * frontier export has no Run identity, and inventing one would fabricate activity.
     */
    private fun linearConversation(
        id: String,
        title: String?,
        createdAt: Long,
        updatedAt: Long,
        nodes: List<TimedNode>,
        idPrefix: String,
    ): PortableConversation {
        val messages = ArrayList<PortableMessage>(nodes.size)
        nodes.forEachIndexed { index, node ->
            messages += PortableMessage(
                id = "$idPrefix-${node.id}",
                parentMessageId = if (index == 0) null else messages[index - 1].id,
                branchId = "main",
                role = node.role,
                content = node.text,
                reasoning = null,
                finalizedAtEpochMs = node.atMs.takeIf { it > 0L },
                createdAtEpochMs = node.atMs,
                runId = null,
                status = "complete",
                errorCode = null,
                textVersion = 0,
            )
        }
        return PortableConversation(
            id = id,
            title = title?.takeIf { it.isNotBlank() },
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = updatedAt.coerceAtLeast(createdAt),
            selectedBranchId = "main",
            messages = messages,
            runs = emptyList(),
        )
    }

    private fun chatGptText(message: JsonObject): String {
        val content = message["content"]
        val parts = (content as? JsonObject)?.get("parts") as? JsonArray
        if (parts != null) {
            val joined = parts.mapNotNull { part -> (part as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
            if (joined.isNotEmpty()) return joined.joinToString("\n")
        }
        (content as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotBlank()) return it }
        return (message["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    private fun claudeText(message: JsonObject): String {
        val blocks = message["content"] as? JsonArray
        if (blocks != null) {
            val text = blocks.mapNotNull { block ->
                val body = block as? JsonObject ?: return@mapNotNull null
                if (body["type"].string() != "text") return@mapNotNull null
                body["text"].string()?.takeIf { it.isNotBlank() }
            }
            if (text.isNotEmpty()) return text.joinToString("\n")
        }
        return message["text"].string().orEmpty()
    }

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.secondsToMs(): Long? =
        (this as? JsonPrimitive)?.doubleOrNull?.let { seconds -> (seconds * 1000.0).toLong() }

    private fun isoToEpochMs(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
    }

    private data class TimedNode(
        val id: String,
        val role: String,
        val text: String,
        val atMs: Long,
    )
}
