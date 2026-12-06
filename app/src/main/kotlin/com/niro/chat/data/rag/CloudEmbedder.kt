package com.niro.chat.data.rag

import com.niro.data.database.security.CredentialRead
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** One fully built embedder HTTP request. The authorization header is already in [headers]. */
data class EmbeddingHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

data class EmbeddingHttpResponse(
    val status: Int,
    val body: String,
)

/** Blocking transport boundary, so the request shape and the parser are testable offline. */
fun interface EmbeddingHttpTransport {
    fun post(request: EmbeddingHttpRequest): EmbeddingHttpResponse
}

/**
 * Default transport, on `java.net.HttpURLConnection` because the app module has no HTTP client of its
 * own and adding one for a single POST would be a dependency for nothing.
 *
 * Redirects are refused: following one would replay the bearer token to whatever host the redirect
 * names. Failures are reported as status codes only; nothing here logs a header or a body.
 */
class HttpUrlEmbeddingTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) : EmbeddingHttpTransport {

    override fun post(request: EmbeddingHttpRequest): EmbeddingHttpResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return EmbeddingHttpResponse(status = status, body = body)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Where the embedder reads its key. Implemented in the app by `SecureCredentialStore.read`, kept as a
 * port so this file cannot persist or print a secret and so the failure kinds are testable off device.
 */
fun interface EmbedderCredentialReader {
    fun read(credentialId: String): CredentialRead
}

/** Everything the embedder request needs. No secret field: the key is read per call. */
data class EmbedderConfig(
    val endpoint: String,
    val model: String,
    val credentialId: String,
)

/**
 * A failure the user is allowed to see: never contains the key, the header map or a raw response body.
 * [reason] is a fixed sentence so the retrieval layer can put it in front of the user unchanged.
 */
class EmbeddingUnavailable(reason: String) : Exception(reason)

/**
 * OpenAI-compatible `POST /embeddings` client.
 *
 * The key is read through [EmbedderCredentialReader] on every call, so a rotated key takes effect
 * without a restart and no copy of the secret is held here. Every failure path returns
 * [Result.failure] with an [EmbeddingUnavailable]: missing key, unreadable key, non-2xx status,
 * malformed JSON, an empty vector or a non-finite component. The caller falls back to keyword search
 * and says so; nothing pretends the semantic half ran.
 */
class CloudEmbedder(
    private val config: EmbedderConfig,
    private val credentials: EmbedderCredentialReader,
    private val transport: EmbeddingHttpTransport,
) : Embedder {

    override suspend fun embed(text: String): Result<FloatArray> {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return Result.failure(EmbeddingUnavailable("Embedding text is blank"))
        }
        if (config.endpoint.isBlank() || config.model.isBlank() || config.credentialId.isBlank()) {
            return Result.failure(EmbeddingUnavailable("Embedder endpoint, model and credential are required"))
        }
        val secret = when (val stored = credentials.read(config.credentialId)) {
            CredentialRead.Absent ->
                return Result.failure(EmbeddingUnavailable("No embedder key is stored"))
            is CredentialRead.Unreadable ->
                return Result.failure(
                    EmbeddingUnavailable("The stored embedder key cannot be read (${stored.reason.name})"),
                )
            is CredentialRead.Readable -> stored.value
        }
        if (secret.isBlank()) {
            return Result.failure(EmbeddingUnavailable("No embedder key is stored"))
        }

        val request = EmbeddingHttpRequest(
            url = config.endpoint,
            headers = mapOf(
                "Authorization" to "Bearer $secret",
                "Accept" to "application/json",
            ),
            body = requestBody(config.model, clean),
        )

        return try {
            withContext(Dispatchers.IO) {
                val response = transport.post(request)
                if (response.status !in 200..299) {
                    Result.failure(
                        EmbeddingUnavailable("Embedding endpoint returned HTTP ${response.status}"),
                    )
                } else {
                    parseEmbeddingBody(response.body)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(
                EmbeddingUnavailable("Embedding request failed (${error::class.simpleName ?: "error"})"),
            )
        }
    }

    private fun requestBody(model: String, text: String): String = buildString {
        append("{\"model\":")
        append(JsonPrimitive(model).toString())
        append(",\"input\":")
        append(JsonPrimitive(text).toString())
        append('}')
    }
}

/**
 * `{ "data": [ { "embedding": [0.1, ...] } ] }` to a float array.
 *
 * A body with a non-numeric component is rejected instead of silently dropping it: a shorter vector
 * would still compare, just against the wrong space.
 */
internal fun parseEmbeddingBody(body: String): Result<FloatArray> {
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
        ?: return Result.failure(EmbeddingUnavailable("Embedding response is not a JSON object"))
    val data = root["data"] as? JsonArray
        ?: return Result.failure(EmbeddingUnavailable("Embedding response has no data array"))
    val first = data.firstOrNull() as? JsonObject
        ?: return Result.failure(EmbeddingUnavailable("Embedding response has no data entry"))
    val embedding = first["embedding"] as? JsonArray
        ?: return Result.failure(EmbeddingUnavailable("Embedding response has no embedding array"))

    val values = FloatArray(embedding.size)
    embedding.forEachIndexed { index, element ->
        val number = (element as? JsonPrimitive)?.doubleOrNull
            ?: return Result.failure(
                EmbeddingUnavailable("Embedding response carried a non-numeric component at $index"),
            )
        val value = number.toFloat()
        if (!value.isFinite()) {
            return Result.failure(
                EmbeddingUnavailable("Embedding response carried a non-finite component at $index"),
            )
        }
        values[index] = value
    }
    if (values.isEmpty()) {
        return Result.failure(EmbeddingUnavailable("Embedding response carried an empty vector"))
    }
    return Result.success(values)
}
