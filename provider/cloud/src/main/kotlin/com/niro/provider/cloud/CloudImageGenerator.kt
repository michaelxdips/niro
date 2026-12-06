package com.niro.provider.cloud

import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class ImageHttpResponse(
    val status: Int,
    val body: String,
)

fun interface ImageHttpTransport {
    suspend fun post(url: String, headers: Map<String, String>, body: String): ImageHttpResponse
}

class OkHttpImageHttpTransport(
    private val client: OkHttpClient = defaultImageHttpClient(),
) : ImageHttpTransport {

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): ImageHttpResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(request).execute().use { response ->
            ImageHttpResponse(
                status = response.code,
                body = response.body.string(),
            )
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}

fun defaultImageHttpClient(): OkHttpClient = defaultHttpClient()
    .newBuilder()
    .readTimeout(120, TimeUnit.SECONDS)
    .build()

fun networkImageTransport(profile: ProviderNetworkProfile): ImageHttpTransport =
    OkHttpImageHttpTransport(defaultImageHttpClient().withNetworkProfile(profile))

sealed interface CloudImageResult {
    data class Success(
        val bytes: ByteArray,
        val mimeType: String,
        val revisedPrompt: String? = null,
    ) : CloudImageResult

    data class Failure(val message: String) : CloudImageResult
}

/**
 * BYOK image generation client for OpenAI-compatible `/images/generations` endpoints.
 */
class OpenAiImageClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val profile: ProviderNetworkProfile = ProviderNetworkProfile(),
    private val transport: ImageHttpTransport = networkImageTransport(profile),
) {

    suspend fun generate(
        prompt: String,
        size: String = "1024x1024",
        quality: String? = null,
        model: String? = null,
    ): CloudImageResult {
        val effectiveModel = model?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        val url = "${baseUrl.trimEnd('/')}/images/generations"
        val payload = buildJsonObject {
            put("model", effectiveModel)
            put("prompt", prompt)
            put("n", 1)
            put("size", size)
            if (quality != null) put("quality", quality)
            if (!effectiveModel.startsWith("gpt-image-", ignoreCase = true)) {
                put("response_format", "b64_json")
            }
        }
        val headers = mergeProfileHeaders(
            profile = profile,
            authHeaders = buildMap {
                put("Content-Type", "application/json")
                if (apiKey.isNotBlank()) put("Authorization", "Bearer $apiKey")
            },
        )
        return executeImagePost(transport, url, headers, payload.toString()) { root ->
            val first = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: return@executeImagePost CloudImageResult.Failure("provider returned no image entries")
            val b64 = first.textOrNull("b64_json")
            if (b64 == null) {
                val remoteUrl = first.textOrNull("url")
                return@executeImagePost if (remoteUrl != null) {
                    CloudImageResult.Failure("provider returned an image URL instead of inline b64_json data")
                } else {
                    CloudImageResult.Failure("provider response did not include b64_json image bytes")
                }
            }
            val bytes = decodeBase64Bytes(b64)
                ?: return@executeImagePost CloudImageResult.Failure("provider returned invalid base64 image data")
            CloudImageResult.Success(
                bytes = bytes,
                mimeType = "image/png",
                revisedPrompt = first.textOrNull("revised_prompt"),
            )
        }
    }

    companion object {
        const val DEFAULT_MODEL: String = "gpt-image-1"
    }
}

/**
 * BYOK image generation client for Google Gemini (`:predict` for Imagen models and
 * `:generateContent` with `responseModalities = ["IMAGE", "TEXT"]` for Gemini image models).
 */
class GeminiImageClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val profile: ProviderNetworkProfile = ProviderNetworkProfile(),
    private val transport: ImageHttpTransport = networkImageTransport(profile),
) {

    suspend fun generate(
        prompt: String,
        model: String? = null,
    ): CloudImageResult {
        val effectiveModel = model?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        val isGeminiMultimodal = effectiveModel.startsWith("gemini-", ignoreCase = true)
        val trimmedBase = baseUrl.trimEnd('/')
        val headers = mergeProfileHeaders(
            profile = profile,
            authHeaders = buildMap {
                put("Content-Type", "application/json")
                if (apiKey.isNotBlank()) put("x-goog-api-key", apiKey)
            },
        )
        return if (isGeminiMultimodal) {
            val url = "$trimmedBase/models/$effectiveModel:generateContent"
            val payload = buildJsonObject {
                putJsonArray("contents") {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                add(buildJsonObject { put("text", prompt) })
                            }
                        },
                    )
                }
                putJsonObject("generationConfig") {
                    put("responseModalities", buildJsonArray { add("IMAGE"); add("TEXT") })
                }
            }
            executeImagePost(transport, url, headers, payload.toString()) { root ->
                parseGeminiMultimodalResponse(root)
            }
        } else {
            val url = "$trimmedBase/models/$effectiveModel:predict"
            val payload = buildJsonObject {
                putJsonArray("instances") {
                    add(buildJsonObject { put("prompt", prompt) })
                }
                putJsonObject("parameters") {
                    put("sampleCount", 1)
                }
            }
            executeImagePost(transport, url, headers, payload.toString()) { root ->
                val first = (root["predictions"] as? JsonArray)?.firstOrNull() as? JsonObject
                    ?: return@executeImagePost CloudImageResult.Failure("provider returned no predictions")
                val b64 = first.textOrNull("bytesBase64Encoded")
                    ?: return@executeImagePost CloudImageResult.Failure("provider prediction did not include bytesBase64Encoded")
                val bytes = decodeBase64Bytes(b64)
                    ?: return@executeImagePost CloudImageResult.Failure("provider returned invalid base64 image data")
                val mime = first.textOrNull("mimeType") ?: "image/png"
                CloudImageResult.Success(bytes = bytes, mimeType = mime)
            }
        }
    }

    private fun parseGeminiMultimodalResponse(root: JsonObject): CloudImageResult {
        val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return CloudImageResult.Failure("provider returned no candidates")
        val content = candidate["content"] as? JsonObject
            ?: return CloudImageResult.Failure("provider candidate had no content")
        val parts = content["parts"] as? JsonArray
            ?: return CloudImageResult.Failure("provider candidate had no parts")
        var textNote: String? = null
        for (element in parts) {
            val part = element as? JsonObject ?: continue
            part.textOrNull("text")?.let { textNote = it }
            val inline = (part["inlineData"] as? JsonObject) ?: (part["inline_data"] as? JsonObject)
            if (inline != null) {
                val b64 = inline.textOrNull("data") ?: continue
                val bytes = decodeBase64Bytes(b64)
                    ?: return CloudImageResult.Failure("provider returned invalid base64 image data")
                val mime = inline.textOrNull("mimeType")
                    ?: inline.textOrNull("mime_type")
                    ?: "image/png"
                return CloudImageResult.Success(bytes = bytes, mimeType = mime, revisedPrompt = textNote)
            }
        }
        return CloudImageResult.Failure("provider response did not include an image part")
    }

    companion object {
        const val DEFAULT_MODEL: String = "imagen-3.0-generate-002"
    }
}

private suspend fun executeImagePost(
    transport: ImageHttpTransport,
    url: String,
    headers: Map<String, String>,
    body: String,
    parser: (JsonObject) -> CloudImageResult,
): CloudImageResult {
    val response = try {
        transport.post(url, headers, body)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return CloudImageResult.Failure(e.message ?: e::class.simpleName ?: "network request failed")
    }
    if (response.status !in 200..299) {
        val snippet = response.body.replace('\n', ' ').trim().take(200)
        return CloudImageResult.Failure(
            if (snippet.isEmpty()) "HTTP ${response.status}" else "HTTP ${response.status}: $snippet",
        )
    }
    val parsed = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        ?: return CloudImageResult.Failure("provider returned non-JSON image response")
    return parser(parsed)
}

private fun mergeProfileHeaders(
    profile: ProviderNetworkProfile,
    authHeaders: Map<String, String>,
): Map<String, String> {
    val merged = LinkedHashMap<String, String>()
    profile.headersForWire().forEach { (name, value) -> merged[name] = value }
    authHeaders.forEach { (name, value) ->
        val existing = merged.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existing != null) merged.remove(existing)
        merged[name] = value
    }
    return merged
}

private fun decodeBase64Bytes(raw: String): ByteArray? =
    runCatching { Base64.getDecoder().decode(raw.trim()) }.getOrNull()?.takeIf { it.isNotEmpty() }

private fun JsonObject.textOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }
