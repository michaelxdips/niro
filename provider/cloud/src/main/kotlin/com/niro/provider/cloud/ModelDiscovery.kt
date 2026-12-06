package com.niro.provider.cloud

import com.niro.core.contracts.ModelDescriptor
import com.niro.core.model.ModelId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Minimal non-streaming HTTP response used only by model discovery. */
data class JsonHttpResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Non-streaming GET boundary. Model discovery is a sibling endpoint of the streaming one, so it is
 * injected separately: adapters stay testable offline and a fake can prove the exact URL/headers.
 */
fun interface JsonHttpTransport {
    fun get(url: String, headers: Map<String, String>): JsonHttpResponse
}

/** Default discovery transport. Blocking by design: `listModels` is a one-shot suspend call. */
class OkHttpJsonTransport(private val client: OkHttpClient = defaultHttpClient()) : JsonHttpTransport {
    override fun get(url: String, headers: Map<String, String>): JsonHttpResponse {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            return JsonHttpResponse(
                status = response.code,
                body = response.body?.string().orEmpty(),
                headers = response.header("Retry-After")?.let { mapOf("retry-after" to it) }.orEmpty(),
            )
        }
    }
}

/**
 * Runs a discovery block and turns any thrown error (including a malformed base URL) into
 * [Result.failure], while never swallowing coroutine cancellation.
 */
internal suspend inline fun guardDiscovery(
    block: suspend () -> Result<List<ModelDescriptor>>,
): Result<List<ModelDescriptor>> = try {
    block()
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Result.failure<List<ModelDescriptor>>(error)
}

/**
 * One GET plus status classification plus a strict parser. A 200 with an unknown body shape fails
 * with the parser's precise message, discovery never falls back to a fabricated model list.
 *
 * The transport is blocking (`OkHttpJsonTransport` calls `execute()`), so the blocking section always
 * runs on [Dispatchers.IO]: `listModels` is a `suspend fun` and a caller on the main dispatcher, the
 * app's provider screen, must never inherit a network call. Regression test:
 * `ModelDiscoveryDispatchTest`.
 */
internal suspend fun fetchModelList(
    transport: JsonHttpTransport,
    url: String,
    headers: Map<String, String>,
    secret: String,
    parser: (String) -> Result<List<ModelDescriptor>>,
): Result<List<ModelDescriptor>> = try {
    withContext(Dispatchers.IO) {
        val response = transport.get(url, headers)
        if (response.status !in 200..299) {
            throw classifyHttpError(
                status = response.status,
                body = response.body,
                secret = secret,
                retryAfterSeconds = parseRetryAfter(response.headers["retry-after"]),
            )
        }
        Result.success(parser(response.body).getOrThrow())
    }
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Result.failure<List<ModelDescriptor>>(error)
}

/** OpenAI-compatible `GET /models` → `{data:[{id, ...}]}`. */
internal fun parseOpenAiModelList(body: String, protocol: String = "openai"): Result<List<ModelDescriptor>> {
    val root = parseJsonObject(body)
        ?: return Result.failure(IllegalStateException("$protocol model list is not a JSON object"))
    val data = root.array("data")
        ?: return Result.failure(IllegalStateException("$protocol model list has no 'data' array"))
    val models = data.objects().mapNotNull { entry ->
        val modelId = entry.str("id")?.trim().orEmpty()
        if (modelId.isEmpty()) return@mapNotNull null
        ModelDescriptor(modelId = ModelId(modelId), displayName = entry.str("display_name") ?: modelId)
    }
    if (data.isNotEmpty() && models.isEmpty()) {
        return Result.failure(IllegalStateException("$protocol model list entries carry no 'id'"))
    }
    return Result.success(models)
}

/** Anthropic `GET /models` → `{data:[{id, display_name}], has_more, last_id}`. */
internal fun parseAnthropicModelList(body: String): Result<List<ModelDescriptor>> {
    val root = parseJsonObject(body)
        ?: return Result.failure(IllegalStateException("anthropic model list is not a JSON object"))
    val data = root.array("data")
        ?: return Result.failure(IllegalStateException("anthropic model list has no 'data' array"))
    val models = data.objects().mapNotNull { entry ->
        val modelId = entry.str("id")?.trim().orEmpty()
        if (modelId.isEmpty()) return@mapNotNull null
        ModelDescriptor(modelId = ModelId(modelId), displayName = entry.str("display_name") ?: modelId)
    }
    if (data.isNotEmpty() && models.isEmpty()) {
        return Result.failure(IllegalStateException("anthropic model list entries carry no 'id'"))
    }
    return Result.success(models)
}

/** Gemini `GET /models` → `{models:[{name, displayName, inputTokenLimit, outputTokenLimit}]}`. */
internal fun parseGeminiModelList(body: String): Result<List<ModelDescriptor>> {
    val root = parseJsonObject(body)
        ?: return Result.failure(IllegalStateException("gemini model list is not a JSON object"))
    val data = root.array("models")
        ?: return Result.failure(IllegalStateException("gemini model list has no 'models' array"))
    val models = data.objects().mapNotNull { entry ->
        val name = entry.str("name")?.trim().orEmpty()
        if (name.isEmpty()) return@mapNotNull null
        val modelId = name.modelNameWithoutPrefix()
        if (modelId.isEmpty()) return@mapNotNull null
        val methods = entry.array("supportedGenerationMethods")
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        if (methods != null && "generateContent" !in methods) return@mapNotNull null
        ModelDescriptor(
            modelId = ModelId(modelId),
            displayName = entry.str("displayName") ?: modelId,
            contextWindowTokens = entry.int("inputTokenLimit"),
            maxOutputTokens = entry.int("outputTokenLimit"),
        )
    }
    if (data.isNotEmpty() && models.isEmpty()) {
        return Result.failure(IllegalStateException("gemini model list entries carry no usable 'name'"))
    }
    return Result.success(models)
}
