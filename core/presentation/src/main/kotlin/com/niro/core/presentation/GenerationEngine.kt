package com.niro.core.presentation

import com.niro.core.contracts.GenerationAttachment
import com.niro.core.contracts.PendingAttachment
import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolRoundResult
import com.niro.core.tools.IterationBudget
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Durable side of generation. Implemented by the data layer; every method must be transactional
 * with respect to the invariant it protects.
 */
interface RunStore {
    /** Appends a durable user message. Must not create a duplicate for an existing [Message.id]. */
    suspend fun appendUserMessage(message: Message)

    /** Persists the assistant placeholder plus its Run before any network byte is sent. */
    suspend fun beginRun(run: Run, assistantPlaceholder: Message)

    /**
     * Writes a streaming chunk. Returns false when the write is refused because the Run is no longer
     * active for this message, the caller must then stop emitting.
     */
    suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean

    /** Marks message durable and Run terminal. Returns false when refused. */
    suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean

    suspend fun settleFailure(run: Run, error: GenerationError, atEpochMs: Long)

    /**
     * Records tool results for calls that will never execute because the user stopped the turn.
     * Default keeps the Run settle-able; a store that persists tool calls must write them, so the
     * provider never receives an assistant tool_use with no matching tool_result.
     */
    suspend fun recordAbandonedToolResults(run: Run, results: List<ToolRoundResult>) = Unit

    /** Runs left active by a dead process are cancelled here; returns how many were repaired. */
    suspend fun cancelInterruptedRuns(atEpochMs: Long): Int

    /** Optional durable marker for a Run paused on a tool round. Default keeps the last state. */
    suspend fun markWaitingForTool(run: Run) = Unit

    /** Optional lookup used by [GenerationEngine.retry]; null when the store cannot resolve it. */
    suspend fun findRun(runId: RunId): Run? = null

    /** Optional lookup used by [GenerationEngine.retry]; null when the store cannot resolve it. */
    suspend fun findMessage(messageId: MessageId): Message? = null

    // Durable queue support. A queued turn is not a message yet: it exists only here until the active
    // Run settles, so a dead process leaves no half-sent user row behind. Defaults keep old stores
    // source-compatible; without them the queue is memory-only (see INTEGRATION_REQUESTS.md).

    suspend fun persistQueuedTurn(turn: QueuedTurnRecord) = Unit

    suspend fun queuedTurns(conversationId: ConversationId): List<QueuedTurnRecord> = emptyList()

    suspend fun removeQueuedTurn(clientId: String) = Unit
}

/** Durable form of a turn waiting for the conversation's active Run to settle. */
data class QueuedTurnRecord(
    val clientId: String,
    val conversationId: ConversationId,
    val text: String,
    val parentMessageId: MessageId?,
    val queuedAtEpochMs: Long,
)

/** Outcome of a send admission check. */
sealed interface SendResult {
    data class Accepted(val runId: RunId, val userMessageId: MessageId) : SendResult
    data object RejectedBusy : SendResult
    data object RejectedEmpty : SendResult
    data object RejectedNoProvider : SendResult
    data object RejectedNoModel : SendResult
}

/** Admission result when the caller allows a busy conversation to queue its turn. */
sealed interface SendAdmission {
    data class Direct(val runId: RunId, val userMessageId: MessageId) : SendAdmission
    data class Queued(val position: Int) : SendAdmission
    data class Rejected(val reason: SendResult) : SendAdmission
}

/** Outcome of handing an executed tool round back to the provider. */
enum class ToolContinuation {
    ACCEPTED,
    UNKNOWN_RUN,
    NOT_WAITING_FOR_TOOL,
    EMPTY_RESULTS,

    /**
     * The results were stored on the live Run, but the iteration budget is spent, so the Run is
     * parked in [RunState.AWAITING_CONTINUE] instead of calling the provider. The UI calls
     * [GenerationEngine.continueAfterBudget] once the user presses Continue.
     */
    CONTINUE_REQUIRED,
}

/**
 * Owns the observable semantics of one generation: fresh identity per accepted send, one active Run
 * per conversation, durable finalization, honest failure reporting, and hard rejection of anything
 * that arrives after the Run has settled.
 *
 * Concurrent conversations are isolated: Runs are keyed by conversation, each has its own overlay,
 * and [stop] only severs the caller's conversation. The global [overlay] remains as the most recent
 * active stream for legacy single-conversation callers.
 */
