package com.niro.chat.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Niro type scale.
 *
 * Design intent (see design/DESIGN_SYSTEM.md §2): the reading experience for long AI answers is the
 * reason this scale exists at all. Body text for answers is 15sp with a 23sp leading, which lands the
 * line length in the comfortable 45-75 character band at the target device width; code and tool
 * output get their own monospace styles so they never inherit prose metrics.
 */
object NiroTypography {

    /** The workhorse: assistant answer body. */
    val message = TextStyle(
        fontSize = 15.sp,
        lineHeight = 23.sp,
        letterSpacing = 0.1.sp,
    )

    /** Fenced code blocks. */
    val code = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    )

    /** Identifiers inside prose. */
    val inlineCode = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.5.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
    )

    /** Raw tool results: subordinate to the answer, so smaller and quieter than [code]. */
    val toolOutput = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.sp,
    )

    /** Reasoning / thinking text. */
    val thinking = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    )

    /**
     * Quoted material. Exactly [message]'s metrics: a block quote is body prose, so it gets one
     * definition instead of a second copy of 15/23 that would drift. The name is kept because
     * Markdown renders quotes through it.
     */
    val quote = message

    /** Material 3 scale, tightened at display size and loosened in the reading range. */
    val m3: Typography = Typography().let { base ->
        base.copy(            displaySmall = base.displaySmall.copy(
                fontSize = 32.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.W600,
                letterSpacing = (-0.5).sp,
            ),
            headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.W600),
            headlineMedium = base.headlineMedium.copy(
                fontSize = 26.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.W600,
                letterSpacing = (-0.2).sp,
            ),
            headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.W600),
            titleLarge = base.titleLarge.copy(
                fontSize = 21.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.W600,
            ),
            titleMedium = base.titleMedium.copy(
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.W600,
            ),
            titleSmall = base.titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
            bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
            bodyMedium = base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
            bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
            labelLarge = base.labelLarge.copy(
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.W600,
            ),
            labelMedium = base.labelMedium.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.W500,
            ),
            labelSmall = base.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.W500,
                letterSpacing = 0.4.sp,
            ),
        )
    }

    /**
     * The same scale over a user-imported font.
     *
     * Metrics are untouched on purpose: a custom typeface changes the voice, not the reading rhythm
     * the layout was measured against. A null family returns the shipped scale unchanged, which is
     * what makes the rollback path a no-op instead of a second typography.
     */
    fun withFamily(family: FontFamily?): Typography {
        if (family == null) return m3
        return m3.copy(
            displayLarge = m3.displayLarge.copy(fontFamily = family),
            displayMedium = m3.displayMedium.copy(fontFamily = family),
            displaySmall = m3.displaySmall.copy(fontFamily = family),
            headlineLarge = m3.headlineLarge.copy(fontFamily = family),
            headlineMedium = m3.headlineMedium.copy(fontFamily = family),
            headlineSmall = m3.headlineSmall.copy(fontFamily = family),
            titleLarge = m3.titleLarge.copy(fontFamily = family),
            titleMedium = m3.titleMedium.copy(fontFamily = family),
            titleSmall = m3.titleSmall.copy(fontFamily = family),
            bodyLarge = m3.bodyLarge.copy(fontFamily = family),
            bodyMedium = m3.bodyMedium.copy(fontFamily = family),
            bodySmall = m3.bodySmall.copy(fontFamily = family),
            labelLarge = m3.labelLarge.copy(fontFamily = family),
            labelMedium = m3.labelMedium.copy(fontFamily = family),
            labelSmall = m3.labelSmall.copy(fontFamily = family),
        )
    }
}
