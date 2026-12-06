package com.niro.chat.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces

/** Accent colours for reading, where the actual fill can change independently of the palette. */
object NiroMarkdownColors {
    const val ruleAlpha = 0.5f
    const val quoteRuleAlpha = 0.45f

    fun link(scheme: ColorScheme, fill: Color): Color =
        readableAccent(scheme.primary, fill)

    fun readableAccent(accent: Color, fill: Color): Color =
        NiroContrast.against(accent, fill, NiroPalettes.TEXT_MIN_RATIO)
}

/** The fill and edge are shared by the composer and its contrast tests. */
object NiroComposerColors {
    fun fill(scheme: ColorScheme): Color = scheme.surfaceContainerLow

    fun outline(scheme: ColorScheme): Color = NiroContrast.against(
        scheme.outline,
        fill(scheme),
        NiroPalettes.NON_TEXT_MIN_RATIO,
        adjacentFill = scheme.background,
    )
}

/** Shared high-contrast helpers for interactive component borders and swatch glyphs. */
object NiroControlColors {
    fun edge(
        scheme: ColorScheme,
        fill: Color = scheme.surfaceContainerLow,
        adjacentFill: Color = scheme.background,
    ): Color = NiroContrast.against(
        scheme.outline,
        fill,
        NiroPalettes.NON_TEXT_MIN_RATIO,
        adjacentFill = adjacentFill,
    )

    fun onFill(fill: Color): Color {
        val white = NiroContrast.ratio(Color.White, fill)
        val black = NiroContrast.ratio(Color.Black, fill)
        return if (white >= black) Color.White else Color.Black
    }
}

/** Keep the accent if it passes, otherwise adjust it toward the stronger contrast pole. */
private fun NiroContrast.against(accent: Color, fill: Color, minimum: Float, adjacentFill: Color = fill): Color {
    val foreground = accent.convert(ColorSpaces.Srgb).copy(alpha = 1f)
    val background = fill.convert(ColorSpaces.Srgb)
    val adjacent = adjacentFill.convert(ColorSpaces.Srgb)
    fun contrast(color: Color): Float = minOf(ratio(color, background), ratio(color, adjacent))

    if (contrast(foreground) >= minimum) return foreground
    val pole = if (contrast(Color.Black) >= contrast(Color.White)) Color.Black else Color.White
    var passing = pole
    var low = 0f
    var high = 1f
    repeat(12) {
        val midpoint = (low + high) / 2f
        val candidate = NiroPalettes.mix(foreground, pole, midpoint)
        if (contrast(candidate) >= minimum) {
            passing = candidate
            high = midpoint
        } else {
            low = midpoint
        }
    }
    return passing
}
