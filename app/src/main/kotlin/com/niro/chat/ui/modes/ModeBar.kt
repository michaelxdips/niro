package com.niro.chat.ui.modes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.data.modes.ComposerMode
import com.niro.chat.data.modes.ModeSelection
import com.niro.chat.data.modes.ThinkingEffort
import com.niro.chat.data.usage.ContextOccupancy
import com.niro.chat.data.usage.ModelPricing
import com.niro.chat.data.usage.UsageSnapshot
import com.niro.chat.data.usage.costUsd
import com.niro.chat.data.usage.formatCostUsd
import com.niro.chat.ui.components.NiroBottomSheet
import com.niro.chat.ui.components.NiroSheetOption
import com.niro.chat.ui.components.NiroSlidingPillBar
import com.niro.chat.ui.components.NiroTactileSlider
import com.niro.chat.ui.components.SliderPresetOption
import com.niro.chat.ui.components.formatTokenCount
import com.niro.chat.ui.components.niroPressScale
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import kotlin.math.roundToInt

/** Reasoning effort selector is always reachable across every response mode. */
@Suppress("UNUSED_PARAMETER")
fun shouldShowEffortControl(mode: ComposerMode): Boolean = true

/** True when the turn has real usage numbers worth surfacing on the canvas. */
fun hasVisibleUsageSnapshot(snapshot: UsageSnapshot?): Boolean = snapshot?.lastRequest != null

/**
 * Pure policy: switches the 4-tab horizontal mode strip to a single readable selector pill + sheet
 * when horizontal space cannot display all 4 modes cleanly (e.g. `360dp` or `660dp` at 200% font).
 */
internal fun shouldUseCompactModePicker(availableWidthDp: Float, fontScale: Float): Boolean =
    (fontScale >= 1.5f && availableWidthDp < 520f) || availableWidthDp < 340f

/**
 * Flagship sliding-pill response mode selector.
 *
 * Centers [NiroSlidingPillBar] cleanly across the active reading column while Reasoning Effort lives
 * permanently inside the Composer action bar below so both stay balanced on phone and tablet widths.
 * Falls back to a single high-legibility selector pill + bottom sheet when font scaling narrows the strip.
 */
@Composable
fun ModeBar(
    selection: ModeSelection,
    onModeChange: (ComposerMode) -> Unit,
    @Suppress("UNUSED_PARAMETER") onEffortChange: (ThinkingEffort) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val active = selection.composerMode
    val density = LocalDensity.current
    var pickerSheetOpen by rememberSaveable { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.modes"),
        contentAlignment = Alignment.Center,
    ) {
        if (!shouldUseCompactModePicker(maxWidth.value, density.fontScale)) {
            NiroSlidingPillBar(
                options = ComposerMode.ordered,
                selected = active,
                label = { it.localizedLabel() },
                icon = { it.icon() },
                onSelect = onModeChange,
                scrollable = true,
                itemContentDescription = { mode -> "${mode.localizedLabel()}. ${mode.localizedDescription()}" },
                itemTestTag = { mode -> "chat.mode.${mode.id}" },
            )
        } else {
            val activeLabel = active.localizedLabel()
            val pickerDesc = stringResource(R.string.niro_mode_picker_desc, activeLabel)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                modifier = Modifier
                    .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                    .niroPressScale()
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, NiroShapeTokens.pill)
                    .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                    .niroFocusRing(NiroShapeTokens.pill)
                    .clickable(role = Role.Button) { pickerSheetOpen = true }
                    .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                    .testTag("chat.mode.picker")
                    .semantics(mergeDescendants = true) {
                        contentDescription = pickerDesc
                        stateDescription = activeLabel
                        selected = true
                    },
            ) {
                Icon(
                    imageVector = active.icon(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                )
                Text(
                    text = activeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                )
            }
        }
    }

    if (pickerSheetOpen) {
        NiroBottomSheet(
            onDismissRequest = { pickerSheetOpen = false },
            title = stringResource(R.string.niro_mode_picker_title),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                    .testTag("chat.mode.sheet"),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                ComposerMode.ordered.forEach { mode ->
                    val isSelected = mode == active
                    val label = mode.localizedLabel()
                    NiroSheetOption(
                        text = label,
                        supporting = mode.localizedDescription(),
                        leadingIcon = mode.icon(),
                        selected = isSelected,
                        onClick = {
                            onModeChange(mode)
                            pickerSheetOpen = false
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                            .testTag("chat.mode.${mode.id}")
                            .semantics { selected = isSelected },
                    )
                }
            }
        }
    }
}

/** Tactile 5-detent Thinking Effort slider bottom sheet (Minimal..Max) with live description and haptic ticks. */
@Composable
fun ThinkingEffortSheet(
    effort: ThinkingEffort,
    onSelectEffort: (ThinkingEffort) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val stops = ThinkingEffort.ordered
    val selectedIndex = stops.indexOf(effort).coerceAtLeast(0)
    NiroBottomSheet(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.niro_effort_sheet_title),
        subtitle = stringResource(R.string.niro_effort_sheet_subtitle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            NiroTactileSlider(
                title = stringResource(R.string.niro_effort_sheet_title),
                supporting = effort.localizedDescription(),
                valueLabel = effort.localizedLabel(),
                value = selectedIndex.toFloat(),
                onValueChange = { raw ->
                    val nextIndex = raw.roundToInt().coerceIn(0, stops.lastIndex)
                    val nextEffort = stops[nextIndex]
                    if (nextEffort != effort) {
                        onSelectEffort(nextEffort)
                    }
                },
                valueRange = 0f..stops.lastIndex.toFloat(),
                steps = (stops.size - 2).coerceAtLeast(0),
                presets = stops.mapIndexed { index, option ->
                    SliderPresetOption(
                        label = option.localizedLabel(),
                        value = index.toFloat(),
                        testTag = "chat.effort.${option.id}",
                    )
                },
                sliderTestTag = "chat.effort.slider",
            )
        }
    }
}

