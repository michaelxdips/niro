package com.niro.chat.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Icon and control scale (design finding D8).
 *
 * Before this file a glyph was whatever the call site typed: a 20dp icon inside a 44dp button, a
 * 24dp icon in a 36dp chip, and touch targets that were only large because the visual happened to
 * be. Two scales are now coupled:
 *
 * - the **control** never shrinks below [NiroControlScale.minimumVisual] and its touch target never
 *   below [NiroControlScale.minimumTarget], so a visual size is a drawing choice, not a hit-area one;
 * - the **glyph** is derived from the control by [NiroIconScale.glyphFor], so a 44dp control and a
 *   48dp control get the same 24dp glyph instead of two near-identical icons that look mismatched.
 *
 * `NiroTokenEnforcementTest` measures both scales, including the ordering invariant that a glyph is
 * always smaller than the control that hosts it.
 */
object NiroControlScale {

    /** Smallest drawn control that still reads as a control at 1x. */
    val minimumVisual: Dp = NiroSpacing.iconButtonSize

    /** WCAG 2.5.5 target floor, shared with [NiroSpacing.minTouchTarget]. */
    val minimumTarget: Dp = NiroSpacing.minTouchTarget

    /** A drawn size is lifted to the touch floor: the visual can be small, the target cannot. */
    fun target(visual: Dp): Dp = visual.coerceAtLeast(minimumTarget)

    /** Visual size for a compact control, never below [minimumVisual]. */
    fun visual(requested: Dp): Dp = requested.coerceAtLeast(minimumVisual)
}

/**
 * Glyph size from the control that hosts it.
 *
 * Three bands, matching the three glyph tokens the design system already ships. The band edges are
 * the control sizes the app actually uses: 44dp icon buttons, 48dp minimum targets, 56dp toolbars
 * and 64dp+ illustration slots.
 */
object NiroIconScale {

    /** Compact glyph for controls under 44dp (chips, inline trailing actions). */
    val compact: Dp = NiroSpacing.supportingGlyph

    /** Standard glyph for icon buttons and toolbar actions. */
    val standard: Dp = NiroSpacing.iconGlyph

    /** Large glyph for illustration-sized containers. */
    val large: Dp = NiroSpacing.illustrationGlyph

    fun glyphFor(container: Dp): Dp = when {
        container < NiroSpacing.iconButtonSize -> compact
        container < 64.dp -> standard
        else -> large
    }
}
