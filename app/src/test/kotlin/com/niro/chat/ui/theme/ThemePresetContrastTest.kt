package com.niro.chat.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.niro.chat.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every contrast pair the theme studio can ship, measured.
 *
 * Three presets times two modes times the AMOLED toggle times three palette styles times three
 * contrast positions is not a taste exercise: each cell is a real palette a user can select, and the
 * pair list below is every place this app puts text or a control boundary.
 */
class ThemePresetContrastTest {

    private val textPairs: List<Pair<String, (ColorScheme) -> Pair<Color, Color>>> = listOf(
        "onSurface on background" to { it.onSurface to it.background },
        "Markdown link on transcript" to { NiroMarkdownColors.link(it, it.background) to it.background },
        "Markdown link on user bubble" to { NiroMarkdownColors.link(it, it.primaryContainer) to it.primaryContainer },
        "Markdown link on table" to { NiroMarkdownColors.link(it, it.surfaceContainerLow) to it.surfaceContainerLow },
        "onSurface on surfaceContainerLow" to { it.onSurface to it.surfaceContainerLow },
        "onSurface on surfaceContainerHigh" to { it.onSurface to it.surfaceContainerHigh },
        "onSurfaceVariant on background" to { it.onSurfaceVariant to it.background },
        "onSurfaceVariant on surfaceContainerLow" to { it.onSurfaceVariant to it.surfaceContainerLow },
        "onPrimary on primary" to { it.onPrimary to it.primary },
        "onPrimaryContainer on primaryContainer" to { it.onPrimaryContainer to it.primaryContainer },
        "onSecondary on secondary" to { it.onSecondary to it.secondary },
        "onSecondaryContainer on secondaryContainer" to { it.onSecondaryContainer to it.secondaryContainer },
        "onTertiary on tertiary" to { it.onTertiary to it.tertiary },
        "onTertiaryContainer on tertiaryContainer" to { it.onTertiaryContainer to it.tertiaryContainer },
        "onError on error" to { it.onError to it.error },
        "inverseOnSurface on inverseSurface" to { it.inverseOnSurface to it.inverseSurface },
    )

    private val nonTextPairs: List<Pair<String, (ColorScheme) -> Pair<Color, Color>>> = listOf(
        "outline on background" to { it.outline to it.background },
        "outline on surfaceContainerLow" to { it.outline to it.surfaceContainerLow },
        "composer outline on fill" to { NiroComposerColors.outline(it) to NiroComposerColors.fill(it) },
        "composer outline on transcript" to { NiroComposerColors.outline(it) to it.background },
        "primary on background" to { it.primary to it.background },
    )

    private fun assertPalette(scheme: ColorScheme, label: String) {
        textPairs.forEach { (what, pair) ->
            val (foreground, background) = pair(scheme)
            val ratio = NiroContrast.ratio(foreground, background)
            assertTrue(
                "$label: $what was $ratio:1, below ${NiroPalettes.TEXT_MIN_RATIO}:1",
                ratio >= NiroPalettes.TEXT_MIN_RATIO,
            )
        }
        nonTextPairs.forEach { (what, pair) ->
            val (foreground, background) = pair(scheme)
            val ratio = NiroContrast.ratio(foreground, background)
            assertTrue(
                "$label: $what was $ratio:1, below ${NiroPalettes.NON_TEXT_MIN_RATIO}:1",
                ratio >= NiroPalettes.NON_TEXT_MIN_RATIO,
            )
        }
    }

