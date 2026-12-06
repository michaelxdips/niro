package com.niro.core.presentation

import com.niro.core.model.RunId

/**
 * What the composer/send affordance must show for one conversation. A single immutable state instead
 * of scattered booleans, so the UI cannot render "busy" and "queued" from two disagreeing sources.
 */
enum class SendPhase {
    /** Nothing submitted: the input holds a draft. */
    DRAFT,

    /** The engine accepted a turn and is about to open the stream. */
    ACCEPTED,

    /** The conversation was busy; the turn waits in FIFO order and nothing is persisted yet. */
    QUEUED,

    /** The Run exists durably; the provider request is being prepared. */
    PREPARING,
    STREAMING,
    COMPLETED,

    /** Stop settled the Run; partial text, if any, stays durable. */
    STOPPED,
    FAILED,

    /**
     * The Run is live but out of iteration budget. Nothing is settled: the UI offers Continue, and
     * [com.niro.core.presentation.GenerationEngine.continueAfterBudget] grants more steps.
     */
    AWAITING_CONTINUE,
}

/** One turn waiting behind the active Run. [position] is 1-based and follows FIFO order. */
data class QueuedTurn(val position: Int, val text: String)

data class SendState(
    val phase: SendPhase = SendPhase.DRAFT,
    val activeRunId: RunId? = null,
    val queued: List<QueuedTurn> = emptyList(),
    val error: String? = null,
) {
    val isBusy: Boolean
        get() = phase == SendPhase.ACCEPTED || phase == SendPhase.PREPARING ||
            phase == SendPhase.STREAMING || phase == SendPhase.AWAITING_CONTINUE

    /** The Run is parked on its budget; the composer must offer Continue, not Send. */
    val awaitingContinue: Boolean get() = phase == SendPhase.AWAITING_CONTINUE

    val queuedCount: Int get() = queued.size

    /** 1-based positions the UI shows next to the queued drafts. */
    val queuePositions: List<Int> get() = queued.map { it.position }
}
