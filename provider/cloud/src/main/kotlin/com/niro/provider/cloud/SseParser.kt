package com.niro.provider.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Incremental Server-Sent-Events reader for OpenAI-compatible streams.
 *
 * Deliberately independent of networking so it can be tested byte-for-byte: feed it arbitrary
 * chunks (including ones that split an event in half) and it yields complete `data:` payloads.
 * It also survives the two shapes that break naive parsers: CRLF line endings and a final event
 * with no trailing blank line.
 */
class SseAccumulator {
    private val buffer = StringBuilder()
    private val dataLines = mutableListOf<String>()

    /** Feeds raw decoded bytes; returns every event completed by this chunk, in order. */
    fun feed(chunk: String): List<String> {
        val events = mutableListOf<String>()
        buffer.append(chunk)
        while (true) {
            val newlineIndex = buffer.indexOf('\n')
            if (newlineIndex < 0) break
            var line = buffer.substring(0, newlineIndex)
            buffer.delete(0, newlineIndex + 1)
            if (line.endsWith('\r')) line = line.dropLast(1)
            if (line.isEmpty()) {
                if (dataLines.isNotEmpty()) {
                    events += dataLines.joinToString("\n")
                    dataLines.clear()
                }
                continue
            }
            if (line.startsWith("data:")) {
                dataLines += line.removePrefix("data:").removePrefix(" ")
            }
            // Other SSE fields (event:, id:, retry:, comments) are ignored: OpenAI-compatible
            // streams carry everything needed inside the data payload.
        }
        return events
    }

    /** Call once the socket ends: flushes an unterminated final event. */
    fun finish(): List<String> {
        val tail = buffer.toString()
        buffer.clear()
        if (tail.isNotEmpty() && tail.startsWith("data:")) {
            dataLines += tail.removePrefix("data:").removePrefix(" ").trimEnd('\r', '\n')
        }
        val events = if (dataLines.isEmpty()) emptyList() else listOf(dataLines.joinToString("\n"))
        dataLines.clear()
        return events
    }
}

/** Parsed view of one OpenAI-compatible streaming chunk. */
data class ChatChunk(
    val textDelta: String? = null,
    val reasoningDelta: String? = null,
    val toolCall: ToolCallDelta? = null,
    /** All tool-call fragments in this frame; parallel calls arrive in one delta array. */
    val toolCalls: List<ToolCallDelta> = emptyList(),
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val finishReason: String? = null,
    val done: Boolean = false,
    /** Present when the server reports an error inside an HTTP 200 stream. */
    val error: ProviderErrorPayload? = null,
)

data class ToolCallDelta(val index: Int, val id: String?, val name: String?, val argumentsFragment: String?)

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * Maps one `data:` payload to a chunk. Returns null for payloads that carry no user-visible
 * information (role-only deltas, usage-only frames), so callers never see empty events. Any
 * syntactically valid but wrongly shaped JSON is dropped as well instead of killing the stream.
 */
fun parseChatChunk(payload: String): ChatChunk? = runCatching { parseChatChunkUnsafe(payload) }.getOrNull()

private fun parseChatChunkUnsafe(payload: String): ChatChunk? {
    if (payload.trim() == "[DONE]") return ChatChunk(done = true)
    val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
    val usage = root["usage"] as? JsonObject
    val choice = (root["choices"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.jsonObject
    val delta = choice?.get("delta") as? JsonObject

    val calls = delta?.get("tool_calls") as? kotlinx.serialization.json.JsonArray
    val toolCallDeltas = calls?.mapNotNull { element ->
        val call = element as? JsonObject ?: return@mapNotNull null
        val index = call["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        val function = call["function"] as? JsonObject
        ToolCallDelta(
            index = index,
            id = call["id"]?.jsonPrimitive?.contentOrNullSafe(),
            name = function?.get("name")?.jsonPrimitive?.contentOrNullSafe(),
            argumentsFragment = function?.get("arguments")?.jsonPrimitive?.contentOrNullSafe(),
        )
    }.orEmpty()

    val chunk = ChatChunk(
        textDelta = delta?.get("content")?.jsonPrimitive?.contentOrNullSafe(),
        reasoningDelta = delta?.get("reasoning_content")?.jsonPrimitive?.contentOrNullSafe()
            ?: delta?.get("reasoning")?.jsonPrimitive?.contentOrNullSafe(),
        toolCall = toolCallDeltas.firstOrNull(),
        toolCalls = toolCallDeltas,
        inputTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.content?.toIntOrNull(),
        outputTokens = usage?.get("completion_tokens")?.jsonPrimitive?.content?.toIntOrNull(),
        finishReason = choice?.get("finish_reason")?.jsonPrimitive?.contentOrNullSafe(),
        error = if (root["error"] != null || (root["type"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNullSafe() == "error") {
            parseProviderError(payload)
        } else {
            null
        },
    )
    // Payloads that carry no information (role-only frames, empty choice arrays, keep-alives) are
    // dropped here so callers never receive a no-op event.
    val informative = chunk.textDelta != null || chunk.reasoningDelta != null || chunk.toolCall != null ||
        chunk.inputTokens != null || chunk.outputTokens != null || chunk.finishReason != null ||
        chunk.error != null
    return chunk.takeIf { informative }
}

private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
    if (this is kotlinx.serialization.json.JsonNull) null else content
