package com.niro.tool.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * JSON-RPC 2.0 envelopes as JSON trees. Nothing here is `@Serializable`: a hand-built envelope
 * cannot silently rename or drop a field, and there is no reflective serializer to keep in sync.
 */

internal const val JSONRPC_PARSE_ERROR: Int = -32700
internal const val JSONRPC_INVALID_REQUEST: Int = -32600
internal const val JSONRPC_METHOD_NOT_FOUND: Int = -32601
internal const val JSONRPC_INTERNAL_ERROR: Int = -32603

/**
 * One JSON-RPC failure. [code] is the wire code when the server sent one, or a standard code this
 * client uses to report a protocol violation it detected itself.
 */
class McpException(
    val code: Int,
    val detail: String,
    cause: Throwable? = null,
) : Exception("JSON-RPC error $code: $detail", cause)

internal fun requestEnvelope(id: Long, method: String, params: JsonObject?): JsonObject =
    buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        if (params != null) put("params", params)
    }

internal fun notificationEnvelope(method: String, params: JsonObject? = null): JsonObject =
    buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", method)
        if (params != null) put("params", params)
    }

/**
 * Returns the `result` of the response carrying [expectedId].
 *
 * Messages without an `id` are notifications and are ignored, which is what lets one SSE stream carry
 * progress notifications next to the response. A response with a different id is a protocol
 * violation: accepting it would hand one request another request's data.
 */
internal fun resultFor(messages: List<JsonElement>, expectedId: Long): JsonObject {
    var sawForeignId = false
    for (message in messages) {
        val obj = message as? JsonObject ?: continue
        if (!carriesId(obj, expectedId)) {
            if (obj["id"] != null) sawForeignId = true
            continue
        }
        val error = obj["error"]
        if (error != null) throw errorToException(error)
        return obj["result"] as? JsonObject
            ?: throw McpException(JSONRPC_INVALID_REQUEST, "response $expectedId carried no result object")
    }
    throw McpException(
        JSONRPC_INVALID_REQUEST,
        if (sawForeignId) {
            "server answered a different request id than $expectedId"
        } else {
            "server closed without answering request $expectedId"
        },
    )
}

private fun carriesId(obj: JsonObject, expectedId: Long): Boolean {
    val value = obj["id"] as? JsonPrimitive ?: return false
    return value.longOrNull == expectedId || value.contentOrNull == expectedId.toString()
}

private fun errorToException(error: JsonElement): McpException {
    val obj = error as? JsonObject
        ?: return McpException(JSONRPC_INTERNAL_ERROR, "malformed error object: $error")
    return McpException(
        code = obj["code"].integerOrNull() ?: JSONRPC_INTERNAL_ERROR,
        detail = obj["message"].textOrNull() ?: "no message",
    )
}

internal fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.integerOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

internal fun JsonElement?.flagOrNull(): Boolean? = (this as? JsonPrimitive)?.let { it.contentOrNull?.toBooleanStrictOrNull() }

/** Parses one wire body; batches are flattened so callers always see a message list. */
internal fun decodeMessages(text: String): List<JsonElement> =
    when (val parsed = Json.parseToJsonElement(text)) {
        is JsonArray -> parsed.toList()
        else -> listOf(parsed)
    }
