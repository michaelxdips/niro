package com.niro.chat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.tool.builtin.CompactCapsule
import com.niro.tool.builtin.SubagentCard

/**
 * The compaction that shaped the current request, as a row the reader can open.
 *
 * Compaction used to be invisible: the request silently carried fewer turns than the transcript, so
 * a model answer could contradict history the user could still see. The row names the counts and
 * holds the exact summary text the provider received, which is the only honest way to show it.
 */
@Composable
fun CompactCapsuleRow(
    capsule: CompactCapsule,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(capsule.id) { mutableStateOf(false) }
    NiroCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.compactCapsule"),
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        val expandedState = stringResource(R.string.niro_nav_expanded)
        val collapsedState = stringResource(R.string.niro_nav_collapsed)
        val hideCapsuleDesc = stringResource(R.string.niro_context_compacted_hide)
        val showCapsuleDesc = stringResource(R.string.niro_context_compacted_show)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Compress,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NiroSpacing.supportingGlyph),
            )
            Spacer(Modifier.width(NiroSpacing.xs))
            Text(
                text = stringResource(R.string.niro_context_compacted_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            NiroTextButton(
                text = stringResource(if (expanded) R.string.niro_common_hide else R.string.niro_common_show),
                onClick = { expanded = !expanded },
                modifier = Modifier
                    .semantics {
                        contentDescription = if (expanded) hideCapsuleDesc else showCapsuleDesc
                        stateDescription = if (expanded) expandedState else collapsedState
                    }
                    .testTag("chat.compactCapsule.toggle"),
            )
        }
        Text(
            text = stringResource(
                R.string.niro_context_compacted_counts,
                capsule.prunedMessageCount,
                capsule.prunedToolOutputs,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("chat.compactCapsule.counts"),
        )
        if (expanded) {
            Spacer(Modifier.height(NiroSpacing.xs))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = FlagshipSpacing.capsuleMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text = capsule.text,
                        style = NiroTypography.toolOutput,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag("chat.compactCapsule.body"),
                    )
                }
            }
        }
    }
}

/**
 * A retrieval downgrade, stated in words.
 *
 * Keyword-only results are still results, but they are not a hybrid answer. The row exists so the
 * user is told which half of the retrieval ran, instead of reading a keyword match as a semantic one.
 */
@Composable
fun ContextNoteRow(
    note: String,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val resolvedLabel = label ?: stringResource(R.string.niro_context_retrieval_fallback)
    NiroCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.contextNote"),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NiroSpacing.supportingGlyph),
            )
            Spacer(Modifier.width(NiroSpacing.xs))
            Text(
                text = resolvedLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Which model the turn went to and why. Text only: the reason is the point, not a badge. */
@Composable
fun RoutingReasonRow(
    reason: String,
    modifier: Modifier = Modifier,
) {
    NiroCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.routingReason"),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.SwapHoriz,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NiroSpacing.supportingGlyph),
            )
            Spacer(Modifier.width(NiroSpacing.xs))
            Text(
                text = stringResource(R.string.niro_context_model_routing),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One depth-1 subagent in the transcript: the task, the status, how much of the step budget was
 * spent, every step with the tool it ran and whether it failed, and the summary that came back.
 *
 * Collapsed by default because a subagent is bookkeeping; expanded it is the evidence behind the
 * summary, which is the only way a reader can judge it.
 */
@Composable
fun SubagentCardView(
    card: SubagentCard,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(card.title) { mutableStateOf(false) }
    val failedStatus = card.status.contains("fail", ignoreCase = true) ||
        card.status.contains("error", ignoreCase = true)
    val expandedState = stringResource(R.string.niro_nav_expanded)
    val collapsedState = stringResource(R.string.niro_nav_collapsed)
    val hideStepsDesc = stringResource(R.string.niro_subagent_hide_steps_desc)
    val showStepsDesc = stringResource(R.string.niro_subagent_show_steps_desc)
    NiroCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.subagentCard"),
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = card.title.ifBlank { stringResource(R.string.niro_subagent_default_title) },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(NiroSpacing.sm))
            NiroBadge(
                text = statusLabel(card.status),
                containerColor = if (failedStatus) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                contentColor = if (failedStatus) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            )
        }
        Text(
            text = stringResource(R.string.niro_subagent_steps_used, card.stepsUsed, card.budget),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("chat.subagentCard.budget"),
        )
        card.answer?.takeIf { it.isNotBlank() }?.let { answer ->
            Spacer(Modifier.height(NiroSpacing.xs))
            Text(
                text = answer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("chat.subagentCard.answer"),
            )
        }
        NiroTextButton(
            text = stringResource(if (expanded) R.string.niro_subagent_hide_steps else R.string.niro_subagent_show_steps),
            onClick = { expanded = !expanded },
            modifier = Modifier
                .semantics {
                    contentDescription = if (expanded) hideStepsDesc else showStepsDesc
                    stateDescription = if (expanded) expandedState else collapsedState
                }
                .testTag("chat.subagentCard.toggle"),
        )
        if (expanded) {
            if (card.steps.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_subagent_no_steps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                card.steps.forEach { step ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Wave8ComponentSpacing.subagentStepVerticalPadding)
                            .testTag("chat.subagentCard.step.${step.index}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${step.index}. ${step.toolName}",
                            style = NiroTypography.toolOutput,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(
                                if (step.isError) R.string.niro_subagent_step_error else R.string.niro_subagent_step_ok,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (step.isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}

/** `budget_exhausted` reads as BUDGET EXHAUSTED; the wire value stays the runtime's. */
private fun statusLabel(status: String): String = status.replace('_', ' ').uppercase()
