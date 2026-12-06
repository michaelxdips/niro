package com.niro.chat.ui

import com.niro.chat.ui.components.resolveToolbarModelDisplay
import com.niro.chat.ui.modes.shouldUseCompactModePicker
import com.niro.chat.ui.shell.shouldUseCompactPanelPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Fix 3 (§14.3.5): model pill, response mode selector, and Workspace panel selector keep
 * legible labels and switch to compact single-choice pickers at 200% font while preserving the
 * multi-tab horizontal layout at 1280dp @ 100%.
 */
class LargeFontControlsPolicyTest {

    @Test
    fun toolbarModelDisplayCompactsOnlyUnsetPlaceholderUnderConstrainedWidthOr200PercentFont() {
        assertEquals(
            "Model",
            resolveToolbarModelDisplay(
                modelLabel = "No model selected",
                hasActiveModel = false,
                compactNoModelLabel = "Model",
                fontScale = 2.0f,
                availableWidthDp = 220f,
            ),
        )
        assertEquals(
            "No model selected",
            resolveToolbarModelDisplay(
                modelLabel = "No model selected",
                hasActiveModel = false,
                compactNoModelLabel = "Model",
                fontScale = 1.0f,
                availableWidthDp = 420f,
            ),
        )
        assertEquals(
            "gpt-5-mini",
            resolveToolbarModelDisplay(
                modelLabel = "gpt-5-mini",
                hasActiveModel = true,
                compactNoModelLabel = "Model",
                fontScale = 2.0f,
                availableWidthDp = 180f,
            ),
        )
    }

    @Test
    fun modePickerSwitchesToReadableSingleSelectorAt200PercentOn360And841Dp() {
        assertTrue(shouldUseCompactModePicker(availableWidthDp = 360f, fontScale = 2.0f))
        assertTrue(shouldUseCompactModePicker(availableWidthDp = 450f, fontScale = 2.0f))
        assertFalse(shouldUseCompactModePicker(availableWidthDp = 360f, fontScale = 1.0f))
        assertFalse(shouldUseCompactModePicker(availableWidthDp = 640f, fontScale = 1.0f))
    }

    @Test
    fun workspacePanelSwitcherUsesDropdownPickerOn841DpAt200PercentAndTabBarOn1280DpAt100Percent() {
        assertTrue(shouldUseCompactPanelPicker(availableWidthDp = 290f, fontScale = 2.0f))
        assertFalse(shouldUseCompactPanelPicker(availableWidthDp = 480f, fontScale = 1.0f))
    }
}
