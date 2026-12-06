package com.niro.chat.ui.theme

import androidx.annotation.StringRes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.niro.chat.R
import kotlin.math.abs

/**
 * Design tokens for Niro's flagship adaptive UI layer.
 *
 * Kept inside `ui/theme` so every dimension, corner radius, opacity, elevation, and curated swatch
 * stays centrally auditable and passes [NiroTokenEnforcementTest].
 */
object FlagshipSpacing {
    val hairlineBorder = 1.dp
    val accentBorder = 2.dp
    val capsuleElevation = 3.dp
    val toolbarPillMinHeight = 44.dp
    val toolbarPillMaxWidth = 220.dp
    val toolbarEdgeScrimHeight = 16.dp
    val composerTopScrimHeight = 20.dp
    val composerBottomFloat = 10.dp
    val effortPillMinHeight = 36.dp
    val effortPillHorizontalPad = 10.dp
    val effortPillIconSize = 16.dp

    val starterCardMinHeight = 72.dp
    val starterGridBreakpoint = 340.dp
    val starterIconContainerSize = 32.dp
    val monogramBadgeSize = 48.dp
    val monogramInnerGlyphSize = 24.dp
    val emptyEnterOffsetY = 18.dp

    val thinkingAccentBarWidth = 3.dp
    val thinkingHeaderMinHeight = 48.dp
    val thinkingMaxHeight = 280.dp
    val thinkingSpinnerSize = 14.dp
    val thinkingSpinnerStroke = 2.dp

    val actionRowIconSize = 36.dp
    val actionRowGlyphSize = 18.dp
    val miniBadgeDotSize = 8.dp
    val miniPreviewUserMaxWidth = 220.dp
    val miniPreviewIconSize = 16.dp
    val miniPreviewButtonSize = 36.dp

    val drawerSearchHeight = 48.dp
    val drawerPillarPillHeight = 48.dp
    val drawerPillarCorner = 14.dp
    val drawerActiveIndicatorWidth = 3.dp
    val drawerFooterPadding = 12.dp
    val drawerEmptyIconBoxSize = 44.dp

    val splitterTouchWidth = 28.dp
    val splitterVisualWidth = 1.dp
    val splitterHandleWidth = 3.dp
    val splitterHandleHeight = 32.dp
    val splitterHandleDragHeight = 44.dp
    val splitterHandleCorner = 2.dp
    val livePanelFadeWidth = 24.dp
    val livePanelTabMinHeight = 44.dp
    val livePanelTabHorizontalPad = 10.dp
    val livePanelTabVerticalPad = 6.dp
    val railCollapsedWidth = 76.dp
    val railExpandedWidth = 224.dp
    val sidebarCollapsedWidth = 76.dp
    val sidebarExpandedWidth = 224.dp
    val sidebarItemHeight = 48.dp
    val sidebarItemCorner = 14.dp
    val sidebarBrandHeight = 52.dp
    val sidebarMonogramSize = 30.dp
    val sidebarCollapsedPillWidth = 52.dp
    val sidebarCollapsedPillHeight = 32.dp

    val presetCardMinWidth = 96.dp
    val presetCardSwatchHeight = 44.dp
    val presetCardBorderWidth = 2.dp
    val presetCardCorner = 18.dp
    val presetCheckmarkSize = 18.dp
    val presetBadgeOverlayPad = 6.dp
    val presetBadgeContainerSize = 22.dp
    val curatedSwatchSize = 36.dp
    val curatedSwatchGridSize = 40.dp
    val curatedSwatchTargetSize = 48.dp
    val curatedSwatchBorder = 2.dp
    val settingsIconBadgeSize = 36.dp
    val settingsIconBadgeGlyph = 20.dp
    val sliderBadgeMinWidth = 52.dp
    val sliderPresetChipHeight = 44.dp
    val segmentedMinHeight = 48.dp
    val slidingPillPadding = 4.dp
    val sheetGridIconBoxSize = 44.dp

    val tableMinColWidth = 72.dp
    val tableMaxColWidth = 220.dp
    val citationMaxWidth = 180.dp
    val capsuleMaxHeight = 260.dp
    val dialogJsonMaxHeight = 220.dp
    val narrowBreakpoint = 380.dp

    val zeroDp = 0.dp
    val shimmerWidthDp = 180.dp
    val livePreviewUserBubbleBase = 16.dp
    val livePreviewUserBubbleCutBase = 6.dp
    val livePreviewComposerBase = 28.dp

