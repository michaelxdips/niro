package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.ReasoningEffort
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.model.MessageRole
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Google Gemini adapter (`streamGenerateContent?alt=sse`).
 *
 * Wire facts owned here: `contents`/`parts`, `systemInstruction` as a top-level field,
 * `generationConfig` for sampling/max tokens/thinking, `usageMetadata` for accounting, and
 * `functionCall`/`functionResponse` for tool round trips.
 */
class GeminiProvider(
    override val id: ProviderId = ProviderId("google"),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val models: List<ModelDescriptor> = emptyList(),
    private val transport: SseTransport = OkHttpSseTransport(),
    private val discovery: JsonHttpTransport = OkHttpJsonTransport(),
) : LlmProvider {

    override fun knownModels(): List<ModelDescriptor> = models

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        // Contents parts carry images as `inline_data` base64 blobs.
        attachments = true,
        structuredOutput = true,
    )

    override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
        guardDiscovery {
            fetchModelList(
                transport = discovery,
                // One maximal page: Gemini caps pageSize at 1000, far above any catalogue the UI shows.
                url = "${versionedBase()}/models?pageSize=1000",
                headers = authHeaders(credential),
                secret = credential.secret,
                parser = ::parseGeminiModelList,
            )
        }

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
        val wire = try {
            buildRequest(request, credential)
        } catch (error: Exception) {
            emit(StreamEvent.Failed(GenerationError.BadRequest("request build failed: ${error.message}")))
            return@flow
        }
        var terminal = false
        var producedContent = false
        var inputTokens: Int? = null
        var outputTokens: Int? = null

        try {
            transport.stream(wire).collect { frame ->
                if (terminal) return@collect
                if (frame.data.trim() == "[DONE]") {
                    terminal = true
                    emit(StreamEvent.Completed(null))
                    throw StreamEnded
                }
                val root = parseJsonObject(frame.data) ?: return@collect
                if (root["error"] != null) {
                    terminal = true
                    val error = root.obj("error")
                    emit(
                        StreamEvent.Failed(
                            generationError(
                                ProviderErrorPayload(
                                    status = error?.int("code"),
                                    type = error?.str("status"),
                                    message = error?.str("message"),
                                ),
                                secret = credential.secret,
                            ),
                        ),
                    )
                    throw StreamEnded
                }
                root.obj("promptFeedback")?.str("blockReason")?.let { reason ->
                    terminal = true
                    emit(StreamEvent.Failed(GenerationError.BadRequest("blocked by safety filter: $reason")))
                    throw StreamEnded
                }

                root.obj("usageMetadata")?.let { usage ->
                    val newInput = usage.int("promptTokenCount")
                    val newOutput = usage.int("candidatesTokenCount")
                    if ((newInput != null && newInput != inputTokens) || (newOutput != null && newOutput != outputTokens)) {
                        inputTokens = newInput ?: inputTokens
                        outputTokens = newOutput ?: outputTokens
                        emit(StreamEvent.Usage(inputTokens ?: 0, outputTokens ?: 0))
                    }
                }

                val candidate = root.array("candidates")?.objects()?.firstOrNull()
                candidate?.obj("content")?.array("parts")?.objects()?.forEach { part ->
                    part.obj("functionCall")?.let { call ->
                        producedContent = true
                        val name = call.str("name").orEmpty()
                        emit(
                            StreamEvent.ToolCallRequested(
                                callId = call.str("id") ?: "call_${name.ifBlank { "tool" }}",
                                toolName = name,
                                argumentsJson = call["args"]?.toString() ?: "{}",
                                thoughtSignature = part.str("thoughtSignature") ?: call.str("thoughtSignature"),
                            ),
                        )
                        return@forEach
                    }
                    val text = part.str("text") ?: return@forEach
                    if (text.isEmpty()) return@forEach
                    producedContent = true
                    if (part.bool("thought")) emit(StreamEvent.ReasoningDelta(text))
                    else emit(StreamEvent.TextDelta(text))
                }

                candidate?.str("finishReason")?.takeIf { it.isNotEmpty() && it != "FINISH_REASON_UNSPECIFIED" }?.let { reason ->
                    terminal = true
                    emit(StreamEvent.Completed(reason))
                    throw StreamEnded
                }
            }
        } catch (_: StreamEnded) {
            // Terminal event already emitted.
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: GenerationError) {
            terminal = true
            emit(StreamEvent.Failed(redact(error, credential.secret)))
        } catch (other: Exception) {
            terminal = true
            emit(StreamEvent.Failed(GenerationError.MalformedStream(other.message ?: "stream error")))
        }

        if (!terminal) {
            emit(
                if (producedContent) StreamEvent.Failed(GenerationError.IncompleteStream("stream ended without finishReason"))
                else StreamEvent.Failed(GenerationError.EmptyResponse()),
            )
        }
    }

    /** Serialised request; exposed for the offline request-shape and wire-capture tests. */
    internal fun buildRequest(request: GenerationRequest, credential: ProviderCredential): SseRequest {
        require(request.modelId.value.modelNameWithoutPrefix().isNotBlank()) { "modelId is required" }
        request.requireWirableAttachments()
        val model = request.modelId.value.modelNameWithoutPrefix()
        val body = buildJsonObject {
            systemText(request)?.takeIf { it.isNotBlank() }?.let { system ->
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") { addJsonObject { put("text", system) } }
                }
            }
            putJsonArray("contents") { addContents(request) }
            putJsonObject("generationConfig") {
                request.temperature?.let { put("temperature", it) }
                request.maxOutputTokens?.let { put("maxOutputTokens", it) }
                if (request.thinkingEnabled) {
                    val budget = when (request.reasoningEffort) {
                        ReasoningEffort.MINIMAL -> 512
                        ReasoningEffort.LOW -> 1024
                        ReasoningEffort.MEDIUM -> 4096
                        ReasoningEffort.HIGH -> 8192
                        ReasoningEffort.MAX -> 16384
                    }
                    putJsonObject("thinkingConfig") {
                        put("includeThoughts", true)
                        put("thinkingBudget", budget)
                    }
                }
                request.responseSchema?.let { schema ->
                    put("responseMimeType", "application/json")
                    put("responseSchema", parseJsonObject(schema.schemaJson) ?: buildJsonObject { })
                }
            }
            if (request.tools.isNotEmpty() || request.webSearchEnabled) {
                putJsonArray("tools") {
                    // Gemini's server-side search is one more entry in the same tools array.
                    if (request.webSearchEnabled) addJsonObject { putJsonObject("google_search") { } }
                    if (request.tools.isNotEmpty()) {
                        addJsonObject {
                            putJsonArray("functionDeclarations") {
                                request.tools.forEach { (name, schema) ->
                                    addJsonObject {
                                        put("name", name)
                                        put("parameters", parseJsonObject(schema) ?: buildJsonObject { })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return SseRequest(
            url = endpointFor(model),
            headers = authHeaders(credential) + mapOf("content-type" to "application/json"),
            body = body.toString(),
        )
    }

    internal fun endpointFor(model: String): String =
        "${versionedBase()}/models/$model:streamGenerateContent?alt=sse"

    /** Base URL carrying exactly one API version; a caller-supplied version is never doubled. */
    internal fun versionedBase(): String {
        val raw = baseUrl.trim()
        require(raw.isNotEmpty()) { "baseUrl is required" }
        require(raw.startsWith("https://") || raw.startsWith("http://")) {
            "baseUrl must be an absolute http(s) URL: $raw"
        }
        val clean = raw.trimEnd('/')
        return if (Regex("/(v1|v1beta)(/|$)").containsMatchIn(clean)) clean else "$clean/v1beta"
    }

    private fun JsonArrayBuilder.addContents(request: GenerationRequest) {
        request.messages.filter { it.role != MessageRole.SYSTEM }.forEach { message ->
            addJsonObject {
                put("role", if (message.role == MessageRole.ASSISTANT) "model" else "user")
                putJsonArray("parts") {
                    addJsonObject {
                        put("text", message.content)
                    }
                    request.attachmentsFor(message.id).forEach { attachment ->
                        addJsonObject {
                            putJsonObject("inline_data") {
                                put("mime_type", attachment.mimeType.lowercase())
                                put("data", attachment.base64)
                            }
                        }
                    }
                }
            }
        }
        if (request.toolResults.isNotEmpty()) {
            addJsonObject {
                put("role", "model")
                putJsonArray("parts") {
                    request.toolResults.forEach { result -> addJsonObject { addFunctionCall(result) } }
                }
            }
            addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    request.toolResults.forEach { result -> addJsonObject { addFunctionResponse(result) } }
                }
            }
        }
    }

    private fun JsonObjectBuilder.addFunctionCall(result: ToolRoundResult) {
        putJsonObject("functionCall") {
            put("id", result.callId)
            put("name", result.toolName)
            put("args", parseJsonObject(result.argumentsJson) ?: buildJsonObject { })
        }
        result.thoughtSignature?.takeIf { it.isNotBlank() }?.let { put("thoughtSignature", it) }
    }

    private fun JsonObjectBuilder.addFunctionResponse(result: ToolRoundResult) {
        putJsonObject("functionResponse") {
            put("id", result.callId)
            put("name", result.toolName)
            putJsonObject("response") {
                if (result.isError) put("error", result.output) else put("result", result.output)
            }
        }
    }

    private fun systemText(request: GenerationRequest): String? {
        val parts = buildList {
            request.systemPrompt?.takeIf { it.isNotBlank() }?.let(::add)
            request.messages.filter { it.role == MessageRole.SYSTEM }.map { it.content }
                .filter { it.isNotBlank() }.forEach(::add)
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun authHeaders(credential: ProviderCredential): Map<String, String> =
        if (credential.secret.isBlank()) emptyMap() else mapOf("x-goog-api-key" to credential.secret)

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
    }
}
