package com.niro.core.presentation

import com.niro.core.contracts.StreamEvent
import com.niro.core.model.Message
import com.niro.core.model.MessageRole
import com.niro.core.model.RunState

/**
 * Pure projection from durable history plus an in-flight overlay into what the chat list renders.
 *
 * The overlay is deliberately not a message: while a Run is active the durable assistant row stays
 * empty-or-partial and the overlay supplies the live text. On finalization the overlay is written
 * through, so durable content can never be silently replaced by stale streaming text.
 */
data class ChatRenderState(
    val messages: List<RenderedMessage>,
    val streaming: StreamingOverlay?,
)

data class RenderedMessage(
    val id: String,
    val role: MessageRole,
    val text: String,
    val thinking: String?,
    val isFinalized: Boolean,
)

data class StreamingOverlay(
    val runId: String,
    val messageId: String,
    val text: String,
    val thinking: String?,
    val state: RunState,
    /**
     * Calls the Run is paused on while [state] is [RunState.WAITING_FOR_TOOL]. Empty otherwise, so a
     * caller can tell "nothing requested" from "waiting, but the call list was never published".
     */
    val pendingToolCalls: List<StreamEvent.ToolCallRequested> = emptyList(),
)

fun projectChat(messages: List<Message>, overlay: StreamingOverlay?): ChatRenderState {
    val rendered = messages.map { message ->
        RenderedMessage(
            id = message.id.value,
            role = message.role,
            text = message.content,
            thinking = message.reasoning,
            isFinalized = message.finalizedAtEpochMs != null,
        )
    }
    return ChatRenderState(messages = rendered, streaming = overlay)
}

/**
 * Approximate context accounting. Deliberately a cheap estimator: the UI shows a budget, and the
 * exact tokenizer lives per provider. Characters/4 is the documented approximation, not a promise.
 */
fun estimateTokens(text: String): Int = (text.length + 3) / 4

fun contextUsage(messages: List<Message>, systemPrompt: String?, contextWindowTokens: Int): ContextUsage {
    val systemTokens = systemPrompt?.let(::estimateTokens) ?: 0
    val messageTokens = messages.sumOf { message ->
        estimateTokens(message.content) + (message.reasoning?.let { estimateTokens(it) } ?: 0)
    }
    val used = systemTokens + messageTokens
    return ContextUsage(
        usedTokens = used,
        contextWindowTokens = contextWindowTokens,
        fraction = if (contextWindowTokens <= 0) 0.0 else used.toDouble() / contextWindowTokens,
    )
}

data class ContextUsage(val usedTokens: Int, val contextWindowTokens: Int, val fraction: Double) {
    /** Compaction is proposed once the conversation crosses 80% of the window. */
    val shouldCompact: Boolean get() = fraction >= 0.8
}
