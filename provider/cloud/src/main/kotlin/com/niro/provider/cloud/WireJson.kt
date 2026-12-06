package com.niro.provider.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Shared lenient decoder. Unknown/absent fields never fail a stream. */
internal val wireJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** Thrown after a terminal event so the transport closes the socket instead of awaiting keep-alive. */
internal object StreamEnded : RuntimeException(null, null, false, false)

internal fun parseJsonObject(payload: String): JsonObject? =
    runCatching { wireJson.parseToJsonElement(payload).jsonObject }.getOrNull()

internal fun JsonObject.str(key: String): String? {
    val value = this[key]
    if (value is JsonNull) return null
    return (value as? JsonPrimitive)?.content
}

internal fun JsonObject.int(key: String): Int? = str(key)?.toIntOrNull()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonElement?.elementObjOrNull(): JsonObject? = this as? JsonObject

internal fun JsonArray.objects(): List<JsonObject> = mapNotNull { it as? JsonObject }

internal fun JsonObject.bool(key: String): Boolean = str(key)?.toBooleanStrictOrNull() ?: false

internal fun String.modelNameWithoutPrefix(): String = removePrefix("models/")
