package com.niro.chat.ui.settings

import com.niro.chat.data.AppSettings
import com.niro.chat.ui.theme.FlagshipPaletteSwatches
import com.niro.chat.ui.theme.NiroContrast
import com.niro.chat.ui.theme.NiroPalettes
import org.junit.Assert.assertTrue
import org.junit.Test

class FlagshipThemeStudioSwatchesTest {

    @Test
    fun allCuratedThemeStudioSwatchesClearWcagAaInLightDarkAndAmoled() {
        FlagshipPaletteSwatches.entries.forEach { swatch ->
            listOf(false, true).forEach { dark ->
                listOf(false, true).forEach { amoled ->
                    val settings = AppSettings(
                        customSeedArgb = swatch.argb,
                        themeMode = if (dark) AppSettings.ThemeMode.DARK else AppSettings.ThemeMode.LIGHT,
                        amoled = amoled,
                    )
                    val scheme = NiroPalettes.resolve(settings, dark = dark)
                    val textRatio = NiroContrast.ratio(scheme.onSurface, scheme.background)
                    val primaryRatio = NiroContrast.ratio(scheme.onPrimary, scheme.primary)
                    assertTrue(
                        "${swatch.id} dark=$dark amoled=$amoled onSurface/bg=$textRatio",
                        textRatio >= 4.5f,
                    )
                    assertTrue(
                        "${swatch.id} dark=$dark amoled=$amoled onPrimary/primary=$primaryRatio",
                        primaryRatio >= 4.5f,
                    )
                }
            }
        }
    }
}
