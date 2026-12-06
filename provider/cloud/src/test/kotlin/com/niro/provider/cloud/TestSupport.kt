package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal class RecordingTransport(
    private val frames: List<SseFrame> = emptyList(),
    private val failure: GenerationError? = null,
) : SseTransport {
    var lastRequest: SseRequest? = null

    override fun stream(request: SseRequest): Flow<SseFrame> {
        lastRequest = request
        return flow {
            failure?.let { throw it }
            frames.forEach { emit(it) }
        }
    }
}

/** Feeds hand-written SSE text through the same accumulator the real transport uses. */
internal fun sseFrames(vararg chunks: String): List<SseFrame> {
    val accumulator = SseEventAccumulator()
    val frames = mutableListOf<SseFrame>()
    chunks.forEach { frames += accumulator.feed(it) }
    frames += accumulator.finish()
    return frames
}

internal fun request(
    model: String = "test-model",
    messages: List<Message> = listOf(userMessage("hi")),
    systemPrompt: String? = "be brief",
    temperature: Double? = null,
    maxOutputTokens: Int? = null,
    tools: Map<String, String> = emptyMap(),
    thinking: Boolean = false,
    toolResults: List<com.niro.core.contracts.ToolRoundResult> = emptyList(),
    attachments: List<com.niro.core.contracts.GenerationAttachment> = emptyList(),
    webSearch: Boolean = false,
): GenerationRequest = GenerationRequest(
    modelId = ModelId(model),
    messages = messages,
    systemPrompt = systemPrompt,
    temperature = temperature,
    maxOutputTokens = maxOutputTokens,
    tools = tools,
    thinkingEnabled = thinking,
    toolResults = toolResults,
    attachments = attachments,
    webSearchEnabled = webSearch,
)

internal fun imageAttachment(
    base64: String = "aGVsbG8=",
    mimeType: String = "image/png",
    messageId: String = "u1",
    token: String = "sha-1",
) = com.niro.core.contracts.GenerationAttachment(
    messageId = MessageId(messageId),
    token = token,
    mimeType = mimeType,
    base64 = base64,
)

internal fun userMessage(text: String, id: String = "u1") = Message(
    id = MessageId(id),
    conversationId = ConversationId("c1"),
    parentMessageId = null,
    branchId = com.niro.core.model.BranchId("b1"),
    role = MessageRole.USER,
    content = text,
    createdAtEpochMs = 1L,
)

internal fun assistantMessage(text: String, id: String = "a1") = Message(
    id = MessageId(id),
    conversationId = ConversationId("c1"),
    parentMessageId = MessageId("u1"),
    branchId = com.niro.core.model.BranchId("b1"),
    role = MessageRole.ASSISTANT,
    content = text,
    createdAtEpochMs = 2L,
)

internal fun jsonBody(request: SseRequest): JsonObject =
    Json.parseToJsonElement(request.body).jsonObject

internal fun toolMessage(text: String, id: String = "t1") = Message(
    id = MessageId(id),
    conversationId = ConversationId("c1"),
    parentMessageId = MessageId("a1"),
    branchId = com.niro.core.model.BranchId("b1"),
    role = MessageRole.TOOL,
    content = text,
    createdAtEpochMs = 3L,
)
