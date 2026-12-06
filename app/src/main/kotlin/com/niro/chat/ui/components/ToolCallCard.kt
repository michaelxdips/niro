package com.niro.chat.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.delay

/**
 * A tool call in the transcript: name, status, one-line arguments, and an expandable body holding the
 * full arguments and output.
 *
 * Stateless by contract, expansion is owned by the caller ([expanded] + [onToggleExpanded]), so a
 * lazy transcript can keep expansion in its own saved state and this card stays previewable/testable.
 * Error is signalled by the chip text *and* an icon + "Error output" label, never by colour alone.
 */
@Composable
fun ToolCallCard(
    call: ToolCallDisplayModel,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val targetRotation = if (expanded) 180f else 0f
    val animatedRotation by animateFloatAsState(
        targetValue = targetRotation,
        animationSpec = NiroMotion.spatialFast(),
        label = "toolChevron",
    )
    val chevronRotation = if (NiroMotion.reduceMotion) targetRotation else animatedRotation
    NiroCard(
        modifier = modifier
            .animateContentSize(animationSpec = NiroMotion.sizeSpring())
            .testTag("toolcall.card"),
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                .clip(NiroShapeTokens.field)
                .niroFocusRing(NiroShapeTokens.field)
                .clickable(role = Role.Button, onClick = onToggleExpanded),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = call.toolName.ifBlank { stringResource(R.string.niro_tool_card_fallback_name) },
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (call.durationLabel != null) {
                Spacer(Modifier.width(NiroSpacing.xs))
                Text(
                    text = call.durationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(NiroSpacing.sm))
            ToolCallStatusChip(state = call.state)
        }

        Spacer(Modifier.height(NiroSpacing.sm))
        Text(
            text = call.argumentSummary,
            style = NiroTypography.toolOutput,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("toolcall.summary"),
        )

        val toggleDesc = if (expanded) {
            stringResource(R.string.niro_tool_card_hide_desc, call.toolName)
        } else {
            stringResource(R.string.niro_tool_card_show_desc, call.toolName)
        }
        val toggleState = stringResource(if (expanded) R.string.niro_nav_expanded else R.string.niro_nav_collapsed)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            NiroTextButton(
                text = stringResource(if (expanded) R.string.niro_tool_card_hide_details else R.string.niro_tool_card_details),
                onClick = onToggleExpanded,
                modifier = Modifier
                    .semantics {
                        contentDescription = toggleDesc
                        stateDescription = toggleState
                    }
                    .testTag("toolcall.toggle"),
            )
            Icon(
                imageVector = Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(FlagshipSpacing.actionRowGlyphSize)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(NiroMotion.effectsQuick()),
            exit = fadeOut(NiroMotion.effectsQuick()),
        ) {
            Column {
                Spacer(Modifier.height(NiroSpacing.xs))
                ToolCallDetails(
                    argumentsJson = call.argumentsJson,
                    output = call.output,
                    isError = call.status == ToolCallStatus.FAILED,
                )
            }
        }
    }
}

/** Status pill. The word carries the state; the container tint only reinforces it. */
@Composable
fun ToolCallStatusChip(
    status: ToolCallStatus,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(
        when (status) {
            ToolCallStatus.RUNNING -> R.string.niro_tool_card_status_running
            ToolCallStatus.DONE -> R.string.niro_tool_card_status_done
            ToolCallStatus.FAILED -> R.string.niro_tool_card_status_failed
        },
    )
    val container = when (status) {
        ToolCallStatus.RUNNING -> MaterialTheme.colorScheme.secondaryContainer
        ToolCallStatus.DONE -> MaterialTheme.colorScheme.primaryContainer
        ToolCallStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (status) {
        ToolCallStatus.RUNNING -> MaterialTheme.colorScheme.onSecondaryContainer
        ToolCallStatus.DONE -> MaterialTheme.colorScheme.onPrimaryContainer
        ToolCallStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
    }

    Row(
        modifier = modifier
            .clip(NiroShapeTokens.chip)
            .background(container)
            .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (status == ToolCallStatus.FAILED) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(NiroSpacing.md),
            )
            Spacer(Modifier.width(NiroSpacing.xs))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 1,
        )
    }
}

/**
 * Card chip driven by [ToolCardState].
 *
 * A denial is painted on the neutral surface with the word DENIED, because nothing broke: the gate
 * worked. Only a real failure earns the error colour and the warning glyph. The running call keeps
 * the same look as before and is labelled RUNNING, so a live row cannot be mistaken for a closed one.
 */
