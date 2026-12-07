package com.niro.core.contracts

import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow

/**
 * One provider adapter. Every protocol difference (auth header, body shape, SSE framing, reasoning
 * field, tool-call syntax, usage accounting) is handled inside the implementation: callers only see
 * [StreamEvent]s.
 */
interface LlmProvider {
    val id: ProviderId

    /** Models offered when the provider is not asked to enumerate them. */
    fun knownModels(): List<ModelDescriptor>

    /** Enumerates models from the endpoint; returns [Result.failure] when discovery is unsupported. */
    suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>>

    /**
     * Parameters this adapter can actually put on the wire. A `false` flag means the UI must label
     * the control as unsupported for the protocol instead of letting it become a silent no-op.
     */
    fun capabilities(): ProviderCapabilities = ProviderCapabilities()

    /**
     * Starts one generation. The returned flow is cold; cancelling the collecting coroutine is the
     * only cancellation mechanism, and no event may be emitted after the flow completes or throws.
     */
    fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent>
}

/** Structured JSON Schema response format constraint requested by the caller. */
data class StructuredOutputSchema(
    val name: String,
    val schemaJson: String,
    val strict: Boolean = true,
)

/** Wire support of the per-send controls the UI exposes. Every flag defaults to supported. */
data class ProviderCapabilities(
    val temperature: Boolean = true,
    val maxOutputTokens: Boolean = true,
    val systemPrompt: Boolean = true,
    val thinking: Boolean = true,
    val tools: Boolean = true,
    /**
     * True only when the adapter can serialise attachments into its request body. Default false on
     * purpose: an adapter that has no wire path must fail the send instead of silently dropping the
     * user's file.
     */
    val attachments: Boolean = false,
    /** True when the adapter maps [GenerationRequest.responseSchema] onto its native wire format. */
    val structuredOutput: Boolean = false,
)

data class ModelDescriptor(
    val modelId: ModelId,
    val displayName: String,
    val supportsVision: Boolean = false,
    val supportsTools: Boolean = false,
    val contextWindowTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val supportsReasoning: Boolean? = null,
    val supportsStructuredOutput: Boolean? = null,
    val supportsAudio: Boolean = false,
)

/** Never logged, never persisted in plaintext: only the secure store may materialise this. */
@JvmInline
value class ProviderCredential(val secret: String)

/** Effort budget hint for reasoning-capable providers. */
enum class ReasoningEffort(val wireId: String) {
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    MAX("max"),
}

/** Network timeout phase so the UI can distinguish slow initial connect/headers from mid-stream stalls. */
enum class TimeoutPhase {
    CONNECT,
    FIRST_RESPONSE,
    MID_STREAM_IDLE,
}

data class GenerationRequest(
    val modelId: ModelId,
    val messages: List<Message>,
    val systemPrompt: String?,
    val temperature: Double?,
    val maxOutputTokens: Int?,
    /** JSON Schema per tool name, already rendered by the caller. */
    val tools: Map<String, String> = emptyMap(),
    /** Reasoning/thinking requested where the protocol supports a toggle. */
    val thinkingEnabled: Boolean = false,
    /** Requested reasoning effort level; adapters map to the native protocol knob when supported. */
    val reasoningEffort: ReasoningEffort = ReasoningEffort.MEDIUM,
    /**
     * Ask the protocol for its server-side web search tool (Gemini `google_search`, Responses
     * `web_search`, Anthropic's `web_search` server tool). Only adapters whose protocol has such a
     * flag put it on the wire; the rest ignore it because there is nothing honest to send.
     */
    val webSearchEnabled: Boolean = false,
    /**
     * Results of a completed tool round. Adapters replay the assistant tool_use block derived from
     * [argumentsJson] plus the matching result so the provider sees a valid round trip.
     */
    val toolResults: List<ToolRoundResult> = emptyList(),
    /** Reasoning trace produced during the active round's assistant tool call turn, when replaying toolResults. */
    val assistantReasoning: String? = null,
    /** Protocol-level cryptographic thinking signature captured alongside [assistantReasoning], when present. */
    val reasoningSignature: String? = null,
    /**
     * Attachments already validated and base64-encoded by the caller, each bound to the message that
     * carries it. An adapter with `capabilities().attachments == false` must never receive a non-empty
     * list for a vision-less model, the engine refuses the send before any network byte.
     */
    val attachments: List<GenerationAttachment> = emptyList(),
    /** Optional structured JSON Schema constraint validated before applying output. */
    val responseSchema: StructuredOutputSchema? = null,
)

/**
 * One wire-ready attachment. [base64] carries the file bytes; the store keeps the only copy on disk, so
 * nothing here is a path. [messageId] decides which message part the payload is attached to.
 */
data class GenerationAttachment(
    val messageId: MessageId,
    val token: String,
    val mimeType: String,
    val base64: String,
)

