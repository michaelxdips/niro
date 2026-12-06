package com.niro.chat.ui.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Fix 2 (§14.3.5): rail Settings/Theme Studio footer visibility and single-path fallback to
 * the toolbar overflow across short windows (`841x700`, `660x500`), IME height reductions, and
 * normal tablet (`1280x800`) bounds.
 */
class ShortWindowSettingsPolicyTest {

    @Test
    fun railPinsUtilityFooterOnShort841And660WindowsAt200PercentFont() {
        // After status bar + nav bar on 841x700dp and 660x500dp, rail height is ~430-630dp.
        assertTrue(railCanShowUtilityFooter(availableHeightDp = 620f, fontScale = 2.0f))
        assertTrue(railCanShowUtilityFooter(availableHeightDp = 430f, fontScale = 2.0f))
        assertTrue(railCanShowUtilityFooter(availableHeightDp = 320f, fontScale = 2.0f))
    }

    @Test
    fun railYieldsSettingsToToolbarOverflowWhenImeCrushesHeight() {
        // When an active IME shrinks available rail height below 320dp at 200% font,
        // the rail drops its utility footer so destinations remain usable and Toolbar surfaces it.
        assertFalse(railCanShowUtilityFooter(availableHeightDp = 240f, fontScale = 2.0f))
        assertFalse(railCanShowUtilityFooter(availableHeightDp = 220f, fontScale = 1.0f))
    }

    @Test
    fun normalTabletAndMediumDefaultHeightsKeepFooterInRailAndAvoidDuplicateMenu() {
        assertTrue(railCanShowUtilityFooter(availableHeightDp = 740f, fontScale = 1.0f))
        assertTrue(railCanShowUtilityFooter(availableHeightDp = 300f, fontScale = 1.0f))
    }
}
