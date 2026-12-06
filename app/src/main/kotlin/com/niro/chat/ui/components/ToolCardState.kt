package com.niro.chat.ui.components

import com.niro.core.tools.ToolExecutor

/**
 * Card state for one tool call, separate from [ToolCallStatus] while the card composable still
 * switches on the old enum. Two states the old three-value enum could not express:
 *
 * - [LIVE_RUNNING] is the call the turn is executing right now. It is drawn with motion, so it must
 *   not be confused with a closed row that merely recorded no end time.
 * - [DENIED] is a policy decision, not a failure: nothing broke, the harness declined. Painting it
 *   with the error colour would tell the user something went wrong when the gate worked.
 */
enum class ToolCardState {
    /** Requested and still executing in this turn. */
    LIVE_RUNNING,

    /** Finished with a non-error result. */
    DONE,

    /** Refused by policy or by the user; nothing was executed. */
    DENIED,

    /** Executed or attempted and failed. */
    FAILED,
    ;

    /** Only a real failure deserves the error surface. */
    val isFailure: Boolean get() = this == FAILED
}

/**
 * Derives the card state from the persisted/live call. Denial output is produced by the gate, so it
 * is matched exactly (or by the confirmation refusal prefix) rather than by a loose substring that a
 * tool could return by accident.
 */
fun ToolCallInput.toCardState(): ToolCardState = when {
    endedAtEpochMs <= 0L -> ToolCardState.LIVE_RUNNING
    isError && isPolicyDenial(output) -> ToolCardState.DENIED
    isError -> ToolCardState.FAILED
    else -> ToolCardState.DONE
}

/** True when [output] is the harness refusing, not a tool failing. */
fun isPolicyDenial(output: String): Boolean {
    val text = output.trim()
    return text == ToolExecutor.DENIED_OUTPUT || text.startsWith(CONFIRMATION_REFUSED_PREFIX)
}

private const val CONFIRMATION_REFUSED_PREFIX = "confirmation not granted"
