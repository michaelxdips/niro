package com.niro.chat.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural verification for UI-11 Material 3 Expressive upgrades across empty states, Theme
 * Studio palette grid, Tablet workspace sidebar/live-panel, Usage Analytics, and Markdown blocks.
 */
class FlagshipUi11Test {

    private fun appMainRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat") }
            .first { it.isDirectory }
    }

    @Test
    fun emptyStatesUseBalancedTitleLargeAndTonalMedallion() {
        val statesSource = appMainRoot().resolve("ui/components/NiroStates.kt").readText()
        assertTrue(statesSource.contains("MaterialTheme.typography.titleLarge"))
        assertTrue(statesSource.contains("FlagshipSpacing.emptyMedallionSize"))
        assertTrue(statesSource.contains("FlagshipSpacing.emptyMedallionCorner"))
        assertFalse(statesSource.contains("MaterialTheme.typography.displaySmall"))
    }

    @Test
    fun themeStudioUsesFourByTwoPaletteGridAndCodePreview() {
        val studioSource = appMainRoot().resolve("ui/settings/ThemeStudioScreen.kt").readText()
        assertTrue(studioSource.contains("FlagshipPaletteSwatches.entries.chunked(4)"))
        assertTrue(studioSource.contains("R.string.niro_theme_preview_code_sample"))
        assertFalse(studioSource.contains("horizontalScroll(rememberScrollState())"))
    }

    @Test
    fun tabletSidebarWiresFooterAndWorkspacePanelHeader() {
        val shellSource = appMainRoot().resolve("ui/shell/NiroWorkspaceShell.kt").readText()
        assertTrue(shellSource.contains("shell.rail.newChat"))
        assertTrue(shellSource.contains("shell.rail.themeStudio"))
        assertTrue(shellSource.contains("shell.rail.settings"))
        assertTrue(shellSource.contains("R.string.niro_panel_workspace_title"))
        assertTrue(shellSource.contains("R.string.niro_rail_section_workspace"))
    }

    @Test
    fun usageAnalyticsUsesCompactBannerAndTabularMetricTiles() {
        val analyticsSource = appMainRoot().resolve("ui/settings/UsageAnalyticsScreen.kt").readText()
        assertTrue(analyticsSource.contains("R.string.niro_analytics_cost_unavailable_short"))
        assertTrue(analyticsSource.contains("fontFeatureSettings = \"tnum\""))
        assertTrue(analyticsSource.contains("R.string.niro_analytics_empty_title"))
        assertFalse(analyticsSource.contains("NiroEmptyState("))
    }

    @Test
    fun markdownCodeAndTablesUseTwoToneStudioContainers() {
        val markdownSource = appMainRoot().resolve("ui/components/Markdown.kt").readText()
        assertTrue(markdownSource.contains("R.string.niro_code_lines_count"))
        assertTrue(markdownSource.contains("FlagshipSpacing.codeHeaderMinHeight"))
        assertTrue(markdownSource.contains("oddRowFill"))
        assertTrue(markdownSource.contains("evenRowFill"))
    }
}
