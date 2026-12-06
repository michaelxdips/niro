package com.niro.chat.ui.compare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.data.compare.CompareLaneState
import com.niro.chat.data.compare.CompareLaneStatus
import com.niro.chat.data.compare.CompareState
import com.niro.chat.ui.components.NiroBadge
import com.niro.chat.ui.components.NiroCard
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroHSpace
import com.niro.chat.ui.components.NiroSectionTitle
import com.niro.chat.ui.components.NiroSlidingPillBar
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion

/**
 * Route for the comparison screen. The navigation graph lives in the composition root, so the only
 * shared thing is the string: one definition, no drift between navigate and registration.
 */
object NiroCompareRoutes {
    const val COMPARE = "compare"
}

/** The two things a comparison screen can do. Both are real: picking continues, cancel stops. */
class CompareActions(
    val pickWinner: (String) -> Unit = {},
    val cancel: () -> Unit = {},
)

/**
 * Side by side model comparison.
 *
 * A tablet gets two panes in one row; a phone gets one pane with a chip row to switch, because two
 * 15sp answer columns at 320dp are unreadable. Both layouts render the same [CompareLaneState], so a
 * failed side shows its error in place while the other keeps streaming.
 *
 * The pick control is enabled only for a lane that actually completed, and once a winner is recorded
 * the pane says so instead of offering the same button again.
 */