@Composable
fun ToolCallStatusChip(
    state: ToolCardState,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(
        when (state) {
            ToolCardState.LIVE_RUNNING -> R.string.niro_tool_card_status_running
            ToolCardState.DONE -> R.string.niro_tool_card_status_done
            ToolCardState.DENIED -> R.string.niro_tool_card_status_denied
            ToolCardState.FAILED -> R.string.niro_tool_card_status_failed
        },
    )
    val container = when (state) {
        ToolCardState.LIVE_RUNNING -> MaterialTheme.colorScheme.secondaryContainer
        ToolCardState.DONE -> MaterialTheme.colorScheme.primaryContainer
        ToolCardState.DENIED -> MaterialTheme.colorScheme.surfaceContainerHigh
        ToolCardState.FAILED -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (state) {
        ToolCardState.LIVE_RUNNING -> MaterialTheme.colorScheme.onSecondaryContainer
        ToolCardState.DONE -> MaterialTheme.colorScheme.onPrimaryContainer
        ToolCardState.DENIED -> MaterialTheme.colorScheme.onSurfaceVariant
        ToolCardState.FAILED -> MaterialTheme.colorScheme.onErrorContainer
    }

    Row(
        modifier = modifier
            .niroLiveRegion()
            .clip(NiroShapeTokens.chip)
            .background(container)
            .niroTonalShimmer(active = state == ToolCardState.LIVE_RUNNING, shape = NiroShapeTokens.chip)
            .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state == ToolCardState.LIVE_RUNNING) {
            if (NiroMotion.reduceMotion) {
                CircularProgressIndicator(
                    progress = { FlagshipAlpha.reducedMotionProgress },
                    modifier = Modifier.size(FlagshipSpacing.thinkingSpinnerSize),
                    strokeWidth = FlagshipSpacing.thinkingSpinnerStroke,
                    color = content,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(FlagshipSpacing.thinkingSpinnerSize),
                    strokeWidth = FlagshipSpacing.thinkingSpinnerStroke,
                    color = content,
                )
            }
            Spacer(Modifier.width(NiroSpacing.xs))
        } else if (state == ToolCardState.FAILED) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(NiroSpacing.md),
            )
            Spacer(Modifier.width(NiroSpacing.xs))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 1,
        )
    }
}

/**
 * Expanded payload: full arguments, then the full output, inside one scroll region bounded by
 * [Wave8ComponentSpacing.toolCallDetailsMaxHeight]. An error result gets its own `errorContainer` surface, a warning glyph
 * and the words "Error output", so a monochrome screenshot still distinguishes it from success.
 */
@Composable
fun ToolCallDetails(
    argumentsJson: String,
    output: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val haptic = rememberNiroHaptics()
    var copiedOutput by remember(output) { mutableStateOf(false) }
    LaunchedEffect(copiedOutput) {
        if (copiedOutput) {
            delay(NiroMotion.copyFeedbackMs)
            copiedOutput = false
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = Wave8ComponentSpacing.toolCallDetailsMaxHeight)
            .verticalScroll(rememberScrollState())
            .testTag("toolcall.details"),
    ) {
        Text(
            text = stringResource(R.string.niro_tool_confirm_arguments),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(NiroSpacing.xs))
        SelectionContainer {
            Text(
                text = argumentsJson.ifBlank { stringResource(R.string.niro_tool_card_no_arguments) },
                style = NiroTypography.toolOutput,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(NiroSpacing.md))
        if (isError) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NiroShapeTokens.field)
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(NiroSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(NiroSpacing.supportingGlyph),
                    )
                    Spacer(Modifier.width(NiroSpacing.xs))
                    Text(
                        text = stringResource(R.string.niro_tool_card_error_output),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    if (output.isNotBlank()) {
                        val copyDesc = stringResource(
                            if (copiedOutput) R.string.niro_chat_copied_inline else R.string.niro_tool_card_copy_output,
                        )
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(output))
                                haptic(NiroHapticKind.CONFIRM)
                                copiedOutput = true
                            },
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = NiroSpacing.minTouchTarget,
                                    minHeight = NiroSpacing.minTouchTarget,
                                )
                                .niroPressScale()
                                .niroFocusRing(CircleShape)
                                .then(if (copiedOutput) Modifier.niroLiveRegion() else Modifier)
                                .semantics { contentDescription = copyDesc },
                        ) {
                            AnimatedContent(
                                targetState = copiedOutput,
                                transitionSpec = {
                                    (fadeIn(NiroMotion.effectsQuick()) + scaleIn(animationSpec = NiroMotion.spatialFast())) togetherWith
                                        (fadeOut(NiroMotion.effectsQuick()) + scaleOut(animationSpec = NiroMotion.spatialFast()))
                                },
                                label = "toolErrorOutputCopy",
                            ) { copied ->
                                Icon(
                                    imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(NiroSpacing.xs))
                SelectionContainer {
                    Text(
                        text = output.ifBlank { stringResource(R.string.niro_tool_card_no_output) },
                        style = NiroTypography.toolOutput,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.niro_tool_card_output),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (output.isNotBlank()) {
                    val copyDesc = stringResource(if (copiedOutput) R.string.niro_chat_copied_inline else R.string.niro_tool_card_copy_output)
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(output))
                            haptic(NiroHapticKind.CONFIRM)
                            copiedOutput = true
                        },
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = NiroSpacing.minTouchTarget,
                                minHeight = NiroSpacing.minTouchTarget,
                            )
                            .niroPressScale()
                            .niroFocusRing(CircleShape)
                            .then(if (copiedOutput) Modifier.niroLiveRegion() else Modifier)
                            .semantics { contentDescription = copyDesc },
                    ) {
                        AnimatedContent(
                            targetState = copiedOutput,
                            transitionSpec = {
                                (fadeIn(NiroMotion.effectsQuick()) + scaleIn(animationSpec = NiroMotion.spatialFast())) togetherWith
                                    (fadeOut(NiroMotion.effectsQuick()) + scaleOut(animationSpec = NiroMotion.spatialFast()))
                            },
                            label = "toolOutputCopy",
                        ) { copied ->
                            Icon(
                                imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = null,
                                tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(NiroSpacing.xs))
            SelectionContainer {
                Text(
                    text = output.ifBlank { stringResource(R.string.niro_tool_card_no_output) },
                    style = NiroTypography.toolOutput,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
