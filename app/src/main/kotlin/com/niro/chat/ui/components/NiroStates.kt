package com.niro.chat.ui.components

import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion

/** Indeterminate progress with a required label (a bare spinner is not accessible). */
@Composable
fun NiroLoading(
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (NiroMotion.reduceMotion) {
            CircularProgressIndicator(
                progress = { FlagshipAlpha.reducedMotionProgress },
                modifier = Modifier.size(Wave8ComponentSpacing.loadingSpinnerSize),
                strokeWidth = Wave8ComponentSpacing.loadingSpinnerStrokeWidth,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(Wave8ComponentSpacing.loadingSpinnerSize),
                strokeWidth = Wave8ComponentSpacing.loadingSpinnerStrokeWidth,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.width(NiroSpacing.md))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Three pulsing dots. The only infinite animation in the app. */
@Composable
fun NiroStreamingIndicator(
    label: String? = null,
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
) {
    val resolvedLabel = label ?: stringResource(R.string.niro_chat_generating)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = resolvedLabel },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Wave8ComponentSpacing.typingDotGap),
    ) {
        if (NiroMotion.reduceMotion) {
            Box(Modifier.size(Wave8ComponentSpacing.typingDotSize).clip(CircleShape).background(color))
        } else {
            val transition = rememberInfiniteTransition(label = "typingDots")
            repeat(3) { index -> NiroTypingDot(index = index, transition = transition, color = color) }
        }
    }
}

@Composable
private fun NiroTypingDot(
    index: Int,
    transition: InfiniteTransition,
    color: androidx.compose.ui.graphics.Color,
) {
    val dotAlpha by transition.animateFloat(
        initialValue = FlagshipAlpha.typingDotMinAlpha,
        targetValue = FlagshipAlpha.opaque,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = NiroMotion.typingDotPeriodMs,
                delayMillis = index * NiroMotion.typingDotPhaseMs,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "typingDotAlpha$index",
    )
    Box(
        Modifier
            .size(Wave8ComponentSpacing.typingDotSize)
            // Draw-phase deferral (skills/jetpack-compose-performance: animation.md §1A): the animated
            // read happens inside graphicsLayer, so ticks never recompose this composable.
            .graphicsLayer { alpha = dotAlpha }
            .clip(CircleShape)
            .background(color),
    )
}

/** Centred empty state: sculpted tonal medallion, balanced headline, supporting line, and optional action. */
@Composable
fun NiroEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.xxl),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = FlagshipSpacing.emptyStateMaxWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
        ) {
            if (icon != null) {
                val medallionShape = RoundedCornerShape(FlagshipSpacing.emptyMedallionCorner)
                Box(
                    modifier = Modifier
                        .size(FlagshipSpacing.emptyMedallionSize)
                        .clip(medallionShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer, medallionShape)
                        .niroHairline(medallionShape, alpha = FlagshipAlpha.borderSubtle),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(FlagshipSpacing.emptyMedallionGlyph),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            action?.invoke()
        }
    }
}

/**
 * Inline error surface: icon **and** container **and** optional retry, so the state is never
 * communicated by colour alone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NiroErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .niroLiveRegion()
            .clip(NiroShapeTokens.card)
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(NiroSpacing.supportingGlyph),
        )
        Spacer(Modifier.width(NiroSpacing.md))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
        )
        if (onRetry != null || onDismiss != null) {
            Spacer(Modifier.width(NiroSpacing.sm))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRetry != null) {
                    NiroIconButton(
                        icon = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.niro_common_retry),
                        onClick = onRetry,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                if (onDismiss != null) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_common_dismiss),
                        onClick = onDismiss,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}