class GenerationEngine(
    private val store: RunStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val newId: () -> String,
    /**
     * Where a real token count goes. Null keeps the engine usable in a test with no ledger, and the
     * number is never invented: it exists only when the provider sent [StreamEvent.Usage].
     */
    private val onUsage: ((runId: String, usage: StreamEvent.Usage) -> Unit)? = null,
    /**
     * Notified synchronously before a Run's stream job begins collecting, so callers can bind
     * [Run.id], [Run.conversationId], and effective [Run.providerId]/[Run.modelId] before any usage
     * event arrives.
     */
    private val onRunStarted: ((run: Run) -> Unit)? = null,
) {
    private val _overlay = MutableStateFlow<StreamingOverlay?>(null)
    val overlay: StateFlow<StreamingOverlay?> = _overlay.asStateFlow()

    private val overlays = mutableMapOf<ConversationId, MutableStateFlow<StreamingOverlay?>>()
    private val activeRuns = mutableMapOf<ConversationId, ActiveRun>()
    private val queues = mutableMapOf<ConversationId, ArrayDeque<QueuedSend>>()
    private val lastGeneration = mutableMapOf<ConversationId, GenerationSnapshot>()

    private val _lastError = MutableStateFlow<GenerationError?>(null)
    val lastError: StateFlow<GenerationError?> = _lastError.asStateFlow()

    /** Per-conversation composer state: phase plus the FIFO queue the UI must surface. */
    private val sendStates = mutableMapOf<ConversationId, MutableStateFlow<SendState>>()

    val activeRunId: RunId? get() = activeRuns.values.lastOrNull()?.run?.id

    private class ActiveRun(
        val run: Run,
        var job: Job?,
        val buffer: StringBuilder,
        val thinking: StringBuilder,
        val provider: LlmProvider,
        val credential: ProviderCredential,
        val modelId: ModelId,
        val systemPrompt: String?,
        val history: List<Message>,
        val options: GenerationOptions,
        val checkpoints: StreamingCheckpointWriter,
        /** Provider rounds this turn may take; shared with the tool driver through [budgetFor]. */
        val budget: IterationBudget,
        val attachments: List<GenerationAttachment> = emptyList(),
        val pendingToolCalls: MutableList<StreamEvent.ToolCallRequested> = mutableListOf(),
        val toolResults: MutableList<ToolRoundResult> = mutableListOf(),
        val roundReasoning: StringBuilder = StringBuilder(),
        var roundSignature: String? = null,
        val started: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        val settled: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        var state: RunState = RunState.STREAMING,
    )

    /**
     * One writer per Run: streaming snapshots are coalesced and serialised, so a slow disk can never
     * reorder content, and settling one conversation cannot cancel another conversation's writer.
     */
    private fun newCheckpointWriter(): StreamingCheckpointWriter =
        StreamingCheckpointWriter(
            scope = scope,
            persist = { checkpoint ->
                store.writeChunk(
                    checkpoint.messageId,
                    checkpoint.runId,
                    checkpoint.content,
                    checkpoint.reasoning,
                )
            },
            onFailure = { error ->
                _lastError.value = GenerationError.Persistence(error.message ?: error::class.simpleName ?: "checkpoint")
            },
        )

    private data class QueuedSend(
        val clientId: String,
        val conversationId: ConversationId,
        val text: String,
        val parentMessageId: MessageId?,
        val provider: LlmProvider,
        val credential: ProviderCredential,
        val modelId: ModelId,
        val systemPrompt: String?,
        val history: List<Message>,
        val options: GenerationOptions,
    )

    /** Last generation configuration per conversation, so retry(runId) needs only the Run id. */
    private data class GenerationSnapshot(
        val provider: LlmProvider,
        val credential: ProviderCredential,
        val modelId: ModelId,
        val systemPrompt: String?,
        val history: List<Message>,
        val options: GenerationOptions,
    )

    /** Repairs state left behind by a process death. Call once at startup. */
    suspend fun recoverInterruptedRuns(): Int = store.cancelInterruptedRuns(clock())

    /** Per-conversation live overlay, so background conversations do not overwrite each other. */
    fun overlayFor(conversationId: ConversationId): StateFlow<StreamingOverlay?> =
        overlays.getOrPut(conversationId) { MutableStateFlow(null) }.asStateFlow()

    fun activeRunIdFor(conversationId: ConversationId): RunId? = activeRuns[conversationId]?.run?.id

    /**
     * The live turn budget of [runId], so the composition root can hand the same instance to
     * `ToolRoundDriver`. Sharing one budget means a spent turn refuses the next tool round in the
     * driver and parks the same Run in the engine, instead of two counters disagreeing.
     */
    fun iterationBudgetFor(runId: RunId): IterationBudget? =
        activeRuns.values.firstOrNull { it.run.id == runId }?.budget

    /**
     * Composer state for one conversation. Every transition the UI needs, accepted, queued,
     * streaming, completed, stopped, failed, is published here, never inferred from booleans.
     */
    fun sendStateFor(conversationId: ConversationId): StateFlow<SendState> =
        stateFor(conversationId).asStateFlow()

    /** Turns currently waiting for [conversationId], in FIFO order with 1-based positions. */
    fun queuedTurnsFor(conversationId: ConversationId): List<QueuedTurn> = queueSnapshot(conversationId)

    private fun stateFor(conversationId: ConversationId): MutableStateFlow<SendState> =
        sendStates.getOrPut(conversationId) { MutableStateFlow(SendState()) }

    private fun publishSendState(conversationId: ConversationId, update: (SendState) -> SendState) {
        val state = stateFor(conversationId)
        state.value = update(state.value)
    }

    private fun queueSnapshot(conversationId: ConversationId): List<QueuedTurn> =
        queues[conversationId]?.mapIndexed { index, queued -> QueuedTurn(index + 1, queued.text) } ?: emptyList()

    /**
     * Accepts a new user turn. Admission is refused when this conversation already has an active
     * generation, when the text is blank, or when no provider/model is selected. Accepted sends
     * always mint a fresh [RunId].
     */
    suspend fun send(
        conversationId: ConversationId,
        text: String,
        provider: LlmProvider?,
        credential: ProviderCredential,
        modelId: ModelId?,
        systemPrompt: String? = null,
        history: List<Message> = emptyList(),
        options: GenerationOptions = GenerationOptions(),
        pendingAttachments: List<PendingAttachment> = emptyList(),
    ): SendResult {
        return when (
            val admission = sendOrQueue(
                conversationId = conversationId,
                text = text,
                provider = provider,
                credential = credential,
                modelId = modelId,
                systemPrompt = systemPrompt,
                history = history,
                options = options,
                pendingAttachments = pendingAttachments,
                queueIfBusy = false,
            )
        ) {
            is SendAdmission.Direct -> SendResult.Accepted(admission.runId, admission.userMessageId)
            is SendAdmission.Queued -> SendResult.RejectedBusy
            is SendAdmission.Rejected -> admission.reason
        }
    }

    /**
     * Accepts a turn or, when [queueIfBusy] is true and this conversation is already generating,
     * places it in the in-memory queue. Queued turns persist nothing until the running generation
     * settles; then the oldest one is admitted automatically.
     */
    suspend fun sendOrQueue(
        conversationId: ConversationId,
        text: String,
        provider: LlmProvider?,
        credential: ProviderCredential,
        modelId: ModelId?,
        systemPrompt: String? = null,
        history: List<Message> = emptyList(),
        options: GenerationOptions = GenerationOptions(),
        pendingAttachments: List<PendingAttachment> = emptyList(),
        queueIfBusy: Boolean = true,
    ): SendAdmission {
        if (text.isBlank()) return SendAdmission.Rejected(SendResult.RejectedEmpty)
        if (provider == null) return SendAdmission.Rejected(SendResult.RejectedNoProvider)
        if (modelId == null) return SendAdmission.Rejected(SendResult.RejectedNoModel)
        if (activeRuns[conversationId] != null) {
            if (!queueIfBusy) return SendAdmission.Rejected(SendResult.RejectedBusy)
            // The durable queue stores text only; queueing a turn with attachments would silently drop
            // the files, so a busy conversation rejects it instead.
            if (pendingAttachments.isNotEmpty()) return SendAdmission.Rejected(SendResult.RejectedBusy)
            val queue = queues.getOrPut(conversationId) { ArrayDeque() }
            if (queue.size >= MAX_QUEUED_SENDS) return SendAdmission.Rejected(SendResult.RejectedBusy)
            val queued = QueuedSend(
                clientId = newId(),
                conversationId = conversationId,
                text = text,
                parentMessageId = history.lastOrNull()?.id,
                provider = provider,
                credential = credential,
                modelId = modelId,
                systemPrompt = systemPrompt,
                history = history,
                options = options,
            )
            queue.addLast(queued)
            store.persistQueuedTurn(
                QueuedTurnRecord(
                    clientId = queued.clientId,
                    conversationId = conversationId,
                    text = text,
                    parentMessageId = queued.parentMessageId,
                    queuedAtEpochMs = clock(),
                ),
            )
            publishSendState(conversationId) {
                it.copy(
                    phase = SendPhase.QUEUED,
                    activeRunId = activeRunIdFor(conversationId),
                    queued = queueSnapshot(conversationId),
                    error = null,
                )
            }
            return SendAdmission.Queued(position = queue.size)
        }
        publishSendState(conversationId) { state ->
            state.copy(phase = SendPhase.ACCEPTED, activeRunId = null, error = null)
        }
        val accepted = admitDirect(conversationId, text, provider, credential, modelId, systemPrompt, history, options, pendingAttachments)
            as SendResult.Accepted
        return SendAdmission.Direct(accepted.runId, accepted.userMessageId)
    }

    private suspend fun admitDirect(
        conversationId: ConversationId,
        text: String,
        provider: LlmProvider,
        credential: ProviderCredential,
        modelId: ModelId,
        systemPrompt: String?,
        history: List<Message>,
        options: GenerationOptions,
        pendingAttachments: List<PendingAttachment> = emptyList(),
        parentMessageId: MessageId? = history.lastOrNull()?.id,
    ): SendResult {
        val now = clock()
        val userMessage = Message(
            id = MessageId(newId()),
            conversationId = conversationId,
            parentMessageId = parentMessageId,
            branchId = BranchId(newId()),
            role = MessageRole.USER,
            content = text,
            createdAtEpochMs = now,
        )
        // Bound here, not by the caller: the user message id exists from this line onward, and an
        // attachment must never point at a message that was not admitted.
        val boundAttachments = pendingAttachments.map { pending ->
            GenerationAttachment(
                messageId = userMessage.id,
                token = pending.token,
                mimeType = pending.mimeType,
                base64 = pending.base64,
            )
        }
        val assistantId = MessageId(newId())
        val run = Run(
            id = RunId(newId()),
            conversationId = conversationId,
            userMessageId = userMessage.id,
            assistantMessageId = assistantId,
            providerId = provider.id,
            modelId = modelId,
            state = RunState.PENDING,
            startedAtEpochMs = now,
        )
        // Durable before network: a crash right here must leave a recoverable placeholder, not a
        // message that silently disappears.
        store.appendUserMessage(userMessage)
        store.beginRun(
            run,
            Message(
                id = assistantId,
                conversationId = conversationId,
                parentMessageId = userMessage.id,
                branchId = userMessage.branchId,
                role = MessageRole.ASSISTANT,
                content = "",
                createdAtEpochMs = now,
                runId = run.id,
            ),
        )

        publishSendState(conversationId) {
            SendState(
                phase = SendPhase.PREPARING,
                activeRunId = run.id,
                queued = queueSnapshot(conversationId),
            )
        }
        val active = ActiveRun(
            run = run,
            job = null,
            buffer = StringBuilder(),
            thinking = StringBuilder(),
            provider = provider,
            credential = credential,
            modelId = modelId,
            systemPrompt = systemPrompt,
            history = history + userMessage,
            options = options,
            checkpoints = newCheckpointWriter(),
            budget = IterationBudget(options.iterationBudgetSteps),
            attachments = boundAttachments,
        )
        lastGeneration[conversationId] = GenerationSnapshot(
            provider = provider,
            credential = credential,
            modelId = modelId,
            systemPrompt = systemPrompt,
            history = history + userMessage,
            options = options,
        )
        start(active)
        return SendResult.Accepted(run.id, userMessage.id)
    }

    /**
     * Starts (or resumes) the collecting job for [active]. LAZY start lets the ActiveRun own its job
     * before any byte flows, so Stop can never observe a half-installed generation.
     */
    private fun start(active: ActiveRun) {
        val run = active.run
        onRunStarted?.invoke(run)
        val job = scope.launch(start = CoroutineStart.LAZY) { runStream(active) }
        active.job = job
        activeRuns[run.conversationId] = active
        publishOverlay(active, RunState.STREAMING)
        job.start()
    }

    private suspend fun runStream(active: ActiveRun) {
        active.started.set(true)
        val run = active.run
        // One step per provider round, including the first. Exhaustion is a state, not an
        // exception: the Run stays live and waits for an explicit Continue.
        if (!active.budget.tryConsume()) {
            pauseForBudget(active)
            persistBudgetPause(active)
            return
        }
        val request = GenerationRequest(
            modelId = active.modelId,
            messages = active.history,
            systemPrompt = active.systemPrompt,
            temperature = active.options.temperature,
            maxOutputTokens = active.options.maxOutputTokens,
            tools = if (active.provider.capabilities().tools) active.options.tools else emptyMap(),
            thinkingEnabled = active.options.thinkingEnabled,
            reasoningEffort = active.options.reasoningEffort,
            toolResults = active.toolResults.toList(),
            assistantReasoning = if (active.toolResults.isNotEmpty()) {
                active.roundReasoning.toString().ifEmpty { null }
            } else {
                null
            },
            reasoningSignature = if (active.toolResults.isNotEmpty()) active.roundSignature else null,
            attachments = active.attachments,
        )
        // Reset per-round reasoning capture before streaming this turn's response.
        active.roundReasoning.clear()
        active.roundSignature = null
        var failure: GenerationError? = null
        var stopReason: String? = null
        // Fail closed before any network byte: an adapter that cannot serialise attachments, or a model
        // that is not vision-capable, must refuse the send instead of quietly dropping the user's file.
        val unsupported = active.attachments.isNotEmpty() && !supportsAttachments(active)
        if (unsupported) {
            failure = GenerationError.BadRequest(
                "attachments are not supported by ${active.provider.id.value}/${active.modelId.value}",
            )
        } else {
            try {
                active.provider.stream(request, active.credential).collect { event ->
                    when (event) {
                        is StreamEvent.TextDelta -> appendText(active, text = event.text)
                        is StreamEvent.ReasoningDelta -> {
                            if (isCurrent(active)) active.roundReasoning.append(event.text)
                            appendText(active, reasoning = event.text)
                        }
                        is StreamEvent.ReasoningSignature -> {
                            if (isCurrent(active)) active.roundSignature = event.signature
                        }
                        is StreamEvent.Usage -> onUsage?.invoke(active.run.id.value, event)
                        is StreamEvent.ToolCallRequested -> {
                            if (isCurrent(active)) active.pendingToolCalls += event
                        }
                        is StreamEvent.Completed -> stopReason = event.stopReason
                        is StreamEvent.Failed -> failure = event.error
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                failure = GenerationError.Cancelled()
            } catch (error: GenerationError) {
                failure = error
            } catch (other: Exception) {
                failure = GenerationError.MalformedStream(other.message ?: other::class.simpleName ?: "stream error")
            }
        }
        // Settling must happen even though the collecting coroutine may already be cancelled: a Stop
        // that cannot write its terminal transition would leave the Run active forever.
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            settle(active, failure, stopReason)
        }
    }

    private fun isCurrent(active: ActiveRun): Boolean =
        activeRuns[active.run.conversationId]?.run?.id == active.run.id

    /**
     * Two independent gates: the adapter must be able to serialise attachments, and the selected model
     * must advertise vision. Unknown models are treated as vision-less rather than assumed capable.
     */
    private fun supportsAttachments(active: ActiveRun): Boolean {
        if (!active.provider.capabilities().attachments) return false
        val model = active.provider.knownModels().firstOrNull { it.modelId == active.modelId }
        return model?.supportsVision == true
    }

    private suspend fun appendText(
        active: ActiveRun,
        text: String? = null,
        reasoning: String? = null,
    ) {
        // Refuse to touch anything that is no longer the active Run: this is what makes a late
        // callback after Stop a no-op instead of a resurrection.
        if (!isCurrent(active)) return
        if (text != null) active.buffer.append(text)
        if (reasoning != null) active.thinking.append(reasoning)
        // Handed to the checkpoint writer instead of awaited here: snapshots are coalesced and
        // serialised off the collector, so token cadence is not bounded by SQLite latency.
        active.checkpoints.enqueue(
            StreamingCheckpoint(
                messageId = active.run.assistantMessageId,
                runId = active.run.id,
                content = active.buffer.toString(),
                reasoning = active.thinking.toString().ifEmpty { null },
            ),
        )
        publishOverlay(active, RunState.STREAMING)
    }

    private suspend fun settle(active: ActiveRun, failure: GenerationError?, stopReason: String?) {
        val run = active.run
        val now = clock()

        // Stop while the model already asked for tools but nothing ran: the provider history would
        // keep a tool_use with no tool_result. Write one refusal per pending call, so the next
        // request (retry, or the following turn) is a valid exchange. Idempotent by call id in the
        // store, so a repeated settle cannot duplicate a row.
        if (failure is GenerationError.Cancelled && active.pendingToolCalls.isNotEmpty()) {
            val abandoned = active.pendingToolCalls.map { call ->
                ToolRoundResult(
                    callId = call.callId,
                    toolName = call.toolName,
                    argumentsJson = call.argumentsJson,
                    output = STOPPED_TOOL_OUTPUT,
                    isError = true,
                )
            }
            active.pendingToolCalls.clear()
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                store.recordAbandonedToolResults(run, abandoned)
            }
        }

        // A successful round that requested tools is not terminal: the Run stays live (and busy)
        // until the caller hands the executed results back through continueWithToolResults.
        if (failure == null && active.pendingToolCalls.isNotEmpty()) {
            active.state = RunState.WAITING_FOR_TOOL
            store.markWaitingForTool(run.copy(state = RunState.WAITING_FOR_TOOL))
            publishOverlay(active, RunState.WAITING_FOR_TOOL)
            return
        }
        if (!active.settled.compareAndSet(false, true)) return

        val content = active.buffer.toString()
        val reasoning = active.thinking.toString().ifEmpty { null }
        // Cross the checkpoint barrier before writing any terminal state: a crash during that write
        // can then lose the state marker but never the accumulated answer text. Closing afterwards
        // guarantees no older snapshot can land on top of the finalized row.
        active.checkpoints.flush(
            StreamingCheckpoint(
                messageId = run.assistantMessageId,
                runId = run.id,
                content = content,
                reasoning = reasoning,
            ),
        )
        active.checkpoints.cancelAndJoin()

        val cancelled = failure is GenerationError.Cancelled
        val terminalState = when {
            cancelled -> RunState.CANCELLED
            failure != null -> RunState.FAILED
            else -> RunState.COMPLETED
        }
        val terminalRun = run.copy(
            state = terminalState,
            endedAtEpochMs = now,
            errorCode = failure?.let { it::class.simpleName },
        )
        if (terminalState == RunState.COMPLETED) {
            val ok = store.finalize(terminalRun, content, reasoning, now)
            if (!ok) {
                // Persisting the final answer failed: report it instead of pretending success.
                store.settleFailure(
                    terminalRun.copy(state = RunState.FAILED),
                    GenerationError.Persistence("finalize refused"),
                    now,
                )
                _lastError.value = GenerationError.Persistence("finalize refused")
            }
        } else {
            // Partial output is preserved through the reason string; the visible message content is
            // written by the store as finalized-by-failure so it never looks like a live stream.
            store.settleFailure(terminalRun, failure ?: GenerationError.Cancelled(), now)
            if (failure !is GenerationError.Cancelled) _lastError.value = failure
        }

        if (activeRuns[run.conversationId]?.run?.id == run.id) activeRuns.remove(run.conversationId)
        clearOverlay(active)
        extendQueuedHistory(active, content, reasoning)
        // Publish the terminal phase before draining: a queued successor overwrites it with PREPARING,
        // so the UI never shows "completed" while the next queued turn is already starting.
        publishSendState(run.conversationId) {
            SendState(
                phase = when (terminalState) {
                    RunState.COMPLETED -> SendPhase.COMPLETED
                    RunState.CANCELLED -> SendPhase.STOPPED
                    else -> SendPhase.FAILED
                },
                activeRunId = null,
                queued = queueSnapshot(run.conversationId),
                error = failure?.takeUnless { it is GenerationError.Cancelled }
                    ?.let { it.message ?: it::class.simpleName },
            )
        }
        drainQueue(run.conversationId, parentMessageId = run.assistantMessageId)
        stopReason.hashCode()
    }

    /**
     * Parks a live Run on its spent iteration budget. The durable marker reuses the tool-pause slot
     * because the Run is still waiting on the human; recovery treats both as interrupted on restart.
     */
    private fun pauseForBudget(active: ActiveRun) {
        active.state = RunState.AWAITING_CONTINUE
        publishOverlay(active, RunState.AWAITING_CONTINUE)
    }

    private suspend fun persistBudgetPause(active: ActiveRun) {
        store.markWaitingForTool(active.run.copy(state = RunState.AWAITING_CONTINUE))
    }

    private fun publishOverlay(active: ActiveRun, state: RunState) {
        val overlay = StreamingOverlay(
            runId = active.run.id.value,
            messageId = active.run.assistantMessageId.value,
            text = active.buffer.toString(),
            thinking = active.thinking.toString().ifEmpty { null },
            state = state,
            pendingToolCalls = active.pendingToolCalls.toList(),
        )
        _overlay.value = overlay
        overlays.getOrPut(active.run.conversationId) { MutableStateFlow(null) }.value = overlay
        // A paused tool round still occupies the conversation; the composer keeps reporting busy.
        // Chunks update the overlay, not the phase, so this only publishes on an actual transition.
        // The budget pause is the one overlay state the composer must show as its own phase so the
        // Continue affordance can appear instead of an endless spinner.
        val phase = if (state == RunState.AWAITING_CONTINUE) SendPhase.AWAITING_CONTINUE else SendPhase.STREAMING
        val sendState = stateFor(active.run.conversationId)
        if (sendState.value.phase != phase || sendState.value.activeRunId != active.run.id) {
            sendState.value = sendState.value.copy(phase = phase, activeRunId = active.run.id)
        }
    }

    private fun clearOverlay(active: ActiveRun) {
        val perConversation = overlays[active.run.conversationId]
        if (perConversation?.value?.runId == active.run.id.value) perConversation.value = null
        if (_overlay.value?.runId == active.run.id.value) _overlay.value = null
    }

    /**
     * Turns queued before this Run settled carry the history they saw at admission. Append the
     * settled user turn and its answer when the entry does not already have them, so FIFO drain
     * continues the same branch, including entries restored after a process restart.
     */
    private fun extendQueuedHistory(active: ActiveRun, content: String, reasoning: String?) {
        val queue = queues[active.run.conversationId] ?: return
        val userMessage = active.history.lastOrNull() ?: return
        val assistant = Message(
            id = active.run.assistantMessageId,
            conversationId = active.run.conversationId,
            parentMessageId = userMessage.id,
            branchId = userMessage.branchId,
            role = MessageRole.ASSISTANT,
            content = content,
            reasoning = reasoning,
            createdAtEpochMs = active.run.startedAtEpochMs,
            runId = active.run.id,
        )
        // A blank answer must not be replayed as if the model had said something.
        val additions = listOfNotNull(
            userMessage,
            assistant.takeUnless { content.isBlank() && reasoning.isNullOrBlank() },
        )
        val extended = ArrayDeque<QueuedSend>()
        queue.forEach { queued ->
            // The entry may already hold this Run's blank placeholder (captured mid-stream or while
            // restoring several turns); the finalized answer replaces it in place.
            val merged = queued.history.map { existing ->
                if (existing.id == assistant.id) assistant else existing
            }.toMutableList()
            additions.forEach { extra ->
                if (merged.none { it.id == extra.id }) merged += extra
            }
            extended.addLast(queued.copy(history = merged))
        }
        queues[active.run.conversationId] = extended
    }

    private suspend fun drainQueue(conversationId: ConversationId, parentMessageId: MessageId? = null) {
        if (activeRuns.containsKey(conversationId)) return
        val queue = queues[conversationId] ?: return
        val next = queue.firstOrNull() ?: run {
            queues.remove(conversationId)
            return
        }
        val admitted = try {
            admitDirect(
                conversationId = next.conversationId,
                text = next.text,
                provider = next.provider,
                credential = next.credential,
                modelId = next.modelId,
                systemPrompt = next.systemPrompt,
                history = next.history,
                options = next.options,
                // Attach the queued turn to the branch leaf the previous Run just finalized, not to the
                // leaf that existed when the turn was admitted.
                parentMessageId = parentMessageId ?: next.parentMessageId,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val reason = error.message ?: "queued admission failed"
            _lastError.value = GenerationError.Persistence(reason)
            publishSendState(conversationId) {
                it.copy(
                    phase = SendPhase.FAILED,
                    activeRunId = null,
                    queued = queueSnapshot(conversationId),
                    error = reason,
                )
            }
            return
        }
        if (admitted is SendResult.Accepted) {
            queue.removeFirstOrNull()
            if (queue.isEmpty()) queues.remove(conversationId)
            store.removeQueuedTurn(next.clientId)
            publishSendState(conversationId) { it.copy(queued = queueSnapshot(conversationId)) }
        }
    }

    /**
     * Requests cancellation of every conversation's generation. The durable effect (cancelled Run,
     * finalized message) is produced by that Run's collecting coroutine, so Stop never races the
     * writer.
     */
    fun stop() {
        activeRuns.keys.toList().forEach(::cancelQueued)
        queues.keys.toList().forEach(::cancelQueued)
        activeRuns.values.toList().forEach(::cancelActive)
    }

    /** Stops only [conversationId]; other conversations keep streaming. */
    fun stop(conversationId: ConversationId) {
        cancelQueued(conversationId)
        activeRuns[conversationId]?.let(::cancelActive)
    }

    /** Stops strictly the active Run matching [runId]; returns false if another or no run is active. */
    fun stopRun(runId: RunId): Boolean {
        val active = activeRuns.values.firstOrNull { it.run.id == runId } ?: return false
        cancelQueued(active.run.conversationId)
        cancelActive(active)
        return true
    }

    /**
     * Drops every turn waiting behind [conversationId] without persisting it. Stop is an explicit
     * "this conversation stops here": starting a queued turn after it would ignore the user.
     */
    fun cancelQueued(conversationId: ConversationId) {
        val queue = queues.remove(conversationId) ?: return
        queue.forEach { queued ->
            scope.launch { store.removeQueuedTurn(queued.clientId) }
        }
        publishSendState(conversationId) { state ->
            if (state.isBusy) {
                state.copy(queued = emptyList())
            } else {
                state.copy(phase = SendPhase.STOPPED, activeRunId = null, queued = emptyList())
            }
        }
    }

    private fun cancelActive(active: ActiveRun) {
        val job = active.job
        val wasStarted = active.started.get()
        if (job != null && job.isActive) {
            job.cancel()
        }
        if (job == null || !job.isActive || !wasStarted) {
            // Either paused on a tool round with no running job, or cancelled before runStream's
            // catch/settle block could execute: settle explicitly once.
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    settle(active, GenerationError.Cancelled(), null)
                }
            }
        }
    }

    /**
     * Hands executed tool results back to the same Run. The provider receives the results on a new
     * request while the durable user turn and assistant message identity stay unchanged.
     */
    fun continueWithToolResults(runId: RunId, results: List<ToolRoundResult>): ToolContinuation {
        val active = activeRuns.values.firstOrNull { it.run.id == runId } ?: return ToolContinuation.UNKNOWN_RUN
        if (active.state != RunState.WAITING_FOR_TOOL) return ToolContinuation.NOT_WAITING_FOR_TOOL
        if (results.isEmpty()) return ToolContinuation.EMPTY_RESULTS
        active.pendingToolCalls.clear()
        active.toolResults += results
        // The round that was just executed consumed the last step. Store its results but do not
        // call the provider again: the Run parks in AWAITING_CONTINUE and the UI offers Continue.
        if (active.budget.exhausted) {
            pauseForBudget(active)
            // Durability must not delay the UI transition; a failed write leaves the Run live and
            // the overlay honest, and recovery still cancels it on the next start.
            scope.launch { runCatching { persistBudgetPause(active) } }
            return ToolContinuation.CONTINUE_REQUIRED
        }
        active.started.set(false)
        active.state = RunState.STREAMING
        val job = scope.launch(start = CoroutineStart.LAZY) { runStream(active) }
        active.job = job
        publishOverlay(active, RunState.STREAMING)
        job.start()
        return ToolContinuation.ACCEPTED
    }

    /**
     * Explicit Continue: grants [extraSteps] more provider rounds and resumes the same Run with the
     * tool results it already stored. No new user message is written and no run identity changes.
     */
    fun continueAfterBudget(
        runId: RunId,
        extraSteps: Int = IterationBudget.DEFAULT_CONTINUE_STEPS,
    ): ToolContinuation {
        val active = activeRuns.values.firstOrNull { it.run.id == runId } ?: return ToolContinuation.UNKNOWN_RUN
        if (active.state != RunState.AWAITING_CONTINUE) return ToolContinuation.NOT_WAITING_FOR_TOOL
        active.budget.extend(extraSteps)
        active.started.set(false)
        active.state = RunState.STREAMING
        val job = scope.launch(start = CoroutineStart.LAZY) { runStream(active) }
        active.job = job
        publishOverlay(active, RunState.STREAMING)
        job.start()
        return ToolContinuation.ACCEPTED
    }

    /**
     * Retries a terminal Run by reusing its durable user message. Provider/model/system/history fall
     * back to the last generation of that conversation, so `retry(runId)` alone works while the
     * process still holds the configuration. Returns null when the Run's user message cannot be
     * resolved; never appends a second user message.
     */
    suspend fun retry(
        runId: RunId,
        previousUserMessage: Message? = null,
        provider: LlmProvider? = null,
        credential: ProviderCredential = ProviderCredential(""),
        modelId: ModelId? = null,
        history: List<Message> = emptyList(),
        systemPrompt: String? = null,
        options: GenerationOptions = GenerationOptions(),
    ): SendResult? {
        val run = store.findRun(runId)
        val userMessage = previousUserMessage
            ?: run?.let { store.findMessage(it.userMessageId) }
            ?: return null
        if (activeRuns[userMessage.conversationId] != null) return SendResult.RejectedBusy
        val cached = lastGeneration[userMessage.conversationId]
        val useCachedConfig = provider == null && modelId == null
        val effectiveHistory = when {
            history.isNotEmpty() -> history
            cached != null -> cached.history
            else -> listOf(userMessage)
        }
        return regenerate(
            previousUserMessage = userMessage,
            provider = provider ?: cached?.provider,
            credential = if (useCachedConfig) cached?.credential ?: credential else credential,
            modelId = modelId ?: cached?.modelId,
            history = effectiveHistory,
            systemPrompt = systemPrompt ?: cached?.systemPrompt,
            options = if (options == GenerationOptions()) cached?.options ?: options else options,
        )
    }

    /**
     * Regenerates an answer for an existing durable user message. Deliberately does not append a user
     * message: retry/regenerate must never duplicate the user's turn.
     */
    suspend fun regenerate(
        previousUserMessage: Message,
        provider: LlmProvider?,
        credential: ProviderCredential,
        modelId: ModelId?,
        history: List<Message>,
        systemPrompt: String? = null,
        options: GenerationOptions = GenerationOptions(),
    ): SendResult {
        if (provider == null) return SendResult.RejectedNoProvider
        if (modelId == null) return SendResult.RejectedNoModel
        val conversationId = previousUserMessage.conversationId
        if (activeRuns[conversationId] != null) return SendResult.RejectedBusy
        val effectiveHistory = history.ifEmpty { listOf(previousUserMessage) }
        val now = clock()
        val assistantId = MessageId(newId())
        val run = Run(
            id = RunId(newId()),
            conversationId = conversationId,
            userMessageId = previousUserMessage.id,
            assistantMessageId = assistantId,
            providerId = provider.id,
            modelId = modelId,
            state = RunState.PENDING,
            startedAtEpochMs = now,
        )
        store.beginRun(
            run,
            Message(
                id = assistantId,
                conversationId = conversationId,
                parentMessageId = previousUserMessage.id,
                branchId = previousUserMessage.branchId,
                role = MessageRole.ASSISTANT,
                content = "",
                createdAtEpochMs = now,
                runId = run.id,
            ),
        )
        val active = ActiveRun(
            run = run,
            job = null,
            buffer = StringBuilder(),
            thinking = StringBuilder(),
            provider = provider,
            credential = credential,
            modelId = modelId,
            systemPrompt = systemPrompt,
            history = effectiveHistory,
            options = options,
            checkpoints = newCheckpointWriter(),
            budget = IterationBudget(options.iterationBudgetSteps),
            // Regenerating replays the durable text turn; attachments are not re-sent yet.
        )
        lastGeneration[conversationId] = GenerationSnapshot(
            provider = provider,
            credential = credential,
            modelId = modelId,
            systemPrompt = systemPrompt,
            history = effectiveHistory,
            options = options,
        )
        start(active)
        return SendResult.Accepted(run.id, previousUserMessage.id)
    }

    /**
     * Restores turns that were queued when the process died. Call once after
     * [recoverInterruptedRuns], with the provider configuration this session resolved, because
     * adapters and credentials are never persisted. When the conversation is idle the oldest
     * restored turn is admitted immediately; the rest keep their original FIFO order. [historyFor]
     * rebuilds the branch history of each turn from the durable messages (see selectedBranch).
     */
    suspend fun restoreQueuedTurns(
        conversationId: ConversationId,
        provider: LlmProvider?,
        credential: ProviderCredential,
        modelId: ModelId?,
        systemPrompt: String? = null,
        options: GenerationOptions = GenerationOptions(),
        historyFor: suspend (QueuedTurnRecord) -> List<Message> = { emptyList() },
    ): Int {
        if (provider == null) return 0
        if (modelId == null) return 0
        val alreadyQueued = queues[conversationId]?.map { it.clientId }?.toSet() ?: emptySet()
        val records = store.queuedTurns(conversationId).filterNot { it.clientId in alreadyQueued }
        if (records.isEmpty()) return 0
        val queue = queues.getOrPut(conversationId) { ArrayDeque() }
        val idle = activeRuns[conversationId] == null
        // Snapshot every history before admitting the first turn: admission writes the user row and
        // the blank assistant placeholder durably, which must not leak into a later restored turn.
        val histories = records.map { historyFor(it) }
        records.forEachIndexed { index, record ->
            if (index == 0 && idle) {
                val admitted = try {
                    admitDirect(
                        conversationId = conversationId,
                        text = record.text,
                        provider = provider,
                        credential = credential,
                        modelId = modelId,
                        systemPrompt = systemPrompt,
                        history = histories[index],
                        options = options,
                        parentMessageId = record.parentMessageId,
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (admitted is SendResult.Accepted) {
                    store.removeQueuedTurn(record.clientId)
                } else {
                    queue.addLast(
                        QueuedSend(
                            clientId = record.clientId,
                            conversationId = conversationId,
                            text = record.text,
                            parentMessageId = record.parentMessageId,
                            provider = provider,
                            credential = credential,
                            modelId = modelId,
                            systemPrompt = systemPrompt,
                            history = histories[index],
                            options = options,
                        ),
                    )
                }
            } else {
                queue.addLast(
                    QueuedSend(
                        clientId = record.clientId,
                        conversationId = conversationId,
                        text = record.text,
                        parentMessageId = record.parentMessageId,
                        provider = provider,
                        credential = credential,
                        modelId = modelId,
                        systemPrompt = systemPrompt,
                        history = histories[index],
                        options = options,
                    ),
                )
            }
        }
        if (queue.isEmpty()) queues.remove(conversationId)
        publishSendState(conversationId) { it.copy(queued = queueSnapshot(conversationId)) }
        return records.size
    }

    companion object {
        /** Bounded so a stuck conversation cannot grow memory without limit. */
        const val MAX_QUEUED_SENDS = 32

        /** Synthetic tool_result written when Stop arrives before a requested tool could run. */
        const val STOPPED_TOOL_OUTPUT: String = "cancelled by the user before this tool ran"
    }
}