    val emptyMedallionSize = 56.dp
    val emptyMedallionCorner = 18.dp
    val emptyMedallionGlyph = 26.dp
    val emptyStateMaxWidth = 360.dp
    val emptyBannerIconSize = 40.dp
    val emptyBannerGlyphSize = 20.dp

    val analyticsBarHeight = 10.dp
    val analyticsTileMinHeight = 76.dp
    val analyticsCountWidth = 64.dp

    val sidebarActiveIndicatorWidth = 3.dp
    val sidebarActiveIndicatorHeight = 20.dp
    val livePanelExpandPillWidth = 36.dp
    val livePanelExpandPillHeight = 56.dp

    val codeHeaderMinHeight = 40.dp
    val codeCopyPillHorizontalPad = 10.dp
    val codeCopyPillVerticalPad = 6.dp
}

object FlagshipTypographyTokens {
    val navLabelSp = 12.sp
    val starterTitleLineHeight = 20.sp
}

object FlagshipAlpha {
    const val opaque = 1f
    const val transparent = 0f
    const val scrimSoft = 0.90f
    const val scrimMid = 0.52f
    const val scrimTransparent = 0.0f
    const val shimmerBase = 0.0f
    const val shimmerPeak = 0.16f
    const val borderSubtle = 0.55f
    const val borderMedium = 0.72f
    const val borderStrong = 0.92f
    const val borderControl = 0.85f
    const val surfaceTintSoft = 0.12f
    const val errorFieldFill = 0.20f
    const val rowDisabledText = 0.55f
    const val dividerLine = 0.45f
    const val menuBorderAlpha = 0.72f
    const val menuDisabledAlpha = 0.48f
    const val thinkingRail = 0.85f
    const val dividerSoft = 0.45f
    const val disabledContent = 0.48f
    const val disabledIcon = 0.48f
    const val pressScale = 0.965f
    const val pressScaleStrong = 0.94f
    const val normalScale = 1f
    const val navScalePop = 0.96f
    const val navFadeAlpha = 0.35f
    const val toolbarScrolledHairline = 0.75f
    const val toolbarIdleHairline = 0.0f
    const val splitterHandleAlpha = 0.72f
    const val splitterHandleActiveAlpha = 0.95f
    const val presetBadgeBgAlpha = 0.96f
    const val pillTrackAlpha = 0.90f
    const val sliderInactiveTickAlpha = 0.55f
    const val reducedMotionProgress = 0.72f
    const val typingDotMinAlpha = 0.25f
    const val codeDividerAlpha = 0.50f
}

/** Clean-room curated accent seeds for Theme Studio quick swatches. */
data class CuratedSeedSwatch(
    val id: String,
    val labelKey: String,
    val argb: Long,
    @StringRes val labelRes: Int = 0,
)

object FlagshipPaletteSwatches {
    val entries: List<CuratedSeedSwatch> = listOf(
        CuratedSeedSwatch("evergreen", "Evergreen", 0xFF1F5D45L, R.string.niro_swatch_evergreen),
        CuratedSeedSwatch("moss", "Moss", 0xFF3E6B48L, R.string.niro_swatch_moss),
        CuratedSeedSwatch("teal", "Slate Teal", 0xFF285E6BL, R.string.niro_swatch_teal),
        CuratedSeedSwatch("terracotta", "Terracotta", 0xFF9A4C3AL, R.string.niro_swatch_terracotta),
        CuratedSeedSwatch("amber", "Warm Amber", 0xFF8C5D1FL, R.string.niro_swatch_amber),
        CuratedSeedSwatch("indigo", "Indigo Ink", 0xFF3A4F8AL, R.string.niro_swatch_indigo),
        CuratedSeedSwatch("plum", "Plum Studio", 0xFF6B3E6BL, R.string.niro_swatch_plum),
        CuratedSeedSwatch("graphite", "Graphite", 0xFF47555EL, R.string.niro_swatch_graphite),
    )
}

object FlagshipSplitPane {
    const val defaultRatio = 0.62f
    const val minRatio = 0.42f
    const val maxRatio = 0.72f
    const val snapMidpoint = 0.50f
    const val snapThreshold = 0.025f
}

/** Clamps tablet chat/live-panel split ratio and snaps gently to 50/50 around midpoint. */
fun clampAndSnapSplitRatio(raw: Float): Float {
    val clamped = raw.coerceIn(FlagshipSplitPane.minRatio, FlagshipSplitPane.maxRatio)
    return if (abs(clamped - FlagshipSplitPane.snapMidpoint) <= FlagshipSplitPane.snapThreshold) {
        FlagshipSplitPane.snapMidpoint
    } else {
        clamped
    }
}
