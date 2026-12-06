package com.niro.chat.ui.components

import com.niro.chat.ui.theme.NiroSpacing
import com.niro.core.presentation.SendState

/** Presentation only: QUEUED can still own a live run even though SendState.isBusy is false. */
internal fun composerBusy(state: SendState, hasOverlay: Boolean): Boolean =
    hasOverlay || state.isBusy || state.activeRunId != null

/** Below the full header/field/control budget, combine navigation and input into one row. */
internal fun useCompactComposer(availableHeightDp: Float): Boolean =
    availableHeightDp < NiroSpacing.composerViewportReserve.value + NiroSpacing.minTouchTarget.value

/**
 * Design finding D5: a composer offers one primary action, never two.
 *
 * Before this policy the busy state drew a queue circle *and* a stop circle side by side, both filled,
 * which asks the user to choose between two primary actions on every keystroke. The state now decides:
 * idle sends, busy with a draft queues, busy with an empty draft stops. Queue stays reachable while a
 * run is live, but it is the secondary control at that moment, not a second primary.
 */
enum class ComposerPrimaryAction {
    SEND,
    QUEUE,
    STOP,
}

internal fun composerPrimaryAction(
    state: SendState,
    hasOverlay: Boolean,
    hasDraft: Boolean,
    enabled: Boolean,
): ComposerPrimaryAction = composerPrimaryAction(composerBusy(state, hasOverlay), hasDraft, enabled)

/**
 * Boolean overload for the composer card, which already resolved [composerBusy] for its own layout.
 * Both overloads must keep the same answer, which is why this one owns the table and the state
 * overload only converts.
 */
internal fun composerPrimaryAction(
    busy: Boolean,
    hasDraft: Boolean,
    enabled: Boolean,
): ComposerPrimaryAction = when {
    !busy -> ComposerPrimaryAction.SEND
    hasDraft && enabled -> ComposerPrimaryAction.QUEUE
    else -> ComposerPrimaryAction.STOP
}

/** The secondary control is Stop while queueing, and absent otherwise. */
internal fun composerSecondaryStopVisible(action: ComposerPrimaryAction): Boolean =
    action == ComposerPrimaryAction.QUEUE

/** Budget comes from measured constraints after bottom insets, never device coordinates. */
internal fun composerInputMaxHeight(availableHeightDp: Float, expanded: Boolean): Float {
    val cap = if (expanded) NiroSpacing.composerExpandedMaxHeight else NiroSpacing.composerCollapsedMaxHeight
    return (availableHeightDp - NiroSpacing.composerViewportReserve.value)
        .coerceIn(NiroSpacing.minTouchTarget.value, cap.value)
}
