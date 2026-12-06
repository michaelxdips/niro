package com.niro.chat.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.niro.chat.data.AppSettings

/** Named elevation levels. Niro relies primarily on tonal hierarchy, spacing, and crisp hairlines. */
object NiroElevation {
    val canvas = 0.dp
    val chrome = 0.dp
    val transient = 6.dp
}

/**
 * Theme entry point. Signature is part of the app contract and must not change.
 *
 * Scheme resolution order: dynamic colour (API 31+, opt in and off by default), then the palette
 * resolve in [NiroPalettes] (preset or custom seed, palette style, AMOLED, contrast slider). Dynamic
 * colour deliberately does not compose with AMOLED: a wallpaper palette cannot be blacked out without
 * breaking its tonal relations.
 *
 * Shape profile and custom font are resolved here too, and colour transitions crossfade smoothly
 * when [NiroMotion.reduceMotion] is off.
 */
@Composable
fun NiroTheme(
    settings: AppSettings,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        AppSettings.ThemeMode.LIGHT -> false
        AppSettings.ThemeMode.DARK -> true
        else -> systemDark
    }

    val dynamic = DynamicColorState.resolve(settings.dynamicColor)
    val resolvedScheme = if (dynamic.effective && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        NiroPalettes.resolve(settings, dark)
    }

    // The settings are the single source of truth. Writes happen before content composes.
    NiroMotion.reduceMotion = settings.reduceMotion
    NiroRadius.scale = ShapeProfile.fromId(settings.shapeProfile).scale

    val scheme = animateNiroColorScheme(resolvedScheme)
    val family = remember(settings.customFontPath) { CustomFont.family(settings.customFontPath) }

    MaterialTheme(
        colorScheme = scheme,
        typography = NiroTypography.withFamily(family),
        shapes = shapesFor(ShapeProfile.fromId(settings.shapeProfile)),
        content = content,
    )
}

@Composable
private fun animateNiroColorScheme(target: ColorScheme): ColorScheme {
    if (NiroMotion.reduceMotion) return target
    val spec = NiroMotion.effectsStandard<Color>()
    val primary by animateColorAsState(target.primary, spec, label = "schemePrimary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "schemeOnPrimary")
    val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "schemePrimaryContainer")
    val onPrimaryContainer by animateColorAsState(target.onPrimaryContainer, spec, label = "schemeOnPrimaryContainer")
    val secondary by animateColorAsState(target.secondary, spec, label = "schemeSecondary")
    val onSecondary by animateColorAsState(target.onSecondary, spec, label = "schemeOnSecondary")
    val secondaryContainer by animateColorAsState(target.secondaryContainer, spec, label = "schemeSecondaryContainer")
    val onSecondaryContainer by animateColorAsState(target.onSecondaryContainer, spec, label = "schemeOnSecondaryContainer")
    val tertiary by animateColorAsState(target.tertiary, spec, label = "schemeTertiary")
    val tertiaryContainer by animateColorAsState(target.tertiaryContainer, spec, label = "schemeTertiaryContainer")
    val background by animateColorAsState(target.background, spec, label = "schemeBackground")
    val onBackground by animateColorAsState(target.onBackground, spec, label = "schemeOnBackground")
    val surface by animateColorAsState(target.surface, spec, label = "schemeSurface")
    val onSurface by animateColorAsState(target.onSurface, spec, label = "schemeOnSurface")
    val onSurfaceVariant by animateColorAsState(target.onSurfaceVariant, spec, label = "schemeOnSurfaceVariant")
    val surfaceContainerLowest by animateColorAsState(target.surfaceContainerLowest, spec, label = "schemeSurfaceLowest")
    val surfaceContainerLow by animateColorAsState(target.surfaceContainerLow, spec, label = "schemeSurfaceLow")
    val surfaceContainer by animateColorAsState(target.surfaceContainer, spec, label = "schemeSurfaceContainer")
    val surfaceContainerHigh by animateColorAsState(target.surfaceContainerHigh, spec, label = "schemeSurfaceHigh")
    val surfaceContainerHighest by animateColorAsState(target.surfaceContainerHighest, spec, label = "schemeSurfaceHighest")
    val outline by animateColorAsState(target.outline, spec, label = "schemeOutline")
    val outlineVariant by animateColorAsState(target.outlineVariant, spec, label = "schemeOutlineVariant")
    return target.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        tertiaryContainer = tertiaryContainer,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onSurface,
        onSurfaceVariant = onSurfaceVariant,
        surfaceContainerLowest = surfaceContainerLowest,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        outline = outline,
        outlineVariant = outlineVariant,
    )
}

/**
 * 1dp hairline at 40% outline. This is Niro's primary containment edge across light, dark, and
 * AMOLED palettes where drop shadows vanish.
 */
@Composable
fun Modifier.niroHairline(
    shape: Shape = RectangleShape,
    alpha: Float = 0.4f,
): Modifier = this
    .clip(shape)
    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha), shape)

/** Interactive control border >= 3.0:1 WCAG 1.4.11 across Light, Dark, AMOLED, and custom seeds. */
@Composable
fun Modifier.niroControlBorder(
    shape: Shape = RectangleShape,
    fill: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    adjacentFill: Color = MaterialTheme.colorScheme.background,
    width: androidx.compose.ui.unit.Dp = 1.dp,
): Modifier {
    val edgeColor = NiroControlColors.edge(
        scheme = MaterialTheme.colorScheme,
        fill = fill,
        adjacentFill = adjacentFill,
    )
    return this
        .clip(shape)
        .border(width, edgeColor, shape)
}

/** True when the current palette is pure black AMOLED (used by surfaces that avoid a bright tint). */
@Composable
fun isAmoledPalette(): Boolean = MaterialTheme.colorScheme.background.red == 0f &&
    MaterialTheme.colorScheme.background.green == 0f &&
    MaterialTheme.colorScheme.background.blue == 0f
