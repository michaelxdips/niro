package com.niro.chat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.rememberNiroShimmerPhase
import kotlinx.coroutines.coroutineScope

/**
 * Responsive spring press-scale micro-interaction drawn strictly in the graphics layer.
 *
 * Uses pass-through pointer observation so clickables on the same or child nodes still receive all
 * touch events normally, and collapses cleanly to a no-op when [NiroMotion.reduceMotion] is true.
 */
fun Modifier.niroPressScale(
    enabled: Boolean = true,
    strong: Boolean = false,
): Modifier = composed {
    if (!enabled || NiroMotion.reduceMotion) return@composed this
    var pressed by remember { mutableStateOf(false) }
    val targetScale = if (!pressed) {
        FlagshipAlpha.normalScale
    } else if (strong) {
        FlagshipAlpha.pressScaleStrong
    } else {
        FlagshipAlpha.pressScale
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = NiroMotion.spatialFast(),
        label = "niroPressScale",
    )
    this
        .pointerInput(enabled) {
            coroutineScope {
                while (true) {
                    awaitPointerEventScope {
                        awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        waitForUpOrCancellation()
                        pressed = false
                    }
                }
            }
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/**
 * Dose-capped tonal shimmer overlay for live thinking or running tool activity pills.
 *
 * Respects [NiroMotion.reduceMotion] and renders purely in the draw phase without recomposing children.
 */
@Composable
fun Modifier.niroTonalShimmer(
    active: Boolean,
    shape: Shape = NiroShapeTokens.pill,
): Modifier {
    if (!active || NiroMotion.reduceMotion) return this
    val phase = rememberNiroShimmerPhase(active = true)
    if (phase < FlagshipAlpha.transparent) return this
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = FlagshipAlpha.shimmerPeak)
    val clear = highlight.copy(alpha = FlagshipAlpha.shimmerBase)
    return this.drawWithContent {
        drawContent()
        val widthPx = FlagshipSpacing.shimmerWidthDp.toPx()
        val travel = size.width + widthPx * 2f
        val startX = -widthPx + travel * phase
        val brush = Brush.linearGradient(
            colors = listOf(clear, highlight, clear),
            start = Offset(startX, FlagshipAlpha.transparent),
            end = Offset(startX + widthPx, size.height),
        )
        when (val outline = shape.createOutline(size, layoutDirection, this)) {
            is Outline.Rectangle -> drawRect(brush = brush)
            is Outline.Rounded -> {
                val path = Path().apply { addRoundRect(outline.roundRect) }
                clipPath(path) { drawRect(brush = brush) }
            }
            is Outline.Generic -> clipPath(outline.path) { drawRect(brush = brush) }
        }
    }
}

/**
 * Soft edge gradient scrim behind floating top bar or bottom composer so scrolling prose dissolves
 * smoothly underneath without needing distracting heavy shadows.
 */
fun Modifier.niroEdgeScrim(
    canvasColor: Color,
    topToBottom: Boolean,
): Modifier = this.drawBehind {
    val start = canvasColor.copy(alpha = FlagshipAlpha.scrimSoft)
    val mid = canvasColor.copy(alpha = FlagshipAlpha.scrimMid)
    val end = canvasColor.copy(alpha = FlagshipAlpha.scrimTransparent)
    val colors = if (topToBottom) listOf(start, mid, end) else listOf(end, mid, start)
    drawRect(brush = Brush.verticalGradient(colors = colors))
}
