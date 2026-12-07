package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCapabilities
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.ReasoningEffort
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.Message
import com.niro.core.model.MessageRole
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient

/**
 * How a protocol exposes the thinking toggle on the wire.
 *
 * Chat-completions itself has no single answer: OpenAI reasoning models use `reasoning_effort`,
 * OpenRouter uses `reasoning.effort`, Qwen/DashScope compatible mode uses `enable_thinking`, and
 * DeepSeek's reasoner has no toggle at all. Implementing one style for every endpoint was a silent
 * lie, so the style is explicit per provider instance.
 */
enum class ReasoningStyle {
    /** OpenAI reasoning models (`reasoning_effort`). */
    OPENAI_EFFORT,

    /** OpenRouter (`reasoning: {effort}`). */
    OPENROUTER,

    /** Qwen / DashScope OpenAI-compatible mode (`enable_thinking`). */
    QWEN_ENABLE_THINKING,

    /** DeepSeek Chat/Reasoner (`reasoning_content` replay inside active tool rounds, no effort toggle). */
    DEEPSEEK,

    /** MiniMax OpenAI-compatible mode (`<think>` + `reasoning_content` replay inside active tool rounds). */
    MINIMAX,

    /** Endpoint exposes no thinking toggle; [ProviderCapabilities.thinking] reports unsupported. */
    NONE,
}

/**
 * OpenAI-compatible chat-completions adapter. Works for OpenAI itself, custom self-hosted gateways
 * and any endpoint that speaks the same shape; provider-specific quirks are confined to
 * [authHeaders], [reasoningStyle] and the reasoning-field mapping in the shared parser.
 */