    @Test
    fun `every preset, mode, style and contrast position clears AA`() {
        ThemePreset.entries.forEach { preset ->
            listOf(false, true).forEach { dark ->
                listOf(false, true).forEach { amoled ->
                    PaletteStyle.entries.forEach { style ->
                        listOf(0f, 0.5f, 1f).forEach { contrast ->
                            val settings = AppSettings(
                                themePreset = preset.id,
                                paletteStyle = style.id,
                                contrast = contrast,
                                amoled = amoled,
                                themeMode = if (dark) AppSettings.ThemeMode.DARK else AppSettings.ThemeMode.LIGHT,
                            )
                            assertPalette(
                                NiroPalettes.resolve(settings, dark),
                                "${preset.label} dark=$dark amoled=$amoled style=${style.label} contrast=$contrast",
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a custom seed clears AA for every hue, mode and style`() {
        val seeds = listOf(
            0xFFFF0000L, // red
            0xFFFFFF00L, // yellow: the hardest seed for white text
            0xFF00FF00L, // green
            0xFF0000FFL, // blue
            0xFFFFFFFFL, // white
            0xFF000000L, // black
            0xFF8C4A27L, // the warm paper accent
            0xFF7DA7FFL, // the obsidian accent
        )
        seeds.forEach { seed ->
            listOf(false, true).forEach { dark ->
                PaletteStyle.entries.forEach { style ->
                    val settings = AppSettings(
                        customSeedArgb = seed,
                        paletteStyle = style.id,
                        themeMode = if (dark) AppSettings.ThemeMode.DARK else AppSettings.ThemeMode.LIGHT,
                    )
                    assertPalette(
                        NiroPalettes.resolve(settings, dark),
                        "seed=#${seed.toString(16)} dark=$dark style=${style.label}",
                    )
                }
            }
        }
    }

    @Test
    fun `links clear AA on middle grey even when the original accent matches the fill`() {
        listOf(Color(0xFF757575), Color(0xFF767676), Color(0xFF777777)).forEach { fill ->
            val link = NiroMarkdownColors.link(NiroLight.copy(primary = fill), fill)
            assertTrue("Contrast on $fill was ${NiroContrast.ratio(link, fill)}:1", NiroContrast.ratio(link, fill) >= 4.5f)
            assertEquals(1f, link.alpha, 0f)
        }
    }

    @Test
    fun `composer edge adapts when the wallpaper outline is too close to its fill`() {
        val fill = Color(0xFF767676)
        val scheme = NiroLight.copy(outline = fill, surfaceContainerLow = fill, background = Color(0xFF707070))
        val outline = NiroComposerColors.outline(scheme)
        assertTrue(NiroContrast.ratio(outline, fill) >= 3f)
        assertTrue(NiroContrast.ratio(outline, scheme.background) >= 3f)
    }

    @Test
    fun `the contrast slider only ever raises a ratio`() {
        listOf(false, true).forEach { dark ->
            ThemePreset.entries.forEach { preset ->
                val base = NiroPalettes.resolve(AppSettings(themePreset = preset.id), dark)
                val lifted = NiroPalettes.resolve(AppSettings(themePreset = preset.id, contrast = 1f), dark)
                val baseRatio = NiroContrast.ratio(base.onSurfaceVariant, base.background)
                val liftedRatio = NiroContrast.ratio(lifted.onSurfaceVariant, lifted.background)
                assertTrue(
                    "${preset.label} dark=$dark went from $baseRatio to $liftedRatio",
                    liftedRatio >= baseRatio,
                )
            }
        }
    }

    @Test
    fun `evergreen at the neutral style and zero contrast is byte for byte the shipped palette`() {
        assertSameScheme(NiroLight, NiroPalettes.resolve(AppSettings(), dark = false))
        assertSameScheme(
            NiroDark,
            NiroPalettes.resolve(AppSettings(themeMode = AppSettings.ThemeMode.DARK), dark = true),
        )
        assertSameScheme(
            NiroAmoledDark,
            NiroPalettes.resolve(AppSettings(themeMode = AppSettings.ThemeMode.DARK, amoled = true), dark = true),
        )
    }

    @Test
    fun `the two new presets ship the exact values they document`() {
        val warmLight = NiroPalettes.scheme(ThemePreset.WARM_PAPER, dark = false)
        assertEquals(Color(0xFFFAF6F0), warmLight.background)
        assertEquals(Color(0xFF1F1B16), warmLight.onSurface)
        assertEquals(Color(0xFF564E45), warmLight.onSurfaceVariant)
        assertEquals(Color(0xFF8C4A27), warmLight.primary)
        assertEquals(Color(0xFFFFFFFF), warmLight.onPrimary)
        assertEquals(Color(0xFF7A7065), warmLight.outline)

        val warmDark = NiroPalettes.scheme(ThemePreset.WARM_PAPER, dark = true)
        assertEquals(Color(0xFF161310), warmDark.background)
        assertEquals(Color(0xFFECE4DA), warmDark.onSurface)
        assertEquals(Color(0xFFC7BCB0), warmDark.onSurfaceVariant)
        assertEquals(Color(0xFFE6A073), warmDark.primary)
        assertEquals(Color(0xFF2E1304), warmDark.onPrimary)
        assertEquals(Color(0xFF968B7E), warmDark.outline)

        val obsidianLight = NiroPalettes.scheme(ThemePreset.OBSIDIAN, dark = false)
        assertEquals(Color(0xFFF7F8FA), obsidianLight.background)
        assertEquals(Color(0xFF14171C), obsidianLight.onSurface)
        assertEquals(Color(0xFF4A5260), obsidianLight.onSurfaceVariant)
        assertEquals(Color(0xFF1D4ED8), obsidianLight.primary)
        assertEquals(Color(0xFFFFFFFF), obsidianLight.onPrimary)
        assertEquals(Color(0xFF687385), obsidianLight.outline)

        val obsidianDark = NiroPalettes.scheme(ThemePreset.OBSIDIAN, dark = true)
        assertEquals(Color(0xFF000000), obsidianDark.background)
        assertEquals(Color(0xFFE6EAF0), obsidianDark.onSurface)
        assertEquals(Color(0xFFAAB4C3), obsidianDark.onSurfaceVariant)
        assertEquals(Color(0xFF7DA7FF), obsidianDark.primary)
        assertEquals(Color(0xFF001B4D), obsidianDark.onPrimary)
        assertEquals(Color(0xFF7E8A9E), obsidianDark.outline)
    }

    @Test
    fun `amoled is pure black whatever the palette and the seed`() {
        ThemePreset.entries.forEach { preset ->
            val scheme = NiroPalettes.resolve(
                AppSettings(themePreset = preset.id, amoled = true, themeMode = AppSettings.ThemeMode.DARK),
                dark = true,
            )
            assertEquals("${preset.label} canvas", Color.Black, scheme.background)
            assertEquals("${preset.label} surface", Color.Black, scheme.surface)
            assertTrue("${preset.label} containers must stay stepped", scheme.surfaceContainerHigh != Color.Black)
        }
        val seeded = NiroPalettes.resolve(
            AppSettings(customSeedArgb = 0xFF3366FFL, amoled = true, themeMode = AppSettings.ThemeMode.DARK),
            dark = true,
        )
        assertEquals(Color.Black, seeded.background)
    }

    @Test
    fun `dynamic colour is off by default so the identity is Niro's own`() {
        assertFalse(AppSettings().dynamicColor)
    }

    @Test
    fun `an unknown stored preset or style falls back to the default instead of crashing`() {
        assertEquals(ThemePreset.EVERGREEN, ThemePreset.fromId("nonsense"))
        assertEquals(ThemePreset.EVERGREEN, ThemePreset.fromId(null))
        assertEquals(PaletteStyle.TONAL, PaletteStyle.fromId("nonsense"))
        assertEquals(ShapeProfile.BALANCED, ShapeProfile.fromId("nonsense"))
    }

    @Test
    fun `bright custom seeds clear isSchemeWcagAa across light, dark, and amoled`() {
        val brightSeeds = listOf(0xFFFFFF00L, 0xFF00FFFFL, 0xFFFF0000L, 0xFF0000FFL)
        brightSeeds.forEach { seed ->
            listOf(false to false, true to false, true to true).forEach { (dark, amoled) ->
                val scheme = NiroPalettes.resolve(
                    AppSettings(
                        customSeedArgb = seed,
                        amoled = amoled,
                        themeMode = if (dark) AppSettings.ThemeMode.DARK else AppSettings.ThemeMode.LIGHT,
                    ),
                    dark = dark,
                )
                assertTrue(
                    "seed=${NiroPalettes.formatSeedHex(seed)} dark=$dark amoled=$amoled failed isSchemeWcagAa",
                    NiroPalettes.isSchemeWcagAa(scheme),
                )
                val edge = NiroControlColors.edge(scheme, scheme.surfaceContainerLow, scheme.background)
                assertTrue(
                    "edge vs fill < 3.0",
                    NiroContrast.ratio(edge, scheme.surfaceContainerLow) >= NiroPalettes.NON_TEXT_MIN_RATIO,
                )
                assertTrue(
                    "edge vs adjacent background < 3.0",
                    NiroContrast.ratio(edge, scheme.background) >= NiroPalettes.NON_TEXT_MIN_RATIO,
                )
            }
        }
    }

    private fun assertSameScheme(expected: ColorScheme, actual: ColorScheme) {
        assertEquals("background", expected.background, actual.background)
        assertEquals("onSurface", expected.onSurface, actual.onSurface)
        assertEquals("onSurfaceVariant", expected.onSurfaceVariant, actual.onSurfaceVariant)
        assertEquals("primary", expected.primary, actual.primary)
        assertEquals("onPrimary", expected.onPrimary, actual.onPrimary)
        assertEquals("outline", expected.outline, actual.outline)
        assertEquals("surfaceContainerHigh", expected.surfaceContainerHigh, actual.surfaceContainerHigh)
        assertEquals("surfaceContainerLow", expected.surfaceContainerLow, actual.surfaceContainerLow)
        assertEquals("primaryContainer", expected.primaryContainer, actual.primaryContainer)
        assertEquals("tertiary", expected.tertiary, actual.tertiary)
    }
}