/** One tool call plus its executed result, replayed on the next provider round. */
data class ToolRoundResult(
    val callId: String,
    val toolName: String,
    val argumentsJson: String,
    val output: String,
    val isError: Boolean = false,
    val thoughtSignature: String? = null,
)

/** Per-send generation parameters exposed by the UI. */
data class GenerationOptions(
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val thinkingEnabled: Boolean = false,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.MEDIUM,
    /** JSON Schema per tool name; required when a round returns tool calls to execute. */
    val tools: Map<String, String> = emptyMap(),
    /** See [GenerationRequest.webSearchEnabled]; forwarded verbatim by the composition root. */
    val webSearchEnabled: Boolean = false,
    /**
     * Provider rounds this turn may take before it parks in the Continue state. One round is one
     * model call; a tool round that is handed back consumes another. A delegated subagent turn sets
     * this to 8 so it answers and returns a summary instead of exploring on the parent's budget.
     */
    val iterationBudgetSteps: Int = DEFAULT_ITERATION_STEPS,
    /** Optional structured JSON Schema constraint passed through to [GenerationRequest]. */
    val responseSchema: StructuredOutputSchema? = null,
) {
    companion object {
        /** Mirrors `IterationBudget.DEFAULT_STEPS` without making contracts depend on the tool module. */
        const val DEFAULT_ITERATION_STEPS: Int = 24
    }
}

sealed interface StreamEvent {
    /** A chunk of user-visible text. Deltas concatenate; they are never absolute snapshots. */
    data class TextDelta(val text: String) : StreamEvent

    /** Reasoning/thinking delta, rendered as a separate collapsible segment. */
    data class ReasoningDelta(val text: String) : StreamEvent

    /** Protocol-specific thinking verification signature captured during a round. */
    data class ReasoningSignature(val signature: String) : StreamEvent

    data class ToolCallRequested(
        val callId: String,
        val toolName: String,
        val argumentsJson: String,
        val thoughtSignature: String? = null,
    ) : StreamEvent

    data class Usage(val inputTokens: Int, val outputTokens: Int) : StreamEvent

    /** Terminal success event; exactly one per successful stream. */
    data class Completed(val stopReason: String?) : StreamEvent

    /** Terminal failure event; exactly one per failed stream. */
    data class Failed(val error: GenerationError) : StreamEvent
}

/** Error classes an adapter is expected to normalise into. */
sealed class GenerationError(message: String, val retryable: Boolean) : Exception(message) {
    class Authentication(message: String) : GenerationError(message, retryable = false)
    class RateLimited(message: String, val retryAfterSeconds: Long? = null) : GenerationError(message, retryable = true)
    class Timeout(message: String, val phase: TimeoutPhase = TimeoutPhase.CONNECT) :
        GenerationError(message, retryable = true)
    class BadRequest(message: String) : GenerationError(message, retryable = false)
    /** [retryAfterSeconds] mirrors a `Retry-After` response header when the provider sent one. */
    class ServerError(val status: Int, message: String, val retryAfterSeconds: Long? = null) :
        GenerationError(message, retryable = status >= 500 || status == 408)
    class MalformedStream(message: String) : GenerationError(message, retryable = false)

    /** The socket ended without the protocol's terminal marker (or with a tool block open). */
    class IncompleteStream(message: String) : GenerationError(message, retryable = true)
    class EmptyResponse : GenerationError("provider returned no content", retryable = true)
    class Cancelled : GenerationError("generation cancelled", retryable = false)
    class Persistence(cause: String) : GenerationError("failed to persist result: $cause", retryable = false)
}

/** Side-effect classification used by the runner to keep writes off the parallel read lane. */
enum class ToolEffect {
    READ_ONLY,
    MUTATING,
    EXTERNAL,
}

/** Per-run identity & policy context attached when executing a tool round. */
data class ToolExecutionScope(
    val runId: String,
    val conversationId: String,
    val policyRevision: Long = 0L,
)

/** Coroutine-safe run-scope carrier shared across tool authorization, approvals, and read journals. */
object ToolExecutionScopes {
    val currentRunIdThreadLocal: ThreadLocal<String?> = ThreadLocal()

    fun currentRunId(): String? = currentRunIdThreadLocal.get()
}

class RunToolScopeElement(
    val scope: ToolExecutionScope,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunToolScopeElement>
}

/** A tool the model may call. Implementations decide their own permission boundary. */
interface ToolProvider {
    val name: String
    val description: String

    /** Conservative default so unknown or external tools never run on the parallel read lane. */
    val effect: ToolEffect
        get() = ToolEffect.MUTATING

    /** JSON Schema string for the tool arguments. */
    fun parametersSchema(): String

    suspend fun execute(argumentsJson: String): ToolResult
}

sealed interface ToolResult {
    data class Success(val content: String) : ToolResult
    data class Failure(val message: String) : ToolResult
    data object Denied : ToolResult
}
