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
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * OpenAI Responses API adapter (`POST /responses`).
 *
 * Wire facts owned here: `input` item array, `max_output_tokens`, `instructions` for the system
 * prompt, flat function tools, and the `response.*` SSE event family.
 */
class OpenAiResponsesProvider(
    override val id: ProviderId = ProviderId("openai-responses"),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val models: List<ModelDescriptor> = emptyList(),
    private val transport: SseTransport = OkHttpSseTransport(),
    private val discovery: JsonHttpTransport = OkHttpJsonTransport(),
) : LlmProvider {

    override fun knownModels(): List<ModelDescriptor> = models

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        // Responses input items carry images as `input_image` with a data URL.
        attachments = true,
        structuredOutput = true,
    )

    override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> =
        guardDiscovery {
            fetchModelList(
                transport = discovery,
                url = "${apiBase()}/models",
                headers = authHeaders(credential),
                secret = credential.secret,
                parser = { parseOpenAiModelList(it, protocol = "responses") },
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
        val calls = mutableMapOf<String, PendingCall>()

        try {
            transport.stream(wire).collect { frame ->
                if (terminal) return@collect
                if (frame.data.trim() == "[DONE]") {
                    terminal = true
                    emit(StreamEvent.Completed(stopReason))
                    throw StreamEnded
                }
                val root = parseJsonObject(frame.data) ?: return@collect
                val type = root.str("type") ?: frame.event
                when (type) {
                    "response.output_text.delta" -> root.str("delta")?.takeIf { it.isNotEmpty() }?.let {
                        producedContent = true
                        emit(StreamEvent.TextDelta(it))
                    }
                    "response.reasoning_text.delta",
                    "response.reasoning_summary_text.delta",
                    -> root.str("delta")?.takeIf { it.isNotEmpty() }?.let {
                        producedContent = true
                        emit(StreamEvent.ReasoningDelta(it))
                    }
                    "response.output_item.added" -> {
                        val item = root.obj("item") ?: return@collect
                        if (item.str("type") == "function_call") {
                            val itemId = item.str("id") ?: item.str("call_id") ?: "call_${calls.size}"
                            calls[itemId] = PendingCall(
                                callId = item.str("call_id") ?: itemId,
                                name = item.str("name").orEmpty(),
                                arguments = StringBuilder(item.str("arguments").orEmpty()),
                                emitted = false,
                            )
                        }
                    }
                    "response.function_call_arguments.delta" -> {
                        val itemId = root.str("item_id") ?: return@collect
                        calls[itemId]?.arguments?.append(root.str("delta").orEmpty())
                    }
                    "response.function_call_arguments.done" -> {
                        val itemId = root.str("item_id") ?: return@collect
                        calls[itemId]?.let { call ->
                            root.str("arguments")?.takeIf { it.isNotEmpty() }?.let {
                                call.arguments = StringBuilder(it)
                            }
                            emitCall(call)
                            producedContent = true
                        }
                    }
                    "response.output_item.done" -> {
                        val item = root.obj("item") ?: return@collect
                        if (item.str("type") == "function_call") {
                            val itemId = item.str("id") ?: root.str("item_id") ?: return@collect
                            calls[itemId]?.let { call ->
                                item.str("arguments")?.takeIf { it.isNotEmpty() }?.let {
                                    call.arguments = StringBuilder(it)
                                }
                                emitCall(call)
                                producedContent = true
                            }
                        }
                    }
                    "response.completed" -> {
                        val response = root.obj("response")
                        // Some servers only expose completed function calls on the final object.
                        val output = response?.array("output")?.objects().orEmpty()
                        for (item in output) {
                            if (item.str("type") != "function_call") continue
                            val itemId = item.str("id") ?: item.str("call_id") ?: "call_${calls.size}"
                            val call = calls.getOrPut(itemId) {
                                PendingCall(
                                    callId = item.str("call_id") ?: itemId,
                                    name = item.str("name").orEmpty(),
                                    arguments = StringBuilder(item.str("arguments").orEmpty()),
                                    emitted = false,
                                )
                            }
                            item.str("arguments")?.takeIf { it.isNotEmpty() }?.let {
                                call.arguments = StringBuilder(it)
                            }
                            emitCall(call)
                            producedContent = true
                        }
                        val usage = response?.obj("usage")
                        if (usage != null) {
                            emit(StreamEvent.Usage(usage.int("input_tokens") ?: 0, usage.int("output_tokens") ?: 0))
                        }
                        // Responses reports completion as `status`; `stop_reason` is only present
                        // on servers that emulate the chat-completions vocabulary.
                        stopReason = response?.str("stop_reason") ?: response?.str("status")
                        terminal = true
                        emit(StreamEvent.Completed(stopReason))
                        throw StreamEnded
                    }
                    "response.incomplete" -> {
                        val response = root.obj("response")
                        val reason = response?.obj("incomplete_details")?.str("reason") ?: "incomplete"
                        terminal = true
                        emit(StreamEvent.Failed(GenerationError.IncompleteStream("response incomplete: $reason")))
                        throw StreamEnded
                    }
                    "response.failed", "error" -> {
                        terminal = true
                        val error = root.obj("error")
                            ?: root.obj("response")?.obj("error")
                            ?: root.obj("response")
                        emit(
                            StreamEvent.Failed(
                                generationError(
                                    ProviderErrorPayload(
                                        status = error?.int("status"),
                                        type = error?.str("type"),
                                        message = error?.str("message"),
                                        code = error?.str("code"),
                                    ),
                                    secret = credential.secret,
                                ),
                            ),
                        )
                        throw StreamEnded
                    }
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
                if (producedContent) StreamEvent.Failed(GenerationError.IncompleteStream("stream ended before response.completed"))
                else StreamEvent.Failed(GenerationError.EmptyResponse()),
            )
        }
    }

    /** Emits a completed function call once, even when both `.done` and `output_item.done` arrive. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<StreamEvent>.emitCall(call: PendingCall) {
        if (call.emitted) return
        call.emitted = true
        emit(
            StreamEvent.ToolCallRequested(
                callId = call.callId,
                toolName = call.name,
                argumentsJson = call.arguments.toString().ifBlank { "{}" },
            ),
        )
    }

    /** Serialised request; exposed for the offline request-shape and wire-capture tests. */
    internal fun buildRequest(request: GenerationRequest, credential: ProviderCredential): SseRequest {
        require(request.modelId.value.isNotBlank()) { "modelId is required" }
        request.requireWirableAttachments()
        val body = buildJsonObject {
            put("model", request.modelId.value)
            put("stream", true)
            systemText(request)?.takeIf { it.isNotBlank() }?.let { put("instructions", it) }
            request.temperature?.let { put("temperature", it) }
            request.maxOutputTokens?.let { put("max_output_tokens", it) }
            if (request.thinkingEnabled) {
                putJsonObject("reasoning") {
                    val effort = when (request.reasoningEffort) {
                        ReasoningEffort.MINIMAL, ReasoningEffort.LOW -> "low"
                        ReasoningEffort.MEDIUM -> "medium"
                        ReasoningEffort.HIGH, ReasoningEffort.MAX -> "high"
                    }
                    put("effort", effort)
                    put("summary", "auto")
                }
            }
            putJsonArray("input") { addInputItems(request) }
            request.responseSchema?.let { schema ->
                putJsonObject("text") {
                    putJsonObject("format") {
                        put("type", "json_schema")
                        put("name", schema.name)
                        put("strict", schema.strict)
                        put("schema", parseJsonObject(schema.schemaJson) ?: buildJsonObject { })
                    }
                }
            }
            if (request.tools.isNotEmpty() || request.webSearchEnabled) {
                putJsonArray("tools") {
                    // Responses tools are flat entries, so the hosted tool sits beside function tools.
                    if (request.webSearchEnabled) addJsonObject { put("type", "web_search") }
                    if (request.tools.isNotEmpty()) {
                        request.tools.forEach { (name, schema) ->
                            addJsonObject {
                                put("type", "function")
                                put("name", name)
                                put("parameters", parseJsonObject(schema) ?: buildJsonObject { })
                            }
                        }
                    }
                }
            }
        }
        return SseRequest(
            url = "${apiBase()}/responses",
            headers = authHeaders(credential) + mapOf("content-type" to "application/json"),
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

    private fun JsonArrayBuilder.addInputItems(request: GenerationRequest) {
        request.messages.filter { it.role != MessageRole.SYSTEM }.forEach { message ->
            val attached = request.attachmentsFor(message.id)
            addJsonObject {
                put("role", if (message.role == MessageRole.ASSISTANT) "assistant" else "user")
                if (attached.isEmpty()) {
                    put("content", message.content)
                } else {
                    putJsonArray("content") {
                        if (message.content.isNotBlank()) {
                            addJsonObject {
                                put("type", "input_text")
                                put("text", message.content)
                            }
                        }
                        attached.forEach { attachment ->
                            addJsonObject {
                                put("type", "input_image")
                                put("image_url", attachment.dataUrl())
                            }
                        }
                    }
                }
            }
        }
        request.toolResults.forEach { result -> addJsonObject { addFunctionCall(result) } }
        request.toolResults.forEach { result -> addJsonObject { addFunctionCallOutput(result) } }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.addFunctionCall(result: ToolRoundResult) {
        put("type", "function_call")
        put("call_id", result.callId)
        put("name", result.toolName)
        put("arguments", result.argumentsJson)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.addFunctionCallOutput(result: ToolRoundResult) {
        put("type", "function_call_output")
        put("call_id", result.callId)
        put("output", result.output)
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
        if (credential.secret.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${credential.secret}")

    private data class PendingCall(
        val callId: String,
        val name: String,
        var arguments: StringBuilder,
        var emitted: Boolean,
    )

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    }
}
