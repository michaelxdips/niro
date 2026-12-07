package com.niro.chat.data.compare

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * One side of a comparison: the adapter, the model it should answer with, and that provider's
 * credential. The credential travels with the lane, so two providers with two keys never share one.
 */
data class CompareLane(
    val id: String,
    val label: String,
    val provider: LlmProvider,
    val modelId: ModelId,
    val credential: ProviderCredential,
)

enum class CompareLaneStatus {
    PENDING,
    STREAMING,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

/** Everything one pane needs, and everything the winner hand-off needs. */
data class CompareLaneState(
    val id: String,
    val label: String,
    val providerId: String,
    val modelId: String,
    val status: CompareLaneStatus = CompareLaneStatus.PENDING,
    val text: String = "",
    val reasoning: String = "",
    val errorKind: String? = null,
    val retryable: Boolean? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
) {
    val isPickable: Boolean get() = status == CompareLaneStatus.COMPLETED && text.isNotBlank()

    internal fun toWinner() = CompareWinner(id, providerId, modelId, text)
}

data class CompareState(
    val lanes: List<CompareLaneState>,
    val winnerLaneId: String? = null,
    val committingLaneId: String? = null,
) {
    fun lane(id: String): CompareLaneState? = lanes.firstOrNull { it.id == id }

    val isFinished: Boolean get() = lanes.isNotEmpty() && lanes.all { it.status.isTerminal }

    val anyCompleted: Boolean get() = lanes.any { it.isPickable }

    val winner: CompareWinner? get() = winnerLaneId?.let { lane(it)?.toWinner() }

    fun canPickWinner(id: String): Boolean =
        committingLaneId == null && winnerLaneId == null && lane(id)?.isPickable == true
}

/** The side the user chose, ready to be stored as the assistant message of the conversation. */
data class CompareWinner(
    val laneId: String,
    val providerId: String,
    val modelId: String,
    val text: String,
)

internal class CompareDestinationUnavailable : IllegalStateException()

internal suspend fun <T : Any> requireCompareDestination(
    conversationId: String?,
    findConversation: suspend (String) -> T?,
): T {
    val id = conversationId?.takeIf { it.isNotBlank() } ?: throw CompareDestinationUnavailable()
    return findConversation(id) ?: throw CompareDestinationUnavailable()
}

/**
 * Runs one prompt against several providers at once.
 *
 * Each lane is a child of a [supervisorScope], so one side failing (an error event or a thrown
 * exception) cancels nothing: the other pane keeps streaming and the user still gets an answer to
 * compare against. Cancellation is different from failure, it stops every lane, and [cancel] marks
 * the unfinished lanes synchronously so the UI never has to wait for a coroutine to notice.
 *
 * The service holds no Android type and no database: it streams into [state] and hands the winning
 * text back through [CompareSession.beginWinnerCommit], which the caller persists as the assistant message.
 */
class MultiModelCompare(private val scope: CoroutineScope) {

