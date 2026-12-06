package com.niro.chat.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.niro.chat.data.AppSettings

/**
 * The three palettes Niro ships, plus the machinery to derive a fourth from a seed.
 *
 * Every pair that a shipped screen can put text on is measured by `ThemePresetContrastTest`, so a
 * palette edit that drops below WCAG AA fails the build. The numbers in the tests are not comments:
 * they are assertions over these exact objects.
 *
 * Evergreen Atelier is not redefined here. It reads the tokens in Color.kt, which is what keeps the
 * default identity byte-identical to what shipped before the theme studio existed.
 */
enum class ThemePreset(val id: String, val label: String, val description: String) {
    EVERGREEN("evergreen", "Evergreen Atelier", "Niro's own low-chroma green, on a paper canvas"),
    WARM_PAPER("warm_paper", "Warm Paper", "Ink and rust on unbleached paper"),
    OBSIDIAN("obsidian", "Obsidian OLED", "Cool blue on true black"),
    ;

    companion object {
        val default: ThemePreset = EVERGREEN

        fun fromId(id: String?): ThemePreset = entries.firstOrNull { it.id == id } ?: default
    }
}

/**
 * How an accent is spread into its containers. [TONAL] keeps each palette exactly as shipped; the
 * other two restate the container roles only, so primary/onPrimary (the pair a button depends on) is
 * never touched by a style choice.
 */
enum class PaletteStyle(val id: String, val label: String, val containerAmount: Float) {
    TONAL("tonal", "Tonal", 0f),
    VIBRANT("vibrant", "Vibrant", 0.30f),
    MUTED("muted", "Muted", 0.10f),
    ;

    companion object {
        val default: PaletteStyle = TONAL

        fun fromId(id: String?): PaletteStyle = entries.firstOrNull { it.id == id } ?: default
    }
}

object NiroPalettes {

    /** WCAG AA for body text, and the floor every pair below is asserted against. */
    const val TEXT_MIN_RATIO = 4.5f

    /** WCAG 1.4.11 for component boundaries. */
    const val NON_TEXT_MIN_RATIO = 3f

    fun scheme(preset: ThemePreset, dark: Boolean, amoled: Boolean = false): ColorScheme = when (preset) {
        ThemePreset.EVERGREEN -> when {
            !dark -> NiroLight
            amoled -> NiroAmoledDark
            else -> NiroDark
        }
        ThemePreset.WARM_PAPER -> if (dark) build(WARM_PAPER_DARK, dark) else build(WARM_PAPER_LIGHT, dark)
        ThemePreset.OBSIDIAN -> if (dark) build(OBSIDIAN_DARK, dark) else build(OBSIDIAN_LIGHT, dark)
    }

    /** Restates the container roles for a style. [PaletteStyle.TONAL] is the identity. */
    fun styleContainers(scheme: ColorScheme, style: PaletteStyle): ColorScheme {
        if (style == PaletteStyle.TONAL) return scheme
        fun container(accent: Color): Color = tint(scheme.background, accent, style.containerAmount)
        return scheme.copy(
            primaryContainer = container(scheme.primary),
            onPrimaryContainer = scheme.onSurface,
            secondaryContainer = container(scheme.secondary),
            onSecondaryContainer = scheme.onSurface,
            tertiaryContainer = container(scheme.tertiary),
            onTertiaryContainer = scheme.onSurface,
        )
    }

    /**
     * The contrast slider. It only ever pushes text away from the canvas, so it cannot lower a ratio:
     * at 0 the palette is exactly as designed, at 1 the text is 40% of the way to pure black (light)
     * or pure white (dark).
     */
    fun withContrast(scheme: ColorScheme, amount: Float, dark: Boolean): ColorScheme {
        val clamped = amount.coerceIn(0f, 1f)
        if (clamped <= 0f) return scheme
        val target = if (dark) Color.White else Color.Black
        val factor = clamped * 0.4f
        fun push(color: Color, weight: Float = 1f): Color = mix(color, target, factor * weight)
        return scheme.copy(
            onSurface = push(scheme.onSurface),
            onBackground = push(scheme.onBackground),
            onSurfaceVariant = push(scheme.onSurfaceVariant),
            onPrimaryContainer = push(scheme.onPrimaryContainer),
            onSecondaryContainer = push(scheme.onSecondaryContainer),
            onTertiaryContainer = push(scheme.onTertiaryContainer),
        )
    }

