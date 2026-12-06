package com.niro.chat.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import kotlin.math.roundToInt

/**
 * Tactile Material 3 single-choice segmented selector for compact option groups (2-4 items).
 */
@Composable
fun <T> NiroSegmentedSelector(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    icon: (@Composable (T) -> ImageVector?)? = null,
    enabled: Boolean = true,
    itemContentDescription: (@Composable (T) -> String)? = null,
    itemTestTag: ((T) -> String)? = null,
) {
    val haptic = rememberNiroHaptics()
    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = FlagshipSpacing.segmentedMinHeight),
    ) {
        options.forEachIndexed { index, option ->
            val isSelected = option == selected
            val itemLabel = label(option)
            val glyph = icon?.invoke(option)
            val semanticsDesc = itemContentDescription?.invoke(option)
            SegmentedButton(
                selected = isSelected,
                onClick = {
                    if (!isSelected) {
                        haptic(NiroHapticKind.MODE_SWITCH)
                    }
                    onSelect(option)
                },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    activeBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.borderMedium),
                    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.borderSubtle),
                ),
                icon = {
                    if (glyph != null) {
                        Icon(
                            imageVector = glyph,
                            contentDescription = null,
                            modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                        )
                    } else {
                        SegmentedButtonDefaults.Icon(active = isSelected)
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                    .then(
                        if (semanticsDesc != null) {
                            Modifier.semantics { contentDescription = semanticsDesc }
                        } else {
                            Modifier
                        },
                    )
                    .then(if (itemTestTag != null) Modifier.testTag(itemTestTag(option)) else Modifier),
            ) {
                Text(
                    text = itemLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private data class PillSlotBounds(
    val leftPx: Float,
    val widthPx: Float,
    val heightPx: Float,
)

/**
 * Capsule tab/mode selector whose active indicator pill glides smoothly behind the selected item
 * with spring physics ([NiroMotion.spatialFast]) and collapses cleanly when [NiroMotion.reduceMotion]
 * is enabled. Supports both compact scrollable rows and wide toolbars.
 */
@Composable
fun <T> NiroSlidingPillBar(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    icon: (@Composable (T) -> ImageVector?)? = null,
    scrollable: Boolean = true,
    compact: Boolean = false,
    itemContentDescription: (@Composable (T) -> String)? = null,
    itemTestTag: ((T) -> String)? = null,
) {
    val haptic = rememberNiroHaptics()
    val density = LocalDensity.current
    val boundsByIndex = remember(options.size) { mutableStateMapOf<Int, PillSlotBounds>() }
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val activeBounds = boundsByIndex[selectedIndex]

    val targetOffsetDp = with(density) { (activeBounds?.leftPx ?: 0f).toDp() }
    val targetWidthDp = with(density) { (activeBounds?.widthPx ?: 0f).toDp() }
    val targetHeightDp = with(density) { (activeBounds?.heightPx ?: 0f).toDp() }

    val indicatorX by animateDpAsState(
        targetValue = targetOffsetDp,
        animationSpec = NiroMotion.spatialFast(),
        label = "slidingPillX",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = targetWidthDp,
        animationSpec = NiroMotion.spatialFast(),
        label = "slidingPillWidth",
    )

    val containerModifier = modifier
        .clip(NiroShapeTokens.pill)
        .background(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = FlagshipAlpha.pillTrackAlpha),
            shape = NiroShapeTokens.pill,
        )
        .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
        .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
        .padding(FlagshipSpacing.slidingPillPadding)

    val slotSpacing = if (compact) NiroSpacing.none else NiroSpacing.xs
    val slotMinHeight = if (compact) FlagshipSpacing.livePanelTabMinHeight else NiroSpacing.minTouchTarget
    val slotHPad = if (compact) FlagshipSpacing.livePanelTabHorizontalPad else NiroSpacing.md
    val slotVPad = if (compact) FlagshipSpacing.livePanelTabVerticalPad else NiroSpacing.sm
    val labelStyle = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge

    Box(modifier = containerModifier) {
        if (activeBounds != null && targetWidthDp > FlagshipSpacing.zeroDp) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(x = indicatorX.roundToPx(), y = 0) }
                    .width(indicatorWidth)
                    .height(targetHeightDp)
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(slotSpacing),
        ) {
            options.forEachIndexed { index, option ->
                val isSelected = option == selected
                val text = label(option)
                val glyph = icon?.invoke(option)
                val semanticsDesc = itemContentDescription?.invoke(option)
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = NiroMotion.effectsQuick(),
                    label = "slidingPillContentColor",
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            val size: IntSize = coords.size
                            val pos = coords.positionInParent()
                            boundsByIndex[index] = PillSlotBounds(
                                leftPx = pos.x,
                                widthPx = size.width.toFloat(),
                                heightPx = size.height.toFloat(),
                            )
                        }
                        .defaultMinSize(minHeight = slotMinHeight)
                        .clip(NiroShapeTokens.pill)
                        .niroFocusRing(NiroShapeTokens.pill)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = {
                                if (!isSelected) haptic(NiroHapticKind.MODE_SWITCH)
                                onSelect(option)
                            },
                        )
                        .padding(horizontal = slotHPad, vertical = slotVPad)
                        .then(
                            if (semanticsDesc != null) {
                                Modifier.semantics { contentDescription = semanticsDesc }
                            } else {
                                Modifier
                            },
                        )
                        .then(if (itemTestTag != null) Modifier.testTag(itemTestTag(option)) else Modifier),
                ) {
                    if (glyph != null) {
                        Icon(
                            imageVector = glyph,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                        )
                        Spacer(Modifier.width(NiroSpacing.xs))
                    }
                    Text(
                        text = text,
                        style = labelStyle,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
