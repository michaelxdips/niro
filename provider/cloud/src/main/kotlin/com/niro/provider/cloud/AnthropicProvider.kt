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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Anthropic Messages API adapter.
 *
 * Wire facts owned here: `x-api-key` + `anthropic-version`, system prompt as a top-level field,
 * `max_tokens` is mandatory, messages are content-block arrays, and streaming uses the named events
 * `message_start` / `content_block_delta` / `message_delta` / `message_stop`.
 */
class AnthropicProvider(
    override val id: ProviderId = ProviderId("anthropic"),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val models: List<ModelDescriptor> = emptyList(),
    private val transport: SseTransport = OkHttpSseTransport(),
    private val discovery: JsonHttpTransport = OkHttpJsonTransport(),
) : LlmProvider {

    override fun knownModels(): List<ModelDescriptor> = models

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        // Messages carries images as a base64 `image` content block.
        attachments = true,
    )

    override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
        guardDiscovery {
            fetchModelList(
                transport = discovery,
                url = "${apiBase()}/models?limit=1000",
                headers = authHeaders(credential) + mapOf("anthropic-version" to ANTHROPIC_VERSION),
                secret = credential.secret,
                parser = ::parseAnthropicModelList,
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
        var stopReason: String? = null
        var inputTokens: Int? = null
        var usageEmitted = false
        val toolBlocks = mutableMapOf<Int, ToolBlock>()

        try {
            transport.stream(wire).collect { frame ->
                if (terminal) return@collect
                val root = parseJsonObject(frame.data) ?: return@collect
                val type = frame.event ?: root.str("type")
                when (type) {
                    "error" -> {
                        terminal = true
                        emit(StreamEvent.Failed(errorPayload(root.obj("error"), root, credential)))
                        throw StreamEnded
                    }
                    "message_start" -> {
                        inputTokens = root.obj("message")?.obj("usage")?.int("input_tokens")
                    }
                    "content_block_start" -> {
                        val index = root.int("index") ?: 0
                        val block = root.obj("content_block") ?: return@collect
                        if (block.str("type") == "tool_use") {
                            toolBlocks[index] = ToolBlock(
                                id = block.str("id") ?: "toolu_$index",
                                name = block.str("name").orEmpty(),
                                arguments = StringBuilder(
                                    block["input"]?.takeIf { it.toString() != "null" }?.toString().orEmpty(),
                                ),
                            )
                        }
                        block.str("text")?.takeIf { it.isNotEmpty() }?.let {
                            producedContent = true
                            emit(StreamEvent.TextDelta(it))
                        }
                    }
                    "content_block_delta" -> {
                        val index = root.int("index") ?: 0
                        val delta = root.obj("delta") ?: return@collect
                        when (delta.str("type")) {
                            "text_delta" -> delta.str("text")?.takeIf { it.isNotEmpty() }?.let {
                                producedContent = true
                                emit(StreamEvent.TextDelta(it))
                            }
                            "thinking_delta" -> delta.str("thinking")?.takeIf { it.isNotEmpty() }?.let {
                                producedContent = true
                                emit(StreamEvent.ReasoningDelta(it))
                            }
                            "signature_delta" -> delta.str("signature")?.takeIf { it.isNotEmpty() }?.let {
                                emit(StreamEvent.ReasoningSignature(it))
                            }
                            "input_json_delta" -> toolBlocks[index]?.arguments?.append(delta.str("partial_json").orEmpty())
                            else -> delta.str("text")?.takeIf { it.isNotEmpty() }?.let {
                                producedContent = true
                                emit(StreamEvent.TextDelta(it))
                            }
                        }
                    }
                    "content_block_stop" -> {
                        val index = root.int("index") ?: 0
                        toolBlocks.remove(index)?.let { block ->
                            producedContent = true
                            emit(
                                StreamEvent.ToolCallRequested(
                                    callId = block.id,
                                    toolName = block.name,
                                    argumentsJson = block.arguments.toString().ifBlank { "{}" },
                                ),
                            )
                        }
                    }
                    "message_delta" -> {
                        stopReason = root.obj("delta")?.str("stop_reason") ?: stopReason
                        val usage = root.obj("usage")
                        val out = usage?.int("output_tokens")
                        val input = usage?.int("input_tokens") ?: inputTokens
                        if (!usageEmitted && (input != null || out != null)) {
                            usageEmitted = true
                            emit(StreamEvent.Usage(input ?: 0, out ?: 0))
                        }
                    }
                    "message_stop" -> {
                        terminal = true
                        emit(StreamEvent.Completed(stopReason))
                        throw StreamEnded
                    }
                }
            }
        } catch (_: StreamEnded) {
            // Terminal event already emitted; transport/socket is closed by cancellation.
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
                when {
                    !producedContent -> StreamEvent.Failed(GenerationError.EmptyResponse())
                    else -> StreamEvent.Failed(GenerationError.IncompleteStream("stream ended before message_stop"))
                },
            )
        }
    }

    /** Serialised request; exposed for the offline request-shape and wire-capture tests. */
    internal fun buildRequest(request: GenerationRequest, credential: ProviderCredential): SseRequest {
        require(request.modelId.value.isNotBlank()) { "modelId is required" }
        request.requireWirableAttachments()
        val maxTokens = effectiveMaxTokens(request)
        val thinking = request.thinkingEnabled
        val body = buildJsonObject {
            put("model", request.modelId.value)
            put("max_tokens", maxTokens)
            put("stream", true)
            systemText(request)?.takeIf { it.isNotBlank() }?.let { put("system", it) }
            // Anthropic rejects temperature when extended thinking is enabled.
            if (!thinking) request.temperature?.let { put("temperature", it) }
            if (thinking) {
                val targetBudget = when (request.reasoningEffort) {
                    ReasoningEffort.MINIMAL -> 1024
                    ReasoningEffort.LOW -> 2048
                    ReasoningEffort.MEDIUM -> 4096
                    ReasoningEffort.HIGH -> 8192
                    ReasoningEffort.MAX -> 16384
                }
                putJsonObject("thinking") {
                    put("type", "enabled")
                    put("budget_tokens", targetBudget.coerceAtLeast(1024).coerceAtMost(maxTokens - 1))
                }
            }
            putJsonArray("messages") { addAnthropicMessages(request) }
            if (request.tools.isNotEmpty() || request.webSearchEnabled) {
                putJsonArray("tools") {
                    // Server tool, not a client function: Anthropic runs the search itself.
                    if (request.webSearchEnabled) {
                        addJsonObject {
                            put("type", WEB_SEARCH_TOOL_TYPE)
                            put("name", "web_search")
                            put("max_uses", WEB_SEARCH_MAX_USES)
                        }
                    }
                    request.tools.forEach { (name, schema) ->
                        addJsonObject {
                            put("name", name)
                            put("input_schema", parseJsonOrObject(schema))
                        }
                    }
                }
            }
        }
        return SseRequest(
            url = "${apiBase()}/messages",
            headers = authHeaders(credential) + mapOf(
                "anthropic-version" to ANTHROPIC_VERSION,
                "content-type" to "application/json",
            ),
            body = body.toString(),
        )
    }

    private fun apiBase(): String {
        val trimmed = baseUrl.trim()
        require(trimmed.isNotEmpty()) { "baseUrl is required" }
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "baseUrl must be an absolute http(s) URL: $trimmed"
        }
        return trimmed.trimEnd('/')
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.addAnthropicMessages(request: GenerationRequest) {
        val ordered = request.messages.filter { it.role != MessageRole.SYSTEM }
        for (message in ordered) {
            // A bare TOOL message is projected as user: tool_result blocks need a tool_use_id.
            val role = if (message.role == MessageRole.ASSISTANT) "assistant" else "user"
            addJsonObject {
                put("role", role)
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "text")
                        put("text", message.content)
                    }
                    request.attachmentsFor(message.id).forEach { attachment ->
                        addJsonObject {
                            put("type", "image")
                            putJsonObject("source") {
                                put("type", "base64")
                                put("media_type", attachment.mimeType.lowercase())
                                put("data", attachment.base64)
                            }
                        }
                    }
                }
            }
        }
        if (request.toolResults.isNotEmpty()) {
            addJsonObject {
                put("role", "assistant")
                putJsonArray("content") {
                    val signature = request.reasoningSignature
                    val reasoningText = request.assistantReasoning
                    if (!signature.isNullOrBlank() && !reasoningText.isNullOrEmpty()) {
                        addJsonObject {
                            put("type", "thinking")
                            put("thinking", reasoningText)
                            put("signature", signature)
                        }
                    }
                    request.toolResults.forEach { result ->
                        addJsonObject {
                            put("type", "tool_use")
                            put("id", result.callId)
                            put("name", result.toolName)
                            put("input", parseJsonOrObject(result.argumentsJson))
                        }
                    }
                }
            }
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    request.toolResults.forEach { result -> addJsonObject { addToolResult(result) } }
                }
            }
        }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.addToolResult(result: ToolRoundResult) {
        put("type", "tool_result")
        put("tool_use_id", result.callId)
        put("content", result.output)
        if (result.isError) put("is_error", true)
    }

    private fun systemText(request: GenerationRequest): String? {
        val parts = buildList {
            request.systemPrompt?.takeIf { it.isNotBlank() }?.let(::add)
            request.messages.filter { it.role == MessageRole.SYSTEM }
                .map { it.content }
                .filter { it.isNotBlank() }
                .forEach(::add)
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun effectiveMaxTokens(request: GenerationRequest): Int {
        val requested = request.maxOutputTokens ?: DEFAULT_MAX_TOKENS
        return if (request.thinkingEnabled) requested.coerceAtLeast(2048) else requested
    }

    private fun authHeaders(credential: ProviderCredential): Map<String, String> =
        if (credential.secret.isBlank()) emptyMap() else mapOf("x-api-key" to credential.secret)

    private fun errorPayload(error: JsonObject?, root: JsonObject, credential: ProviderCredential): GenerationError {
        val source = error ?: root
        return generationError(
            ProviderErrorPayload(
                status = source.int("status"),
                type = source.str("type"),
                message = source.str("message"),
                code = source.str("code"),
            ),
            secret = credential.secret,
        )
    }

    private fun parseJsonOrObject(raw: String): JsonObject =
        parseJsonObject(raw) ?: buildJsonObject { }

    private data class ToolBlock(val id: String, val name: String, val arguments: StringBuilder)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.anthropic.com/v1"
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val DEFAULT_MAX_TOKENS = 8192

        /** Versioned server-tool id; a dated id is what the Messages API expects. */
        const val WEB_SEARCH_TOOL_TYPE = "web_search_20250305"
        const val WEB_SEARCH_MAX_USES = 5
    }
}