@Composable
fun CompareScreen(
    state: CompareState,
    actions: CompareActions,
    modifier: Modifier = Modifier,
    embeddedInScroll: Boolean = false,
) {
    BoxWithConstraints(
        modifier = modifier
            .then(if (embeddedInScroll) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .padding(if (embeddedInScroll) NiroSpacing.none else NiroSpacing.screenMarginSettings)
            .testTag("compare.screen"),
    ) {
        // Two columns need roughly four fifths of the reading column; below that the phone layout
        // with a pill bar is the honest option, not a squeezed 300dp column.
        val sideBySide = maxWidth >= NiroSpacing.contentMaxWidth * 0.8f
        Column(if (embeddedInScroll) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    NiroSectionTitle(stringResource(R.string.niro_nav_compare_models))
                    Text(
                        text = localizedCompareSummary(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg).niroLiveRegion(),
                    )
                }
                if (!state.isFinished && state.lanes.isNotEmpty()) {
                    NiroTextButton(text = stringResource(R.string.niro_compare_stop_both), onClick = actions.cancel)
                }
            }
            NiroVSpace(NiroSpacing.md)
            if (state.lanes.isEmpty()) {
                NiroEmptyState(
                    title = stringResource(R.string.niro_compare_empty_title),
                    description = stringResource(R.string.niro_compare_empty_desc),
                )
                return@Column
            }
            if (sideBySide) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (embeddedInScroll) Modifier else Modifier.weight(1f)),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                ) {
                    state.lanes.forEach { lane ->
                        ComparePane(
                            lane = lane,
                            selected = state.winnerLaneId == lane.id,
                            canPick = state.canPickWinner(lane.id),
                            onPick = actions.pickWinner,
                            embeddedInScroll = embeddedInScroll,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                var visibleId by rememberSaveable { mutableStateOf(state.lanes.first().id) }
                if (state.lanes.none { it.id == visibleId }) visibleId = state.lanes.first().id
                val visibleLane = state.lanes.first { it.id == visibleId }
                NiroSlidingPillBar(
                    options = state.lanes,
                    selected = visibleLane,
                    label = { lane -> lane.label },
                    onSelect = { lane -> visibleId = lane.id },
                    scrollable = true,
                    itemTestTag = { lane -> "compare.tab.${lane.id}" },
                )
                NiroVSpace(NiroSpacing.sm)
                ComparePane(
                    lane = visibleLane,
                    selected = state.winnerLaneId == visibleLane.id,
                    canPick = state.canPickWinner(visibleLane.id),
                    onPick = actions.pickWinner,
                    embeddedInScroll = embeddedInScroll,
                    modifier = if (embeddedInScroll) Modifier.fillMaxWidth() else Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ComparePane(
    lane: CompareLaneState,
    selected: Boolean,
    canPick: Boolean,
    onPick: (String) -> Unit,
    embeddedInScroll: Boolean = false,
    modifier: Modifier = Modifier,
) {
    NiroCard(
        modifier = modifier
            .then(if (embeddedInScroll) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
            .testTag("compare.pane.${lane.id}"),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = lane.label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            NiroBadge(text = localizedStatusLabel(lane))
        }
        Text(
            text = "${lane.providerId} / ${lane.modelId}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        NiroVSpace(NiroSpacing.sm)
        Column(
            modifier = if (embeddedInScroll) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            },
        ) {
            Text(
                text = lane.text.ifEmpty { localizedPlaceholder(lane) },
                style = MaterialTheme.typography.bodyMedium,
                color = if (lane.status == CompareLaneStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            lane.errorKind?.let { kind ->
                NiroVSpace(NiroSpacing.sm)
                Text(
                    text = localizedErrorLine(kind, lane.retryable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.niroLiveRegion(),
                )
            }
        }
        NiroVSpace(NiroSpacing.sm)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = localizedUsageLabel(lane),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            NiroHSpace(NiroSpacing.sm)
            if (selected) {
                NiroBadge(text = stringResource(R.string.niro_projects_selected))
            } else {
                NiroTonalButton(
                    text = localizedPickLabel(lane),
                    onClick = { onPick(lane.id) },
                    enabled = canPick,
                    modifier = Modifier.testTag("compare.pick.${lane.id}"),
                )
            }
        }
    }
}

/** One sentence for the header: never claims both sides are fine when one is not. */
internal fun compareSummary(state: CompareState): String = when {
    state.lanes.isEmpty() -> "No lanes"
    !state.isFinished -> "Streaming. The first answer can be read while the other side finishes."
    state.isFinished && state.anyCompleted -> "Every side finished. Pick the answer to keep."
    else -> "Every side failed. Nothing to pick."
}

@Composable
private fun localizedCompareSummary(state: CompareState): String = when {
    state.committingLaneId != null -> stringResource(R.string.niro_compare_winner_saving)
    state.winnerLaneId != null -> stringResource(R.string.niro_compare_winner_saved)
    state.lanes.isEmpty() -> stringResource(R.string.niro_compare_summary_none)
    !state.isFinished -> stringResource(R.string.niro_compare_summary_streaming)
    state.anyCompleted -> stringResource(R.string.niro_compare_summary_finished)
    else -> stringResource(R.string.niro_compare_summary_no_answer)
}

internal fun statusLabel(lane: CompareLaneState): String = when (lane.status) {
    CompareLaneStatus.PENDING -> "Waiting"
    CompareLaneStatus.STREAMING -> "Streaming"
    CompareLaneStatus.COMPLETED -> "Complete"
    CompareLaneStatus.FAILED -> "Failed"
    CompareLaneStatus.CANCELLED -> "Stopped"
}

@Composable
private fun localizedStatusLabel(lane: CompareLaneState): String = when (lane.status) {
    CompareLaneStatus.PENDING -> stringResource(R.string.niro_compare_status_pending)
    CompareLaneStatus.STREAMING -> stringResource(R.string.niro_compare_status_streaming)
    CompareLaneStatus.COMPLETED -> stringResource(R.string.niro_compare_status_complete)
    CompareLaneStatus.FAILED -> stringResource(R.string.niro_chat_outcome_failed)
    CompareLaneStatus.CANCELLED -> stringResource(R.string.niro_chat_outcome_stopped)
}

internal fun errorLine(kind: String, retryable: Boolean?): String = when (retryable) {
    true -> "Error: $kind. Retrying may work."
    false -> "Error: $kind. Retrying will not help."
    null -> "Error: $kind"
}

@Composable
private fun localizedErrorLine(kind: String, retryable: Boolean?): String = when (retryable) {
    true -> stringResource(R.string.niro_compare_error_retry, kind)
    false -> stringResource(R.string.niro_compare_error_no_retry, kind)
    null -> stringResource(R.string.niro_compare_error_plain, kind)
}

internal fun usageLabel(lane: CompareLaneState): String {
    val input = lane.inputTokens
    val output = lane.outputTokens
    return if (input == null || output == null) "" else "$input in / $output out"
}

@Composable
private fun localizedUsageLabel(lane: CompareLaneState): String {
    val input = lane.inputTokens
    val output = lane.outputTokens
    return if (input == null || output == null) "" else stringResource(R.string.niro_compare_usage, input, output)
}

internal fun placeholder(lane: CompareLaneState): String = when (lane.status) {
    CompareLaneStatus.PENDING -> "Waiting to start..."
    CompareLaneStatus.STREAMING -> "Waiting for the first token..."
    CompareLaneStatus.CANCELLED -> "Stopped before an answer arrived."
    else -> ""
}

@Composable
private fun localizedPlaceholder(lane: CompareLaneState): String = when (lane.status) {
    CompareLaneStatus.PENDING -> stringResource(R.string.niro_compare_waiting_start)
    CompareLaneStatus.STREAMING -> stringResource(R.string.niro_compare_waiting_token)
    CompareLaneStatus.CANCELLED -> stringResource(R.string.niro_compare_stopped_early)
    else -> ""
}

/** Names the lane, so "continue" cannot be mistaken for the other pane's answer. */
internal fun pickLabel(lane: CompareLaneState): String = "Continue with ${lane.label}"

@Composable
private fun localizedPickLabel(lane: CompareLaneState): String =
    stringResource(R.string.niro_compare_continue_with, lane.label)
