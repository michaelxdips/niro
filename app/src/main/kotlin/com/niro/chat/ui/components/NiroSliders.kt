package com.niro.chat.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Quick-select preset option rendered beneath a tactile slider. */
data class SliderPresetOption<T>(
    val label: String,
    val value: T,
    val testTag: String? = null,
)

/** Pure, JVM-testable slider mappings for Generation parameters. */
object GenerationSliderModel {
    const val MIN_TEMP = 0f
    const val MAX_TEMP = 2f
    const val TEMP_STEPS = 39 // 0.00 to 2.00 in 0.05 increments = 41 stops -> 39 interior ticks

    val tokenStops: List<Int> = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072)

    fun snapTemperature(raw: Float): Double {
        val clamped = raw.coerceIn(MIN_TEMP, MAX_TEMP)
        val stepped = (clamped * 20f).roundToInt() / 20.0
        return stepped.coerceIn(0.0, 2.0)
    }

    fun formatTemperature(value: Double): String = String.format(Locale.US, "%.2f", value)

    fun indexForMaxTokens(tokens: Int): Int {
        var bestIndex = 0
        var bestDiff = Int.MAX_VALUE
        tokenStops.forEachIndexed { index, stop ->
            val diff = abs(stop - tokens)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIndex = index
            }
        }
        return bestIndex
    }

    fun maxTokensForIndex(index: Int): Int =
        tokenStops[index.coerceIn(0, tokenStops.lastIndex)]

    fun formatTokenStep(tokens: Int): String = if (tokens >= 1024 && tokens % 1024 == 0) {
        "${tokens / 1024}K"
    } else {
        tokens.toString()
    }
}

/** Pure, JVM-testable slider mappings for Scheduled Auto-Backup intervals and retention. */
object BackupSliderModel {
    val intervalHourStops: List<Int> = listOf(6, 12, 24, 48, 72, 168)
    const val MIN_KEEP_COPIES = 1
    const val MAX_KEEP_COPIES = 20

    fun indexForIntervalHours(hours: Int): Int {
        var bestIndex = 0
        var bestDiff = Int.MAX_VALUE
        intervalHourStops.forEachIndexed { index, stop ->
            val diff = abs(stop - hours)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIndex = index
            }
        }
        return bestIndex
    }

    fun intervalHoursForIndex(index: Int): Int =
        intervalHourStops[index.coerceIn(0, intervalHourStops.lastIndex)]

    fun snapKeepCopies(raw: Float): Int =
        raw.roundToInt().coerceIn(MIN_KEEP_COPIES, MAX_KEEP_COPIES)
}

/**
 * Tactile Material 3 slider with animated value readout badge, step-change haptic detents, and
 * optional quick preset chips.
 */
@Composable
fun NiroTactileSlider(
    title: String,
    valueLabel: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    presets: List<SliderPresetOption<Float>> = emptyList(),
    sliderTestTag: String? = null,
) {
    val haptic = rememberNiroHaptics()
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(Float.MIN_VALUE)
    val buckets = (steps + 1).coerceAtLeast(1)
    fun bucketFor(v: Float): Int = (((v - valueRange.start) / span) * buckets).roundToInt()
    var lastBucket by remember(valueRange, steps) { mutableIntStateOf(bucketFor(value)) }
    LaunchedEffect(value) {
        lastBucket = bucketFor(value)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = FlagshipAlpha.disabledContent)
                    },
                )
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .widthIn(min = FlagshipSpacing.sliderBadgeMinWidth)
                    .clip(NiroShapeTokens.pill)
                    .background(
                        if (enabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                    )
                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = valueLabel,
                    transitionSpec = {
                        fadeIn(NiroMotion.effectsQuick()) togetherWith fadeOut(NiroMotion.effectsQuick())
                    },
                    label = "sliderBadgeValue",
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(Modifier.height(NiroSpacing.xs))

        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = { next ->
                val nextBucket = bucketFor(next)
                if (nextBucket != lastBucket) {
                    lastBucket = nextBucket
                    haptic(NiroHapticKind.TICK)
                }
                onValueChange(next)
            },
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                activeTickColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = FlagshipAlpha.borderStrong),
                inactiveTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = FlagshipAlpha.sliderInactiveTickAlpha,
                ),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                .niroFocusRing(NiroShapeTokens.field, enabled = enabled)
                .semantics { stateDescription = valueLabel }
                .then(if (sliderTestTag != null) Modifier.testTag(sliderTestTag) else Modifier),
        )

        if (presets.isNotEmpty()) {
            Spacer(Modifier.height(NiroSpacing.xs))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                presets.forEach { preset ->
                    val selected = bucketFor(preset.value) == bucketFor(value)
                    val chipContainer = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = FlagshipSpacing.sliderPresetChipHeight)
                            .niroPressScale(enabled = enabled)
                            .niroFocusRing(NiroShapeTokens.field, enabled = enabled)
                            .clip(NiroShapeTokens.field)
                            .background(chipContainer)
                            .then(
                                if (selected) {
                                    Modifier
                                } else {
                                    Modifier.niroControlBorder(
                                        shape = NiroShapeTokens.field,
                                        fill = chipContainer,
                                    )
                                },
                            )
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                            ) {
                                haptic(NiroHapticKind.MODE_SWITCH)
                                lastBucket = bucketFor(preset.value)
                                onValueChange(preset.value)
                                onValueChangeFinished?.invoke()
                            }
                            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                            .then(if (preset.testTag != null) Modifier.testTag(preset.testTag) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