class OpenAiCompatibleProvider(
    override val id: ProviderId,
    private val baseUrl: String,
    private val models: List<ModelDescriptor> = emptyList(),
    private val client: OkHttpClient = defaultHttpClient(),
    private val transport: SseTransport = OkHttpSseTransport(client),
    private val reasoningStyle: ReasoningStyle = ReasoningStyle.OPENAI_EFFORT,
    private val discovery: JsonHttpTransport = OkHttpJsonTransport(client),
) : LlmProvider {

    override fun knownModels(): List<ModelDescriptor> = models

    override fun capabilities(): ProviderCapabilities =
        ProviderCapabilities(
            thinking = reasoningStyle != ReasoningStyle.NONE && reasoningStyle != ReasoningStyle.DEEPSEEK,
            // Chat completions carries images as `image_url` data URLs; see [addChatMessage].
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
                parser = { parseOpenAiModelList(it) },
            )
        }

    override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
        val wire = try {
            buildRequest(request, credential)
        } catch (error: Exception) {
            emit(StreamEvent.Failed(GenerationError.BadRequest("request build failed: ${error.message}")))
            return@flow
        }
        val calls = mutableMapOf<Int, PendingToolCall>()
        // Text-level fallbacks for open-weight models and gateways that cannot send native tool
        // calls. Without the tags they forward the stream unchanged.
        val thinking = StreamingThinkTagParser()
        val textCalls = if (request.tools.isEmpty()) null else ToolCallTextParser()
        var terminal = false
        var producedAny = false

        suspend fun emitVisible(text: String) {
            if (text.isEmpty()) return
            val visible = textCalls?.accept(text) ?: text
            if (visible.isEmpty()) return
            producedAny = true
            emit(StreamEvent.TextDelta(visible))
        }

        suspend fun emitThinking(emitted: StreamingThinkTagParser.Emitted) {
            if (emitted.reasoning.isNotEmpty()) {
                producedAny = true
                emit(StreamEvent.ReasoningDelta(emitted.reasoning))
            }
            emitVisible(emitted.text)
        }

        suspend fun flushToolCalls() {
            calls.toSortedMap().values.forEach { call ->
                producedAny = true
                emit(
                    StreamEvent.ToolCallRequested(
                        callId = call.id ?: "call_${call.index}",
                        toolName = call.name.orEmpty(),
                        argumentsJson = call.arguments.toString().ifBlank { "{}" },
                    ),
                )
            }
            calls.clear()
        }

        suspend fun finish(reason: String?, isDone: Boolean) {
            // Flush text fallbacks before deciding what the round produced: a model that wrote its
            // call in text has nothing in the native accumulator but must still be a tool round.
            emitThinking(thinking.finish())
            val tail = textCalls?.finish().orEmpty()
            if (tail.isNotEmpty()) {
                producedAny = true
                emit(StreamEvent.TextDelta(tail))
            }
            val hadNativeCalls = calls.isNotEmpty()
            flushToolCalls()
            if (!hadNativeCalls && textCalls != null) {
                textCalls.toolCalls().forEachIndexed { index, call ->
                    producedAny = true
                    emit(
                        StreamEvent.ToolCallRequested(
                            callId = "text_call_${index + 1}",
                            toolName = call.name,
                            argumentsJson = call.argumentsJson,
                        ),
                    )
                }
            }
            terminal = true
            if (!producedAny) {
                emit(StreamEvent.Failed(GenerationError.EmptyResponse()))
            } else {
                emit(StreamEvent.Completed(reason ?: if (isDone) "done" else null))
            }
            throw StreamEnded
        }

        try {
            transport.stream(wire).collect { frame ->
                if (terminal) return@collect
                val chunk = parseChatChunk(frame.data) ?: return@collect
                if (chunk.error != null) {
                    terminal = true
                    emit(StreamEvent.Failed(generationError(chunk.error, secret = credential.secret)))
                    throw StreamEnded
                }
                if (chunk.done) finish(reason = null, isDone = true)
                if (chunk.inputTokens != null || chunk.outputTokens != null) {
                    emit(StreamEvent.Usage(chunk.inputTokens ?: 0, chunk.outputTokens ?: 0))
                }
                chunk.reasoningDelta?.takeIf { it.isNotEmpty() }?.let {
                    producedAny = true
                    emit(StreamEvent.ReasoningDelta(it))
                }
                chunk.textDelta?.takeIf { it.isNotEmpty() }?.let {
                    emitThinking(thinking.accept(it))
                }
                val fragments = if (chunk.toolCalls.isNotEmpty()) chunk.toolCalls else listOfNotNull(chunk.toolCall)
                fragments.forEach { fragment ->
                    val call = calls.getOrPut(fragment.index) { PendingToolCall(fragment.index) }
                    fragment.id?.let { call.id = it }
                    fragment.name?.let { call.name = it }
                    fragment.argumentsFragment?.let { call.arguments.append(it) }
                }
                val finishReason = chunk.finishReason
                if (finishReason != null && finishReason != "null") finish(finishReason, isDone = false)
            }
        } catch (_: StreamEnded) {
            // Terminal event already emitted; the transport is cancelled by the thrown signal.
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
                if (producedAny || calls.isNotEmpty()) {
                    StreamEvent.Failed(GenerationError.IncompleteStream("stream ended without finish_reason or [DONE]"))
                } else {
                    StreamEvent.Failed(GenerationError.EmptyResponse())
                },
            )
        }
    }

    /** Serialised request; exposed for the offline request-shape and wire-capture tests. */
    internal fun buildRequest(request: GenerationRequest, credential: ProviderCredential): SseRequest {
        require(request.modelId.value.isNotBlank()) { "modelId is required" }
        request.requireWirableAttachments()
        val json = buildJsonObject {
            put("model", request.modelId.value)
            put("stream", true)
            put("stream_options", buildJsonObject { put("include_usage", true) })
            request.temperature?.let { put("temperature", it) }
            request.maxOutputTokens?.let { put("max_tokens", it) }
            if (request.thinkingEnabled) when (reasoningStyle) {
                ReasoningStyle.OPENAI_EFFORT -> put("reasoning_effort", openaiEffort(request.reasoningEffort))
                ReasoningStyle.OPENROUTER -> putJsonObject("reasoning") { put("effort", request.reasoningEffort.wireId) }
                ReasoningStyle.QWEN_ENABLE_THINKING -> put("enable_thinking", true)
                ReasoningStyle.DEEPSEEK, ReasoningStyle.MINIMAX, ReasoningStyle.NONE -> Unit
            }
            request.responseSchema?.let { schema ->
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", schema.name)
                        put("strict", schema.strict)
                        put("schema", Json.parseToJsonElement(schema.schemaJson))
                    }
                }
            }
            putJsonArray("messages") {
                request.systemPrompt?.let { prompt ->
                    add(buildJsonObject { put("role", "system"); put("content", prompt) })
                }
                request.messages.forEach { message -> addChatMessage(request, message) }
                if (request.toolResults.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("role", "assistant")
                            put("content", kotlinx.serialization.json.JsonNull)
                            if (reasoningStyle == ReasoningStyle.DEEPSEEK ||
                                reasoningStyle == ReasoningStyle.MINIMAX ||
                                (request.thinkingEnabled && !request.assistantReasoning.isNullOrEmpty())
                            ) {
                                put("reasoning_content", request.assistantReasoning.orEmpty())
                            }
                            putJsonArray("tool_calls") {
                                request.toolResults.forEach { result ->
                                    addJsonObject {
                                        put("id", result.callId)
                                        put("type", "function")
                                        putJsonObject("function") {
                                            put("name", result.toolName)
                                            put("arguments", result.argumentsJson)
                                        }
                                    }
                                }
                            }
                        },
                    )
                    request.toolResults.forEach { result ->
                        add(
                            buildJsonObject {
                                put("role", "tool")
                                put("tool_call_id", result.callId)
                                put("content", result.output)
                            },
                        )
                    }
                }
            }
            // Chat Completions has no server-side web search tool, so request.webSearchEnabled has
            // nothing to become here; the call site keeps using the `web_search` function tool.
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { (name, schema) ->
                        add(
                            buildJsonObject {
                                put("type", "function")
                                putJsonObject("function") {
                                    put("name", name)
                                    put("parameters", Json.parseToJsonElement(schema))
                                }
                            },
                        )
                    }
                }
            }
        }
        return SseRequest(
            url = "${apiBase()}/chat/completions",
            headers = authHeaders(credential) + mapOf("content-type" to "application/json"),
            body = json.toString(),
        )
    }

    /** Absolute base URL or a build failure: a relative URL would silently hit the wrong host. */
    private fun apiBase(): String {
        val trimmed = baseUrl.trim()
        require(trimmed.isNotEmpty()) { "baseUrl is required" }
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "baseUrl must be an absolute http(s) URL: $trimmed"
        }
        return trimmed.trimEnd('/')
    }

    /**
     * A message is a plain string until it carries an image; then it becomes the multimodal content
     * array, text first and one `image_url` data URL per attachment.
     */
    private fun JsonArrayBuilder.addChatMessage(request: GenerationRequest, message: Message) {
        val attached = request.attachmentsFor(message.id)
        addJsonObject {
            put("role", wireRole(message.role))
            if (attached.isEmpty()) {
                put("content", message.content)
            } else {
                putJsonArray("content") {
                    if (message.content.isNotBlank()) {
                        addJsonObject {
                            put("type", "text")
                            put("text", message.content)
                        }
                    }
                    attached.forEach { attachment ->
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") { put("url", attachment.dataUrl()) }
                        }
                    }
                }
            }
        }
    }

    private fun wireRole(role: MessageRole): String = when (role) {
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.USER -> "user"
        // The chat `tool` role requires a tool_call_id, which a bare message cannot supply. The
        // supported continuation path is `toolResults`; projecting a stray TOOL message as user
        // text keeps its content instead of producing an invalid request.
        MessageRole.TOOL -> "user"
        MessageRole.SYSTEM -> "system"
    }

    private fun openaiEffort(effort: ReasoningEffort): String = when (effort) {
        ReasoningEffort.MINIMAL, ReasoningEffort.LOW -> "low"
        ReasoningEffort.MEDIUM -> "medium"
        ReasoningEffort.HIGH, ReasoningEffort.MAX -> "high"
    }

    private fun authHeaders(credential: ProviderCredential): Map<String, String> =
        if (credential.secret.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${credential.secret}")

    private data class PendingToolCall(
        val index: Int,
        var id: String? = null,
        var name: String? = null,
        val arguments: StringBuilder = StringBuilder(),
    )

    companion object {
        /** Kept for callers built against the original adapter API. */
        fun defaultClient(): OkHttpClient = defaultHttpClient()
    }
}