    /**
     * A scheme derived from one seed colour, for the custom accent and for a photo.
     *
     * The seed is first pushed away from the canvas until the on-colour clears AA, so a wall of
     * yellow or a near-white photo still produces a usable primary. Everything else is derived with
     * the same builder the shipped presets use.
     */
    fun fromSeed(seed: Color, dark: Boolean, style: PaletteStyle = PaletteStyle.default): ColorScheme {
        val onPrimary = if (dark) Color(0xFF0B0B0B) else Color.White
        val bg = if (dark) Color(0xFF101010) else Color(0xFFF8F8F8)
        val primary = accessiblePrimary(seed, onPrimary, bg)
        val tokens = if (dark) {
            Tokens(
                background = bg,
                onSurface = Color(0xFFE8EAEE),
                onSurfaceVariant = Color(0xFFB4BAC4),
                primary = primary,
                onPrimary = onPrimary,
                outline = Color(0xFF8A929E),
            )
        } else {
            Tokens(
                background = bg,
                onSurface = Color(0xFF16181B),
                onSurfaceVariant = Color(0xFF454B54),
                primary = primary,
                onPrimary = onPrimary,
                outline = Color(0xFF6E747D),
            )
        }
        return styleContainers(build(tokens, dark), style)
    }

    /** True when core text pairs and accent text on background meet the WCAG AA 4.5:1 floor. */
    fun isSchemeWcagAa(scheme: ColorScheme): Boolean =
        NiroContrast.ratio(scheme.onSurface, scheme.background) >= TEXT_MIN_RATIO &&
            NiroContrast.ratio(scheme.onSurfaceVariant, scheme.surfaceContainerLow) >= TEXT_MIN_RATIO &&
            NiroContrast.ratio(scheme.primary, scheme.background) >= TEXT_MIN_RATIO &&
            NiroContrast.ratio(scheme.onPrimary, scheme.primary) >= TEXT_MIN_RATIO &&
            NiroContrast.ratio(scheme.error, scheme.background) >= TEXT_MIN_RATIO

    /** Every setting that can change the palette, resolved in one place, for one theme. */
    fun resolve(settings: AppSettings, dark: Boolean): ColorScheme {
        val style = PaletteStyle.fromId(settings.paletteStyle)
        val seed = settings.customSeedArgb
        var scheme = if (seed != null) {
            fromSeed(Color(seed.toInt()), dark, style)
        } else {
            styleContainers(scheme(ThemePreset.fromId(settings.themePreset), dark, settings.amoled), style)
        }
        if (dark && settings.amoled) {
            // Pure black canvas whatever the palette and whatever the seed: that is the point of the
            // toggle, and the containers stay stepped so the chrome hierarchy survives.
            scheme = scheme.copy(
                background = Color.Black,
                surface = Color.Black,
                surfaceDim = Color.Black,
                surfaceContainerLowest = Color.Black,
            )
        }
        return withContrast(scheme, settings.contrast, dark)
    }

    /** The smallest darkening (light) or lightening (dark) that gets [primary] to AA against [onColor] and [background]. */
    fun accessiblePrimary(seed: Color, onColor: Color, background: Color = onColor): Color {
        val away = if (onColor.luminance() > 0.5f) Color.Black else Color.White
        var candidate = seed.copy(alpha = 1f)
        var step = 0
        while (
            (NiroContrast.ratio(candidate, onColor) < TEXT_MIN_RATIO ||
                NiroContrast.ratio(candidate, background) < TEXT_MIN_RATIO) &&
            step < 28
        ) {
            candidate = mix(candidate, away, 0.08f)
            step++
        }
        return candidate
    }

