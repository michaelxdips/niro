package com.niro.chat.ui.theme

import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Non-text contrast tokens (WCAG 1.4.11) and the focus indicator (WCAG 2.4.11).
 *
 * The audit measured a 10% primary state layer as the only focus signal: 1.17:1, invisible to anyone
 * who is not staring at the screen. A state layer tints a control; it does not mark it, so this file
 * replaces it with a real ring and gives control outlines a measured floor.
 *
 * Every ratio below is computed by [NiroContrast] from the shipped palettes, and
 * `NiroContrastTest` re-measures them, so a palette edit that drops a control below 3:1 fails the
 * build instead of failing a user.
 */
object NiroFocusRing {

    /** Ring thickness on each side of the control edge. WCAG asks for at least 2dp. */
    val width: Dp = 2.dp

    /** Minimum non-text contrast for a focus indicator. */
    const val minRatio = 3f

    /** Light ring: #1F5D45. 7.34:1 on the canvas, 7.01:1 on surfaceContainerLow. */
    val light: Color = NiroLight.primary

    /** Dark ring: #8AD3B4. 10.61:1 on the canvas, 9.82:1 on surfaceContainerLow. */
    val dark: Color = NiroDark.primary
}

/**
 * Control boundary token for fields and the composer edge.
 *
 * Before: `outlineVariant` washed to 50%/40% alpha, i.e. 1.29:1 for a field and 1.24:1 for the
 * composer, technically a border, practically a smudge. After: the same hue at full strength,
 * 4.07:1 on surfaceContainerLow and 4.26:1 on the canvas (dark: 5.39:1 / 5.82:1).
 */
object NiroControlEdge {

    /** Minimum non-text contrast for a UI component boundary. */
    const val minRatio = 3f

    val width: Dp = 1.dp

    val light: Color = NiroLight.outline

    val dark: Color = NiroDark.outline
}

/**
 * 2dp focus ring, drawn as three concentric bands on the control's own outline: a 2dp ring, a 2dp
 * surface gap, then the control edge. The gap is what makes the ring readable on every fill, a
 * single-colour ring cannot reach 3:1 against both a near-white canvas and a primary-filled button,
 * because those two require opposite directions of luminance.
 *
 * Nothing is remeasured when focus arrives: the bands are drawn inside and just outside the existing
 * bounds, so focus never shifts layout, and the ring survives a clipping ancestor as a 2dp inner band.
 */
@Composable
fun Modifier.niroFocusRing(
    shape: Shape = RectangleShape,
    enabled: Boolean = true,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val ring = MaterialTheme.colorScheme.primary
    val gap = MaterialTheme.colorScheme.surface
    val ringWidth = NiroFocusRing.width
    if (!enabled) return this
    return this
        .onFocusChanged { focused = it.hasFocus }
        .then(
            if (!focused) {
                Modifier
            } else {
                Modifier.drawWithContent {
                    drawContent()
                    val outline = shape.createOutline(size, layoutDirection, this)
                    val px = ringWidth.toPx()
                    drawOutline(outline, ring, style = Stroke(width = px * 3f))
                    drawOutline(outline, gap, style = Stroke(width = px))
                }
            },
        )
}

/** Edge for an interactive container that must read as a control, not as a decorative hairline. */
@Composable
fun Modifier.niroControlEdge(shape: Shape): Modifier = this
    .clip(shape)
    .border(NiroControlEdge.width, MaterialTheme.colorScheme.outline, shape)

/** Composer edge contrast is measured against both its fill and the surrounding canvas. */
@Composable
fun Modifier.niroComposerEdge(shape: Shape): Modifier = this
    .clip(shape)
    .border(NiroControlEdge.width, NiroComposerColors.outline(MaterialTheme.colorScheme), shape)

/**
 * Announce a surface as a polite live region. Use it on text that reports state (an error, a
 * one-shot status), never on streaming output: a region that changes on every token is noise, while
 * a region that changes on a state transition is the announcement.
 */
fun Modifier.niroLiveRegion(): Modifier = this.semantics {
    liveRegion = LiveRegionMode.Polite
}

/** WCAG 2.1 relative luminance and contrast ratio, kept pure so the gate test can measure tokens. */
object NiroContrast {

    fun luminance(color: Color): Float {
        fun channel(value: Float): Float =
            if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

        return 0.2126f * channel(color.red) +
            0.7152f * channel(color.green) +
            0.0722f * channel(color.blue)
    }

    fun ratio(a: Color, b: Color): Float {
        val first = luminance(a)
        val second = luminance(b)
        return (max(first, second) + 0.05f) / (min(first, second) + 0.05f)
    }
}
