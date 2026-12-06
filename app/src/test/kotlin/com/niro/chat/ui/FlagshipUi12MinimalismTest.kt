package com.niro.chat.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural minimalism and deduplication verification for UI-12 across Chat, Toolbar, Assistant
 * Turn Actions, Drawer, Tablet Sidebar, Settings Home, Appearance, Theme Studio, Usage Analytics,
 * and Tasks.
 */
class FlagshipUi12MinimalismTest {

    private fun appMainRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat") }
            .first { it.isDirectory }
    }

    @Test
    fun chatSurfaceRemovesDuplicateModelChipAndQuickSheetControls() {
        val source = appMainRoot().resolve("ui/chat/ChatSurface.kt").readText()
        assertFalse(source.contains("chat.empty.modelChip"))
        val sheetStart = source.indexOf("private fun QuickModelRunSheet(")
        assertTrue(sheetStart > 0)
        val sheetBody = source.substring(sheetStart)
        assertFalse(sheetBody.contains("NiroSegmentedSelector("))
        assertFalse(sheetBody.contains("NiroTactileSlider("))
    }

    @Test
    fun toolbarGatesNewChatButtonAndOmitsDuplicateModelSelectorMenuItem() {
        val source = appMainRoot().resolve("ui/components/Toolbar.kt").readText()
        assertTrue(source.contains("showNewChatButton: Boolean"))
        assertTrue(source.contains("showSettingsInMenu: Boolean"))
        assertFalse(source.contains("R.string.niro_nav_model_selector"))
    }

    @Test
    fun assistantInlineBarOmitsDuplicateCopyAndRegenerateFromOverflowMenu() {
        val source = appMainRoot().resolve("ui/components/MessageParts.kt").readText()
        val start = source.indexOf("private fun AssistantInlineActionBar(")
        val end = source.indexOf("private fun TurnActions(", start)
        assertTrue(start > 0 && end > start)
        val body = source.substring(start, end)
        assertTrue(body.contains("onCopy = null"))
        assertTrue(body.contains("onRegenerate = null"))
    }

    @Test
    fun shellDrawerRemovesQuickSwitchSheetAndProvidesCompactFlag() {
        val source = appMainRoot().resolve("ui/shell/NiroWorkspaceShell.kt").readText()
        assertFalse(source.contains("shell.quickSwitch"))
        assertTrue(source.contains("LocalNiroCompactDrawer"))
    }

    @Test
    fun settingsHeroAndAppearanceEliminateDuplicateThemeAndColorControls() {
        val source = appMainRoot().resolve("ui/settings/SettingsScreens.kt").readText()
        val heroStart = source.indexOf("private fun SettingsHeroSummaryCard(")
        val heroEnd = source.indexOf("private fun activeModelSummary(", heroStart)
        assertTrue(heroStart > 0 && heroEnd > heroStart)
        val heroBody = source.substring(heroStart, heroEnd)
        assertFalse(heroBody.contains("NiroTonalButton("))

        val appearanceStart = source.indexOf("fun AppearanceScreen(")
        val appearanceEnd = source.indexOf("private fun themeModeShortLabel(", appearanceStart)
        assertTrue(appearanceStart > 0 && appearanceEnd > appearanceStart)
        val appearanceBody = source.substring(appearanceStart, appearanceEnd)
        assertFalse(appearanceBody.contains("R.string.niro_appearance_colour"))
        assertFalse(appearanceBody.contains("PalettePreview("))
    }

    @Test
    fun themeStudioUsesExpandableCustomHexAndRemovesDummyBottomPreviews() {
        val source = appMainRoot().resolve("ui/settings/ThemeStudioScreen.kt").readText()
        assertTrue(source.contains("R.string.niro_theme_custom_hex_title"))
        assertTrue(source.contains("theme.customHex.toggle"))
        assertFalse(source.contains("ShapePreview("))
        assertFalse(source.contains("ThemePreview("))
    }

    @Test
    fun analyticsAndTasksEliminateDuplicateHeadersAndActions() {
        val analyticsSource = appMainRoot().resolve("ui/settings/UsageAnalyticsScreen.kt").readText()
        assertTrue(analyticsSource.contains("R.string.niro_analytics_overview"))
        assertFalse(analyticsSource.contains("SettingsGroup(header = context.getString(R.string.niro_analytics_title))"))

        val tasksSource = appMainRoot().resolve("ui/tasks/TasksScreen.kt").readText()
        val emptyStart = tasksSource.indexOf("items.isEmpty()")
        val listStart = tasksSource.indexOf("else -> LazyColumn(", emptyStart)
        assertTrue(emptyStart > 0 && listStart > emptyStart)
        val emptyBody = tasksSource.substring(emptyStart, listStart)
        assertFalse(emptyBody.contains("NiroPrimaryButton("))
    }
}