    /** `#RRGGBB` or `#AARRGGBB` to an ARGB Long, or null. Pure, so the seed field can be tested. */
    fun parseSeedHex(text: String): Long? {
        val cleaned = text.trim().removePrefix("#")
        if (cleaned.length != 6 && cleaned.length != 8) return null
        if (!cleaned.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        val value = cleaned.toLong(16)
        return if (cleaned.length == 6) 0xFF000000L or value else value
    }

    /** `#RRGGBB` for the seed field. */
    fun formatSeedHex(argb: Long): String = "#" + (argb and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()

    fun mix(base: Color, other: Color, amount: Float): Color {        val t = amount.coerceIn(0f, 1f)
        return Color(
            red = base.red * (1f - t) + other.red * t,
            green = base.green * (1f - t) + other.green * t,
            blue = base.blue * (1f - t) + other.blue * t,
            alpha = 1f,
        )
    }

    private fun tint(base: Color, accent: Color, amount: Float): Color = mix(base, accent, amount)

    private fun Color.luminance(): Float = NiroContrast.luminance(this)

    private data class Tokens(
        val background: Color,
        val onSurface: Color,
        val onSurfaceVariant: Color,
        val primary: Color,
        val onPrimary: Color,
        val outline: Color,
    )

    private val ERROR_LIGHT = Color(0xFFBA1A1A)
    private val ON_ERROR_LIGHT = Color(0xFFFFFFFF)
    private val ERROR_CONTAINER_LIGHT = Color(0xFFFFDAD6)
    private val ON_ERROR_CONTAINER_LIGHT = Color(0xFF410002)
    private val ERROR_DARK = Color(0xFFFFB4AB)
    private val ON_ERROR_DARK = Color(0xFF690005)
    private val ERROR_CONTAINER_DARK = Color(0xFF93000A)
    private val ON_ERROR_CONTAINER_DARK = Color(0xFFFFDAD6)

    private val WARM_PAPER_LIGHT = Tokens(
        background = Color(0xFFFAF6F0),
        onSurface = Color(0xFF1F1B16),
        onSurfaceVariant = Color(0xFF564E45),
        primary = Color(0xFF8C4A27),
        onPrimary = Color(0xFFFFFFFF),
        outline = Color(0xFF7A7065),
    )

    private val WARM_PAPER_DARK = Tokens(
        background = Color(0xFF161310),
        onSurface = Color(0xFFECE4DA),
        onSurfaceVariant = Color(0xFFC7BCB0),
        primary = Color(0xFFE6A073),
        onPrimary = Color(0xFF2E1304),
        outline = Color(0xFF968B7E),
    )

    private val OBSIDIAN_LIGHT = Tokens(
        background = Color(0xFFF7F8FA),
        onSurface = Color(0xFF14171C),
        onSurfaceVariant = Color(0xFF4A5260),
        primary = Color(0xFF1D4ED8),
        onPrimary = Color(0xFFFFFFFF),
        outline = Color(0xFF687385),
    )

    private val OBSIDIAN_DARK = Tokens(
        background = Color(0xFF000000),
        onSurface = Color(0xFFE6EAF0),
        onSurfaceVariant = Color(0xFFAAB4C3),
        primary = Color(0xFF7DA7FF),
        onPrimary = Color(0xFF001B4D),
        outline = Color(0xFF7E8A9E),
    )

    /** One builder for every non-Evergreen palette, so a role cannot exist in one and not another. */
    private fun build(tokens: Tokens, dark: Boolean): ColorScheme {
        val bg = tokens.background
        val surfaceDim = if (dark) bg else tint(bg, tokens.onSurface, 0.08f)
        val surfaceBright = if (dark) tint(bg, tokens.onSurface, 0.12f) else bg
        val lowest = if (dark) mix(bg, Color.Black, 0.5f) else mix(bg, Color.White, 0.6f)
        val secondary = mix(tokens.primary, tokens.onSurface, 0.35f)
        val tertiary = mix(tokens.primary, tokens.onSurface, 0.18f)
        val inversePrimary = mix(tokens.primary, bg, 0.55f)
        val outlineVariant = mix(tokens.outline, bg, 0.55f)
        val error = if (dark) ERROR_DARK else ERROR_LIGHT
        val onError = if (dark) ON_ERROR_DARK else ON_ERROR_LIGHT
        val errorContainer = if (dark) ERROR_CONTAINER_DARK else ERROR_CONTAINER_LIGHT
        val onErrorContainer = if (dark) ON_ERROR_CONTAINER_DARK else ON_ERROR_CONTAINER_LIGHT

        val base = if (dark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = tokens.primary,
            onPrimary = tokens.onPrimary,
            primaryContainer = tint(bg, tokens.primary, if (dark) 0.24f else 0.16f),
            onPrimaryContainer = tokens.onSurface,
            inversePrimary = inversePrimary,
            secondary = secondary,
            onSecondary = tokens.onPrimary,
            secondaryContainer = tint(bg, tokens.primary, if (dark) 0.14f else 0.10f),
            onSecondaryContainer = tokens.onSurface,
            tertiary = tertiary,
            onTertiary = tokens.onPrimary,
            tertiaryContainer = tint(bg, tokens.primary, if (dark) 0.08f else 0.06f),
            onTertiaryContainer = tokens.onSurface,
            background = bg,
            onBackground = tokens.onSurface,
            surface = bg,
            onSurface = tokens.onSurface,
            surfaceVariant = tint(bg, tokens.onSurface, if (dark) 0.14f else 0.10f),
            onSurfaceVariant = tokens.onSurfaceVariant,
            surfaceTint = tokens.primary,
            inverseSurface = tokens.onSurface,
            inverseOnSurface = bg,
            error = error,
            onError = onError,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            outline = tokens.outline,
            outlineVariant = outlineVariant,
            scrim = Color.Black,
            surfaceBright = surfaceBright,
            surfaceDim = surfaceDim,
            surfaceContainerLowest = lowest,
            surfaceContainerLow = tint(bg, tokens.primary, 0.04f),
            surfaceContainer = tint(bg, tokens.primary, 0.07f),
            surfaceContainerHigh = tint(bg, tokens.primary, 0.10f),
            surfaceContainerHighest = tint(bg, tokens.primary, 0.13f),
        )
    }
}