    fun compare(lanes: List<CompareLane>, baseRequest: GenerationRequest): CompareSession {
        require(lanes.size >= 2) { "a comparison needs at least two lanes" }
        require(lanes.map { it.id }.distinct().size == lanes.size) { "lane ids must be unique" }
        return CompareSession(scope, lanes, baseRequest)
    }
}

class CompareSession internal constructor(
    scope: CoroutineScope,
    private val lanes: List<CompareLane>,
    private val baseRequest: GenerationRequest,
) {

    private val _state = MutableStateFlow(
        CompareState(
            lanes = lanes.map { lane ->
                CompareLaneState(
                    id = lane.id,
                    label = lane.label,
                    providerId = lane.provider.id.value,
                    modelId = lane.modelId.value,
                )
            },
        ),
    )
    val state: StateFlow<CompareState> = _state.asStateFlow()

    private val finished = CompletableDeferred<Unit>()

    private val job: Job = scope.launch {
        supervisorScope {
            lanes.forEach { lane -> launch { stream(lane) } }
        }
    }

    init {
        // Completes on success, failure and cancellation, including a scope that was already
        // cancelled before launch ran the body at all, so await() can never hang.
        job.invokeOnCompletion { finished.complete(Unit) }
    }

    suspend fun await() = finished.await()

    /**
     * Stops every lane. Lanes that already reached a terminal state keep it; the rest become
     * CANCELLED immediately, not when the coroutine gets around to observing the cancellation.
     */
    fun cancel() {
        updateAll { lane ->
            if (lane.status.isTerminal) lane else lane.copy(status = CompareLaneStatus.CANCELLED)
        }
        job.cancel()
    }

    /** Reserves the single write across all lanes before the caller can suspend. */
    internal fun beginWinnerCommit(laneId: String): CompareWinner? {
        while (true) {
            val current = _state.value
            if (!current.canPickWinner(laneId)) return null
            val lane = current.lane(laneId) ?: return null
            if (_state.compareAndSet(current, current.copy(committingLaneId = laneId))) {
                return lane.toWinner()
            }
        }
    }

    /** Only the owner of the reservation calls this, after its write succeeds or fails. */
    internal fun finishWinnerCommit(winner: CompareWinner, saved: Boolean) {
        _state.update { current ->
            if (current.committingLaneId != winner.laneId) current
            else current.copy(
                committingLaneId = null,
                winnerLaneId = if (saved) winner.laneId else null,
            )
        }
    }

    private suspend fun stream(lane: CompareLane) {
        updateLane(lane.id) { it.copy(status = CompareLaneStatus.STREAMING) }
        var terminal = false
        try {
            lane.provider.stream(baseRequest.copy(modelId = lane.modelId), lane.credential).collect { event ->
                when (event) {
                    is StreamEvent.TextDelta -> updateLane(lane.id) { state ->
                        if (state.status == CompareLaneStatus.STREAMING) {
                            state.copy(text = state.text + event.text)
                        } else {
                            state
                        }
                    }
                    is StreamEvent.ReasoningDelta -> updateLane(lane.id) { state ->
                        if (state.status == CompareLaneStatus.STREAMING) {
                            state.copy(reasoning = state.reasoning + event.text)
                        } else {
                            state
                        }
                    }
                    is StreamEvent.Usage -> updateLane(lane.id) {
                        it.copy(inputTokens = event.inputTokens, outputTokens = event.outputTokens)
                    }
                    is StreamEvent.Completed -> {
                        terminal = true
                        updateLane(lane.id) { it.copy(status = CompareLaneStatus.COMPLETED) }
                    }
                    is StreamEvent.Failed -> {
                        terminal = true
                        updateLane(lane.id) {
                            it.copy(
                                status = CompareLaneStatus.FAILED,
                                errorKind = event.error::class.simpleName ?: "GenerationError",
                                retryable = event.error.retryable,
                            )
                        }
                    }
                    // Compare sends no tools, so a tool call has nothing to run here. Its text, if
                    // any, already arrived as deltas; ignoring the request keeps the pane honest
                    // instead of pretending a round trip happened.
                    is StreamEvent.ToolCallRequested, is StreamEvent.ReasoningSignature -> Unit
                }
            }
            if (!terminal) {
                updateLane(lane.id) {
                    it.copy(status = CompareLaneStatus.FAILED, errorKind = "IncompleteStream", retryable = true)
                }
            }
        } catch (cancelled: CancellationException) {
            updateLane(lane.id) {
                if (it.status.isTerminal) it else it.copy(status = CompareLaneStatus.CANCELLED)
            }
            throw cancelled
        } catch (error: Throwable) {
            updateLane(lane.id) {
                it.copy(
                    status = CompareLaneStatus.FAILED,
                    errorKind = error::class.simpleName ?: "error",
                    retryable = false,
                )
            }
        }
    }

    private fun updateLane(id: String, transform: (CompareLaneState) -> CompareLaneState) {
        _state.update { current ->
            current.copy(lanes = current.lanes.map { lane -> if (lane.id == id) transform(lane) else lane })
        }
    }

    private fun updateAll(transform: (CompareLaneState) -> CompareLaneState) {
        _state.update { current -> current.copy(lanes = current.lanes.map(transform)) }
    }
}
