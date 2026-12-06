package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Normalised provider error payload (`error` object or response-level `error`). */
data class ProviderErrorPayload(
    val status: Int? = null,
    val type: String? = null,
    val message: String? = null,
    val code: String? = null,
)

private val errorJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** Reads `{error:{message,type,code,status}}` or `{message,type,code}` bodies. Never includes headers. */
fun parseProviderError(body: String): ProviderErrorPayload? {
    val root = runCatching { errorJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
    val error = root["error"] as? JsonObject ?: root
    val status = (error["status"] ?: error["code"]).asIntOrNull()
    val type = (error["type"] as? JsonPrimitive)?.content
    val message = (error["message"] as? JsonPrimitive)?.content
    val code = (error["code"] as? JsonPrimitive)?.content
    if (type == null && message == null && code == null && root["error"] == null) return null
    return ProviderErrorPayload(status = status, type = type, message = message, code = code)
}

/** Maps a normalised payload to the shared error taxonomy. Messages are bounded and credential-free. */
fun generationError(payload: ProviderErrorPayload, fallbackStatus: Int = 500, secret: String = ""): GenerationError {
    val status = payload.status ?: fallbackStatus
    val type = payload.type.orEmpty().lowercase()
    val code = payload.code.orEmpty().lowercase()
    val message = redact((payload.message ?: payload.type ?: payload.code ?: "provider error").take(300), secret)
    return when {
        status == 401 || status == 403 || "auth" in type || "api_key" in type || "permission" in type ||
            "auth" in code || "api_key" in code || "permission" in code ->
            GenerationError.Authentication(message)
        status == 429 || "rate_limit" in type || "resource_exhausted" in code || "quota" in type ||
            "rate_limit" in code || "quota" in code ->
            GenerationError.RateLimited(message)
        status == 408 || status == 504 || "timeout" in type || "timeout" in code -> GenerationError.Timeout(message)
        status in 400..499 || "invalid_request" in type || "invalid_request" in code -> GenerationError.BadRequest(message)
        "overloaded" in type -> GenerationError.ServerError(529, message)
        else -> GenerationError.ServerError(status.coerceAtLeast(500), message)
    }
}

/** HTTP status → taxonomy, with the provider message (truncated, credential-redacted). */
fun classifyHttpError(
    status: Int,
    body: String,
    secret: String = "",
    retryAfterSeconds: Long? = null,
): GenerationError {
    return when {
        status == 401 || status == 403 -> GenerationError.Authentication(shortDetail(body, status, secret))
        status == 429 -> GenerationError.RateLimited(shortDetail(body, status, secret), retryAfterSeconds)
        status == 408 || status == 504 -> GenerationError.Timeout(shortDetail(body, status, secret))
        status in 400..499 -> GenerationError.BadRequest(shortDetail(body, status, secret))
        else -> GenerationError.ServerError(status, shortDetail(body, status, secret), retryAfterSeconds)
    }
}

/**
 * Reads `Retry-After` in either of its two RFC 9110 forms: delta-seconds (`120`) or an HTTP-date.
 * Malformed values are ignored rather than guessed, so a bad header never becomes an invented wait.
 */
fun parseRetryAfter(raw: String?): Long? {
    val value = raw?.trim()
    if (value.isNullOrEmpty()) return null
    value.toLongOrNull()?.let { return it.coerceAtLeast(0) }
    val date = runCatching {
        java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
    }.getOrNull() ?: return null
    val millis = date.toInstant().toEpochMilli() - System.currentTimeMillis()
    return (millis / 1000).coerceAtLeast(0)
}

private fun redact(text: String, secret: String): String =
    if (secret.isBlank()) text else text.replace(secret, "[redacted]")

/** Rebuilds a classified error with the credential scrubbed from its message. */
fun redact(error: GenerationError, secret: String): GenerationError {
    val message = error.message.orEmpty()
    if (secret.isBlank() || !message.contains(secret)) return error
    val clean = message.replace(secret, "[redacted]")
    return when (error) {
        is GenerationError.Authentication -> GenerationError.Authentication(clean)
        is GenerationError.RateLimited -> GenerationError.RateLimited(clean, error.retryAfterSeconds)
        is GenerationError.Timeout -> GenerationError.Timeout(clean)
        is GenerationError.BadRequest -> GenerationError.BadRequest(clean)
        is GenerationError.ServerError -> GenerationError.ServerError(error.status, clean, error.retryAfterSeconds)
        is GenerationError.MalformedStream -> GenerationError.MalformedStream(clean)
        is GenerationError.IncompleteStream -> GenerationError.IncompleteStream(clean)
        is GenerationError.EmptyResponse -> GenerationError.EmptyResponse()
        is GenerationError.Cancelled -> GenerationError.Cancelled()
        is GenerationError.Persistence -> GenerationError.Persistence(clean)
        else -> error
    }
}

private fun shortDetail(body: String, status: Int, secret: String): String {
    val message = parseProviderError(body)?.message
    return if (message.isNullOrBlank()) "HTTP $status" else "HTTP $status: ${redact(message.take(240), secret)}"
}

private fun kotlinx.serialization.json.JsonElement?.asIntOrNull(): Int? =
    (this as? JsonPrimitive)?.content?.toIntOrNull()
