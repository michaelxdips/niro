package com.niro.chat.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Niro palettes. Our own values, anchored on a low-chroma evergreen. The reference measurements in
// research/ui/DESIGN_TOKENS.md were used only as a direction (light canvas with a green cast, dark
// canvas near-black green); none of these numbers are copied from any reference resource.

internal val NiroLight = lightColorScheme(
    primary = Color(0xFF1F5D45),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC6EFD9),
    onPrimaryContainer = Color(0xFF002012),
    inversePrimary = Color(0xFF8AD3B4),
    secondary = Color(0xFF4C6355),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFE9D8),
    onSecondaryContainer = Color(0xFF0A1F14),
    tertiary = Color(0xFF3D6373),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC1E8FB),
    onTertiaryContainer = Color(0xFF001F29),
    background = Color(0xFFF6FAF4),
    onBackground = Color(0xFF171D19),
    surface = Color(0xFFF6FAF4),
    onSurface = Color(0xFF171D19),
    surfaceVariant = Color(0xFFDCE5DC),
    onSurfaceVariant = Color(0xFF404943),
    surfaceTint = Color(0xFF1F5D45),
    inverseSurface = Color(0xFF2C322D),
    inverseOnSurface = Color(0xFFEDF1EB),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF707972),
    outlineVariant = Color(0xFFBFC9C1),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF6FAF4),
    surfaceDim = Color(0xFFD6DBD5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F5EE),
    surfaceContainer = Color(0xFFEAEFE8),
    surfaceContainerHigh = Color(0xFFE4EAE3),
    surfaceContainerHighest = Color(0xFFDEE4DD),
)

internal val NiroDark = darkColorScheme(
    primary = Color(0xFF8AD3B4),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF0E4F3A),
    onPrimaryContainer = Color(0xFFA6F0D0),
    inversePrimary = Color(0xFF1F5D45),
    secondary = Color(0xFFB3CCBE),
    onSecondary = Color(0xFF1F3529),
    secondaryContainer = Color(0xFF354B3F),
    onSecondaryContainer = Color(0xFFCFE9D8),
    tertiary = Color(0xFFA5CCDE),
    onTertiary = Color(0xFF073544),
    tertiaryContainer = Color(0xFF254C5B),
    onTertiaryContainer = Color(0xFFC1E8FB),
    background = Color(0xFF101510),
    onBackground = Color(0xFFDFE4DD),
    surface = Color(0xFF101510),
    onSurface = Color(0xFFDFE4DD),
    surfaceVariant = Color(0xFF3F4943),
    onSurfaceVariant = Color(0xFFBFC9C1),
    surfaceTint = Color(0xFF8AD3B4),
    inverseSurface = Color(0xFFDFE4DD),
    inverseOnSurface = Color(0xFF2C322D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF89938C),
    outlineVariant = Color(0xFF3F4943),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF363B36),
    surfaceDim = Color(0xFF101510),
    surfaceContainerLowest = Color(0xFF0B0F0B),
    surfaceContainerLow = Color(0xFF181D18),
    surfaceContainer = Color(0xFF1C211C),
    surfaceContainerHigh = Color(0xFF262B26),
    surfaceContainerHighest = Color(0xFF313631),
)

/**
 * AMOLED: pure black canvas, near-black containers. The containers are deliberately not all #000:
 * identical tones would flatten the chrome hierarchy, so they step up a few RGB points each while
 * accent and text roles stay as [NiroDark], which keeps every measured text pair unchanged.
 */
internal val NiroAmoledDark = NiroDark.copy(
    background = Color(0xFF000000),
    onBackground = Color(0xFFDFE4DD),
    surface = Color(0xFF000000),
    surfaceDim = Color(0xFF000000),
    surfaceBright = Color(0xFF1C1F1C),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF060806),
    surfaceContainer = Color(0xFF0B0D0B),
    surfaceContainerHigh = Color(0xFF111411),
    surfaceContainerHighest = Color(0xFF181B18),
)
