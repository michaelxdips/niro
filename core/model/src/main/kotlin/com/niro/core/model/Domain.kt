package com.niro.core.model

import kotlinx.serialization.Serializable

/** Stable identifiers. Value classes keep call sites from mixing them up. */
@Serializable
@JvmInline
value class ConversationId(val value: String)

@Serializable
@JvmInline
value class MessageId(val value: String)

/** Identity of one accepted generation attempt. Never reused. */
@Serializable
@JvmInline
value class RunId(val value: String)

/** Groups sibling assistant answers produced from the same parent message. */
@Serializable
@JvmInline
value class BranchId(val value: String)

@Serializable
@JvmInline
value class ProviderId(val value: String)

@Serializable
@JvmInline
value class ModelId(val value: String)

@Serializable
enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

/**
 * Lifecycle of a single generation. [PENDING] and [STREAMING] are transient: they are never
 * persisted as the terminal state of a message, and a Run is only durable once it is [COMPLETED],
 * [FAILED] or [CANCELLED].
 */
@Serializable
enum class RunState {
    /** Persisted before the first network byte; recoverable as cancelled on next start. */
    PENDING,
    STREAMING,
    WAITING_FOR_TOOL,

    /**
     * The turn used up its iteration budget and is parked until the human presses Continue. Active,
     * not terminal: the Run keeps its identity and pending tool results, so continuing resumes the
     * same answer instead of starting a new one.
     */
    AWAITING_CONTINUE,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive: Boolean get() = !isTerminal
}

@Serializable
data class Conversation(
    val id: ConversationId,
    val title: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val selectedBranchId: BranchId? = null,
)

@Serializable
data class Message(
    val id: MessageId,
    val conversationId: ConversationId,
    /** Assistant answers to the same [parentMessageId] are siblings on different branches. */
    val parentMessageId: MessageId?,
    val branchId: BranchId,
    val role: MessageRole,
    val content: String,
    /** Reasoning/thinking text, kept separate from user-visible content. */
    val reasoning: String? = null,
    /** Set once the message is durable and must never be overwritten by a streaming overlay. */
    val finalizedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
    val runId: RunId? = null,
)

@Serializable
data class Run(
    val id: RunId,
    val conversationId: ConversationId,
    /** Durable user message that triggered this generation. */
    val userMessageId: MessageId,
    val assistantMessageId: MessageId,
    val providerId: ProviderId,
    val modelId: ModelId,
    val state: RunState,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
    val errorCode: String? = null,
)