/**
 * Context use against a known window.
 */
@Composable
fun ContextOccupancyBar(occupancy: ContextOccupancy, modifier: Modifier = Modifier) {
    val label = when {
        occupancy.known -> stringResource(
            R.string.niro_context_known_desc,
            occupancy.percent ?: 0,
            formatTokenCount(occupancy.usedTokens),
            formatTokenCount(occupancy.windowTokens ?: 0),
        )
        else -> stringResource(R.string.niro_context_unknown_desc)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = label }
            .testTag("chat.context"),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.niro_context_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(NiroSpacing.sm))
            Text(
                text = when {
                    occupancy.known && occupancy.windowTokens != null ->
                        "${formatTokenCount(occupancy.usedTokens)} / ${formatTokenCount(occupancy.windowTokens)}"
                    occupancy.usedTokens > 0 -> stringResource(R.string.niro_context_used, formatTokenCount(occupancy.usedTokens))
                    else -> stringResource(R.string.niro_context_not_reported)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (occupancy.percent != null) {
                Text(
                    text = "${occupancy.percent}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(NiroSpacing.xs))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(Wave8ComponentSpacing.contextProgressHeight)
                .clip(RoundedCornerShape(NiroSpacing.xs))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            val fraction = occupancy.fraction
            if (fraction != null && fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(Wave8ComponentSpacing.contextProgressHeight)
                        .clip(RoundedCornerShape(NiroSpacing.xs))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

/**
 * Quiet token and cost readout for one turn.
 *
 * Stays completely absent on an idle empty chat so the composer never gets cluttered with placeholder
 * copy, appearing smoothly only once real usage metrics arrive from the provider.
 */
@Composable
fun TokenCostHud(
    snapshot: UsageSnapshot?,
    pricing: ModelPricing?,
    modifier: Modifier = Modifier,
    showEmptyState: Boolean = false,
) {
    val last = snapshot?.lastRequest
    if (last == null && !showEmptyState) return
    val cost = costUsd(last, pricing)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.usage"),
    ) {
        Text(
            text = if (last == null) {
                stringResource(R.string.niro_tokens_waiting)
            } else {
                buildString {
                    append(
                        stringResource(
                            R.string.niro_tokens_counts,
                            formatTokenCount(last.inputTokens),
                            formatTokenCount(last.outputTokens),
                        ),
                    )
                    if (cost != null) {
                        append(" · ")
                        append(stringResource(R.string.niro_tokens_cost_estimate, formatCostUsd(cost)))
                    }
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (snapshot != null && snapshot.requests > 1) {
            Text(
                text = stringResource(
                    R.string.niro_tokens_run,
                    formatTokenCount(snapshot.runTotalTokens),
                    snapshot.requests,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showEmptyState && last != null && cost == null && pricing == null) {
            Text(
                text = stringResource(R.string.niro_tokens_cost_missing),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ComposerMode.localizedLabel(): String = stringResource(
    when (this) {
        ComposerMode.FAST -> R.string.niro_mode_fast
        ComposerMode.THINKING -> R.string.niro_mode_thinking
        ComposerMode.RESEARCH -> R.string.niro_mode_research
        ComposerMode.AGENT -> R.string.niro_mode_agent
    },
)

@Composable
internal fun ComposerMode.localizedDescription(): String = stringResource(
    when (this) {
        ComposerMode.FAST -> R.string.niro_mode_fast_desc
        ComposerMode.THINKING -> R.string.niro_mode_thinking_desc
        ComposerMode.RESEARCH -> R.string.niro_mode_research_desc
        ComposerMode.AGENT -> R.string.niro_mode_agent_desc
    },
)

@Composable
internal fun ComposerMode.icon(): ImageVector = when (this) {
    ComposerMode.FAST -> Icons.Filled.Speed
    ComposerMode.THINKING -> Icons.Filled.Psychology
    ComposerMode.RESEARCH -> Icons.Filled.TravelExplore
    ComposerMode.AGENT -> Icons.Filled.Build
}

@Composable
internal fun ThinkingEffort.localizedLabel(): String = stringResource(
    when (this) {
        ThinkingEffort.MINIMAL -> R.string.niro_effort_minimal
        ThinkingEffort.LOW -> R.string.niro_effort_low
        ThinkingEffort.MEDIUM -> R.string.niro_effort_medium
        ThinkingEffort.HIGH -> R.string.niro_effort_high
        ThinkingEffort.MAX -> R.string.niro_effort_max
    },
)

@Composable
internal fun ThinkingEffort.localizedDescription(): String = stringResource(
    when (this) {
        ThinkingEffort.MINIMAL -> R.string.niro_effort_minimal_desc
        ThinkingEffort.LOW -> R.string.niro_effort_low_desc
        ThinkingEffort.MEDIUM -> R.string.niro_effort_medium_desc
        ThinkingEffort.HIGH -> R.string.niro_effort_high_desc
        ThinkingEffort.MAX -> R.string.niro_effort_max_desc
    },
)
