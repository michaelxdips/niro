package com.niro.provider.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Fallback for gateways that cannot send native tool calls and let the model write a JSON call
 * inside `&lt;tool_call&gt;...&lt;/tool_call&gt;` in the text stream instead.
 *
 * Native tool calling is never overridden: callers only ask for [toolCalls] when the protocol gave
 * them none, and the parser is only attached when the request actually offered tools. Without a
 * complete pair of tags the text passes through unchanged, so an answer that merely mentions the
 * tag name is not swallowed.
 */
class ToolCallTextParser(
    private val openTag: String = "<tool_call>",
    private val closeTag: String = "</tool_call>",
) {

    data class ToolCall(val name: String, val argumentsJson: String)

    private val buffer = StringBuilder()
    private val blocks = mutableListOf<String>()
    private var inside = false

    /** Accepts one visible-text delta; returns the text that is not part of a tool-call block. */
    fun accept(delta: String): String {
        if (delta.isEmpty()) return ""
        buffer.append(delta)
        return drain(final = false)
    }

    /** Ends the stream. An unterminated block is returned as text, not guessed into a call. */
    fun finish(): String {
        val visible = drain(final = true)
        buffer.clear()
        inside = false
        return visible
    }

    /** Every complete block decoded so far. Empty arguments are normalised to `{}`. */
    fun toolCalls(): List<ToolCall> = blocks.flatMap(::decodeBlock)

    private fun drain(final: Boolean): String {
        val visible = StringBuilder()
        while (true) {
            if (inside) {
                val at = buffer.indexOf(closeTag)
                if (at >= 0) {
                    blocks += buffer.substring(0, at)
                    buffer.delete(0, at + closeTag.length)
                    inside = false
                    continue
                }
                if (final) {
                    // No closing tag: restore the opening marker so nothing the model wrote is lost.
                    visible.append(openTag).append(buffer)
                    buffer.clear()
                    inside = false
                }
                break
            }
            val at = buffer.indexOf(openTag)
            if (at >= 0) {
                visible.append(buffer, 0, at)
                buffer.delete(0, at + openTag.length)
                inside = true
                continue
            }
            if (final) {
                visible.append(buffer)
                buffer.clear()
            } else {
                val keep = prefixSuffix(buffer, openTag)
                visible.append(buffer, 0, buffer.length - keep)
                buffer.delete(0, buffer.length - keep)
            }
            break
        }
        return visible.toString()
    }

    private fun prefixSuffix(text: CharSequence, tag: String): Int {
        val max = minOf(tag.length - 1, text.length)
        for (candidate in max downTo 1) {
            if (startsWithAt(text, text.length - candidate, tag, candidate)) return candidate
        }
        return 0
    }

    private fun startsWithAt(text: CharSequence, start: Int, tag: String, length: Int): Boolean {
        if (start < 0 || start + length > text.length) return false
        for (offset in 0 until length) {
            if (text[start + offset] != tag[offset]) return false
        }
        return true
    }

    private fun decodeBlock(raw: String): List<ToolCall> {
        val body = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (body.isEmpty()) return emptyList()
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        return when (element) {
            is JsonArray -> element.mapNotNull(::decodeOne)
            is JsonObject -> {
                val nested = element["tool_calls"] as? JsonArray
                if (nested != null) nested.mapNotNull(::decodeOne) else listOfNotNull(decodeOne(element))
            }
            else -> emptyList()
        }
    }

    private fun decodeOne(element: kotlinx.serialization.json.JsonElement): ToolCall? {
        val row = element as? JsonObject ?: return null
        val function = row["function"] as? JsonObject
        val name = stringOf(row, "name")
            ?: stringOf(row, "tool_name")
            ?: stringOf(row, "tool")
            ?: function?.let { stringOf(it, "name") }
            ?: return null
        if (name.isBlank()) return null
        val arguments = row["arguments"] ?: row["parameters"] ?: row["input"] ?: function?.get("arguments")
        val argumentsJson = when (arguments) {
            null -> "{}"
            is JsonPrimitive -> arguments.content.ifBlank { "{}" }
            else -> arguments.toString()
        }
        return ToolCall(name = name, argumentsJson = argumentsJson)
    }

    private fun stringOf(row: JsonObject, key: String): String? =
        (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: runCatching {
            row[key]?.jsonPrimitive?.content
        }.getOrNull()

    private companion object {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
