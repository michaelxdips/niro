package com.niro.chat.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.components.NiroBadge
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroHapticKind
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroMonogramIcon
import com.niro.chat.ui.components.NiroSlidingPillBar
import com.niro.chat.ui.components.niroPressScale
import com.niro.chat.ui.components.rememberNiroHaptics
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.FlagshipSplitPane
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.clampAndSnapSplitRatio
import kotlinx.coroutines.launch

/** Pure helper: the split-pane live panel belongs exclusively to the Chat pillar. */
internal fun isLivePanelRoute(selectedRoute: String): Boolean = selectedRoute == NiroRoutes.CHAT

/**
 * Pure policy: decides whether the left rail/sidebar has enough post-inset height to pin both
 * Theme Studio and Settings at the bottom (`>= 48dp` targets) alongside a scrollable destination
 * list. When vertical room drops below this floor (e.g. IME open on a short window), the toolbar
 * overflow takes over Settings and Theme Studio so exactly one primary entry point is active.
 */
internal fun railCanShowUtilityFooter(availableHeightDp: Float, fontScale: Float): Boolean =
    availableHeightDp >= if (fontScale >= 1.5f) 320f else 280f

/** True when [NiroWorkspaceShell] hosts a visible navigation rail/sidebar (MEDIUM or EXPANDED). */
val LocalNiroHasNavigationRail = compositionLocalOf { false }

/** True when the left rail/sidebar currently renders the Settings and Theme Studio footer. */
val LocalNiroRailOffersSettings = compositionLocalOf { false }

/** True when the navigation drawer belongs to the compact phone modal sheet. */
val LocalNiroCompactDrawer = compositionLocalOf { true }

/**
 * Adaptive workspace shell.
 *
 * Compact windows receive a single unified [ModalDrawerSheet] combining compact 5-pillar navigation
 * and the scrollable history list. Medium foldables show a collapsible navigation rail, and Expanded
 * tablets add a spring-animated draggable split-pane workspace with a sliding pill switcher.
 */
@Composable
fun NiroWorkspaceShell(
    selectedRoute: String,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
    destinations: List<NiroPillar> = NiroShellModel.installed,
    drawerState: DrawerState = rememberDrawerState(DrawerValue.Closed),
    drawerExtra: (@Composable ColumnScope.() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null,
    onNewChat: (() -> Unit)? = null,
    onOpenThemeStudio: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    livePanel: (@Composable () -> Unit)? = null,
    livePanelKind: NiroLivePanelKind = NiroLivePanelKind.ARTIFACT,
    onSelectLivePanel: ((NiroLivePanelKind) -> Unit)? = null,
    livePanelExpanded: Boolean = true,
    onLivePanelExpandedChange: ((Boolean) -> Unit)? = null,
    content: @Composable (Boolean) -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().testTag("shell")) {
        val windowClass = NiroShellModel.windowClass(maxWidth.value)
        val scopedLivePanel = if (isLivePanelRoute(selectedRoute)) livePanel else null
        NiroAdaptiveDrawer(
            compact = windowClass == NiroWindowClass.COMPACT,
            drawerState = drawerState,
            drawerExtra = drawerExtra,
            compactDrawer = {
                NiroPillarDrawer(
                    destinations = destinations,
                    selectedRoute = selectedRoute,
                    onSelectRoute = onSelectRoute,
                    extra = drawerExtra,
                )
            },
        ) {
            when (windowClass) {
                NiroWindowClass.COMPACT -> content(false)
                NiroWindowClass.MEDIUM, NiroWindowClass.EXPANDED -> NiroRailWorkspace(
                    expanded = windowClass == NiroWindowClass.EXPANDED,
                    destinations = destinations,
                    selectedRoute = selectedRoute,
                    onSelectRoute = onSelectRoute,
                    livePanel = scopedLivePanel,
                    livePanelKind = livePanelKind,
                    onSelectLivePanel = onSelectLivePanel,
                    livePanelExpanded = livePanelExpanded,
                    onLivePanelExpandedChange = onLivePanelExpandedChange,
                    onOpenHistory = if (drawerExtra != null) onOpenHistory else null,
                    onNewChat = onNewChat,
                    onOpenThemeStudio = onOpenThemeStudio,
                    onOpenSettings = onOpenSettings,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun NiroAdaptiveDrawer(
    compact: Boolean,
    drawerState: DrawerState,
    drawerExtra: (@Composable ColumnScope.() -> Unit)?,
    compactDrawer: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!compact && drawerExtra == null) {
        content()
        return
    }
    val scope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = drawerState,
        // The rail remains the navigation surface at larger widths; history opens on request.
        gesturesEnabled = compact || drawerState.isOpen,
        drawerContent = {
            CompositionLocalProvider(LocalNiroCompactDrawer provides compact) {
                if (compact) {
                    compactDrawer()
                } else if (drawerExtra != null) {
                    ModalDrawerSheet(modifier = Modifier.testTag("shell.historyDrawer")) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = NiroSpacing.lg,
                                        end = NiroSpacing.xs,
                                        top = NiroSpacing.sm,
                                        bottom = NiroSpacing.xs,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.niro_drawer_history_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics { heading() },
                                )
                                NiroIconButton(
                                    icon = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.niro_drawer_close),
                                    onClick = { scope.launch { drawerState.close() } },
                                    modifier = Modifier.testTag("shell.historyDrawer.close"),
                                )
                            }
                            NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                            Column(modifier = Modifier.weight(1f).fillMaxWidth(), content = drawerExtra)
                        }
                    }
                }
            }
        },
        content = content,
    )
}

@Composable
private fun NiroRailWorkspace(
    expanded: Boolean,
    destinations: List<NiroPillar>,
    selectedRoute: String,
    onSelectRoute: (String) -> Unit,
    livePanel: (@Composable () -> Unit)?,
    livePanelKind: NiroLivePanelKind,
    onSelectLivePanel: ((NiroLivePanelKind) -> Unit)?,
    livePanelExpanded: Boolean,
    onLivePanelExpandedChange: ((Boolean) -> Unit)?,
    onOpenHistory: (() -> Unit)?,
    onNewChat: (() -> Unit)?,
    onOpenThemeStudio: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    content: @Composable (Boolean) -> Unit,
) {
    val haptics = rememberNiroHaptics()
    var splitRatio by rememberSaveable { mutableFloatStateOf(FlagshipSplitPane.defaultRatio) }
    var splitWidthPx by remember { mutableIntStateOf(0) }
    var snappedMid by remember { mutableStateOf(false) }
    var draggingSplit by remember { mutableStateOf(false) }
    var railOffersSettings by remember { mutableStateOf(true) }

    val showPanel = expanded && livePanel != null && livePanelExpanded
    val targetPanelFraction = if (showPanel) 1f - splitRatio else 0f
    val panelFraction by animateFloatAsState(
        targetValue = targetPanelFraction,
        animationSpec = NiroMotion.spatialStandard(),
        label = "livePanelFraction",
    )
    val splitterPillHeight by animateDpAsState(
        targetValue = if (draggingSplit) FlagshipSpacing.splitterHandleDragHeight else FlagshipSpacing.splitterHandleHeight,
        animationSpec = NiroMotion.spatialFast(),
        label = "splitterPillHeight",
    )
    val splitterPillAlpha by animateFloatAsState(
        targetValue = if (draggingSplit) FlagshipAlpha.splitterHandleActiveAlpha else FlagshipAlpha.splitterHandleAlpha,
        animationSpec = NiroMotion.effectsQuick(),
        label = "splitterPillAlpha",
    )

    Row(Modifier.fillMaxSize()) {
        NiroCollapsibleRail(
            destinations = destinations,
            selectedRoute = selectedRoute,
            onSelectRoute = onSelectRoute,
            startExpanded = expanded,
            onOpenHistory = onOpenHistory,
            onNewChat = onNewChat,
            onOpenThemeStudio = onOpenThemeStudio,
            onOpenSettings = onOpenSettings,
            onUtilityFooterVisibilityChange = { visible -> railOffersSettings = visible },
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { splitWidthPx = it.width },
        ) {
            val chatWeight = (1f - panelFraction).coerceIn(FlagshipSplitPane.minRatio, 1f)
            CompositionLocalProvider(
                LocalNiroHasNavigationRail provides true,
                LocalNiroRailOffersSettings provides railOffersSettings,
            ) {
                Box(Modifier.weight(chatWeight).fillMaxHeight()) { content(expanded) }
            }

            if (expanded && livePanel != null) {
                if (panelFraction > 0.01f) {
                    val splitDesc = stringResource(R.string.niro_split_handle_desc)
                    Box(
                        modifier = Modifier
                            .width(FlagshipSpacing.splitterTouchWidth)
                            .fillMaxHeight()
                            .pointerInput(splitWidthPx) {
                                detectHorizontalDragGestures(
                                    onDragStart = { draggingSplit = true },
                                    onDragEnd = { draggingSplit = false },
                                    onDragCancel = { draggingSplit = false },
                                ) { _, dragAmount ->
                                    if (splitWidthPx <= 0) return@detectHorizontalDragGestures
                                    val candidate = splitRatio + (dragAmount / splitWidthPx.toFloat())
                                    val next = clampAndSnapSplitRatio(candidate)
                                    val nowSnapped = next == FlagshipSplitPane.snapMidpoint
                                    if (nowSnapped && !snappedMid) {
                                        haptics(NiroHapticKind.TICK)
                                    }
                                    snappedMid = nowSnapped
                                    splitRatio = next
                                }
                            }
                            .semantics { contentDescription = splitDesc }
                            .testTag("shell.splitHandle"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(FlagshipSpacing.splitterVisualWidth)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.dividerSoft)),
                        )
                        Box(
                            modifier = Modifier
                                .width(FlagshipSpacing.splitterHandleWidth)
                                .height(splitterPillHeight)
                                .clip(RoundedCornerShape(FlagshipSpacing.splitterHandleCorner))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = splitterPillAlpha)),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(panelFraction)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .testTag("shell.livePanel"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = NiroSpacing.md,
                                    end = NiroSpacing.xs,
                                    top = NiroSpacing.xs,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.niro_panel_workspace_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            if (onLivePanelExpandedChange != null) {
                                val panelState = stringResource(R.string.niro_nav_expanded)
                                NiroIconButton(
                                    icon = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.niro_nav_collapse_workspace),
                                    onClick = { onLivePanelExpandedChange(false) },
                                    modifier = Modifier
                                        .testTag("shell.livePanel.collapse")
                                        .semantics { stateDescription = panelState },
                                )
                            }
                        }
                        if (onSelectLivePanel != null) {
                            NiroLivePanelSwitcher(
                                current = livePanelKind,
                                onSelect = onSelectLivePanel,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = NiroSpacing.sm,
                                        end = NiroSpacing.sm,
                                        bottom = NiroSpacing.sm,
                                    ),
                            )
                        }
                        NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                        Box(Modifier.weight(1f)) { livePanel() }
                    }
                } else if (!livePanelExpanded && onLivePanelExpandedChange != null) {
                    val panelState = stringResource(R.string.niro_nav_collapsed)
                    val expandDesc = stringResource(R.string.niro_nav_expand_workspace)
                    Box(
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(top = NiroSpacing.sm, end = NiroSpacing.xs),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = NiroSpacing.minTouchTarget,
                                    minHeight = NiroSpacing.minTouchTarget,
                                )
                                .niroPressScale()
                                .clip(NiroShapeTokens.pill)
                                .niroFocusRing(NiroShapeTokens.pill)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh, NiroShapeTokens.pill)
                                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                                .clickable(role = Role.Button) { onLivePanelExpandedChange(true) }
                                .semantics {
                                    contentDescription = expandDesc
                                    stateDescription = panelState
                                }
                                .testTag("shell.livePanel.expand"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Single-container unified drawer used by compact windows. */
@Composable
fun NiroPillarDrawer(
    destinations: List<NiroPillar>,
    selectedRoute: String,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val haptics = rememberNiroHaptics()

    ModalDrawerSheet(modifier = modifier.testTag("shell.drawer")) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = NiroSpacing.lg, end = NiroSpacing.md, top = NiroSpacing.lg, bottom = NiroSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                Box(
                    modifier = Modifier
                        .size(FlagshipSpacing.sidebarMonogramSize)
                        .clip(NiroShapeTokens.pill)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle),
                    contentAlignment = Alignment.Center,
                ) {
                    NiroMonogramIcon(
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(FlagshipSpacing.effortPillIconSize),
                    )
                }
                Text(
                    text = "Niro",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                destinations.forEach { pillar ->
                    val isSelected = pillar.route == selectedRoute
                    val container by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        animationSpec = NiroMotion.effectsQuick(),
                        label = "drawerPillarBg",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = NiroMotion.effectsQuick(),
                        label = "drawerPillarFg",
                    )
                    val pillarShape = RoundedCornerShape(FlagshipSpacing.drawerPillarCorner)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                            .niroPressScale()
                            .clip(pillarShape)
                            .niroFocusRing(pillarShape)
                            .background(container)
                            .clickable(role = Role.Button) {
                                haptics(NiroHapticKind.MODE_SWITCH)
                                onSelectRoute(pillar.route)
                            }
                            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                            .testTag("shell.dest.${pillar.route}"),
                    ) {
                        Icon(
                            imageVector = pillar.icon(),
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(NiroSpacing.supportingGlyph),
                        )
                        Spacer(Modifier.width(NiroSpacing.md))
                        Text(
                            text = pillar.localizedLabel(),
                            style = MaterialTheme.typography.titleSmall,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Spacer(Modifier.width(NiroSpacing.sm))
                            NiroBadge(text = stringResource(R.string.niro_nav_here))
                        }
                    }
                }
            }

            if (extra != null) {
                NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    extra()
                }
            }
        }
    }
}

/**
 * Adaptive flagship sidebar/rail: renders a clean left-aligned horizontal sidebar at tablet widths
 * ([FlagshipSpacing.sidebarExpandedWidth]) and a sleek compact icon+short-label rail on foldables
 * ([FlagshipSpacing.sidebarCollapsedWidth]), with spring-animated width transitions.
 */
@Composable
fun NiroCollapsibleRail(
    destinations: List<NiroPillar>,
    selectedRoute: String,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
    startExpanded: Boolean = false,
    onOpenHistory: (() -> Unit)? = null,
    onNewChat: (() -> Unit)? = null,
    onOpenThemeStudio: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onUtilityFooterVisibilityChange: (Boolean) -> Unit = {},
) {
    var expanded by rememberSaveable(startExpanded) { mutableStateOf(startExpanded) }
    androidx.compose.runtime.LaunchedEffect(startExpanded) {
        expanded = startExpanded
    }
    val haptics = rememberNiroHaptics()
    val density = LocalDensity.current
    val railWidth by animateDpAsState(
        targetValue = if (expanded) FlagshipSpacing.sidebarExpandedWidth else FlagshipSpacing.sidebarCollapsedWidth,
        animationSpec = NiroMotion.spatialStandard(),
        label = "railWidth",
    )

    Row(
        modifier = modifier
            .width(railWidth)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .testTag("shell.rail"),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(
                    horizontal = if (expanded) NiroSpacing.md else NiroSpacing.xs,
                    vertical = NiroSpacing.sm,
                ),
        ) {
            val showUtilityFooter = (onOpenThemeStudio != null || onOpenSettings != null) &&
                railCanShowUtilityFooter(maxHeight.value, density.fontScale)
            androidx.compose.runtime.LaunchedEffect(showUtilityFooter) {
                onUtilityFooterVisibilityChange(showUtilityFooter)
            }
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                if (expanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(FlagshipSpacing.sidebarBrandHeight)
                            .padding(start = NiroSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(FlagshipSpacing.sidebarMonogramSize)
                                .clip(NiroShapeTokens.pill)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            NiroMonogramIcon(
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(FlagshipSpacing.effortPillIconSize),
                            )
                        }
                        Text(
                            text = "Niro",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val railExpandedDesc = stringResource(R.string.niro_nav_expanded)
                        NiroIconButton(
                            icon = Icons.AutoMirrored.Filled.MenuOpen,
                            contentDescription = stringResource(R.string.niro_nav_collapse_navigation),
                            onClick = {
                                haptics(NiroHapticKind.MODE_SWITCH)
                                expanded = false
                            },
                            modifier = Modifier
                                .testTag("shell.rail.toggle")
                                .semantics { stateDescription = railExpandedDesc },
                        )
                    }

                    if (onNewChat != null) {
                        val newChatLabel = stringResource(R.string.niro_rail_new_chat)
                        val itemShape = RoundedCornerShape(FlagshipSpacing.sidebarItemCorner)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = FlagshipSpacing.sidebarItemHeight)
                                .niroPressScale()
                                .clip(itemShape)
                                .niroFocusRing(itemShape)
                                .background(MaterialTheme.colorScheme.primaryContainer, itemShape)
                                .niroHairline(itemShape, alpha = FlagshipAlpha.borderSubtle)
                                .clickable(role = Role.Button) {
                                    haptics(NiroHapticKind.CONFIRM)
                                    onNewChat()
                                }
                                .padding(horizontal = NiroSpacing.md)
                                .testTag("shell.rail.newChat")
                                .semantics { contentDescription = newChatLabel },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
                            )
                            Spacer(Modifier.width(NiroSpacing.md))
                            Text(
                                text = newChatLabel,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (onOpenHistory != null) {
                        val historyLabel = stringResource(R.string.niro_chat_open_history)
                        val itemShape = RoundedCornerShape(FlagshipSpacing.sidebarItemCorner)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = FlagshipSpacing.sidebarItemHeight)
                                .niroPressScale()
                                .clip(itemShape)
                                .niroFocusRing(itemShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh, itemShape)
                                .niroHairline(itemShape, alpha = FlagshipAlpha.borderSubtle)
                                .clickable(role = Role.Button) {
                                    haptics(NiroHapticKind.TICK)
                                    onOpenHistory()
                                }
                                .padding(horizontal = NiroSpacing.md)
                                .testTag("shell.rail.history")
                                .semantics { contentDescription = historyLabel },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
                            )
                            Spacer(Modifier.width(NiroSpacing.md))
                            Text(
                                text = historyLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("shell.rail.list"),
                        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    ) {
                        item(key = "section_workspace") {
                            Text(
                                text = stringResource(R.string.niro_rail_section_workspace),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                                    .semantics { heading() },
                            )
                        }
                        items(destinations, key = { it.route }) { pillar ->
                            val isSelected = pillar.route == selectedRoute
                            val accessibilityLabel = pillar.localizedLabel()
                            val containerColor by animateColorAsState(
                                targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                animationSpec = NiroMotion.effectsQuick(),
                                label = "sidebarItemBg",
                            )
                            val contentColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                animationSpec = NiroMotion.effectsQuick(),
                                label = "sidebarItemFg",
                            )
                            val itemShape = RoundedCornerShape(FlagshipSpacing.sidebarItemCorner)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = FlagshipSpacing.sidebarItemHeight)
                                    .niroPressScale()
                                    .clip(itemShape)
                                    .niroFocusRing(itemShape)
                                    .background(containerColor, itemShape)
                                    .clickable(role = Role.Button) {
                                        if (!isSelected) haptics(NiroHapticKind.MODE_SWITCH)
                                        onSelectRoute(pillar.route)
                                    }
                                    .padding(horizontal = NiroSpacing.md)
                                    .testTag("shell.rail.${pillar.route}")
                                    .semantics {
                                        contentDescription = accessibilityLabel
                                        selected = isSelected
                                    },
                            ) {
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .width(FlagshipSpacing.sidebarActiveIndicatorWidth)
                                            .height(FlagshipSpacing.sidebarActiveIndicatorHeight)
                                            .clip(NiroShapeTokens.pill)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                    Spacer(Modifier.width(NiroSpacing.sm))
                                }
                                Icon(
                                    imageVector = pillar.icon(),
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
                                )
                                Spacer(Modifier.width(NiroSpacing.md))
                                Text(
                                    text = accessibilityLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = contentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (showUtilityFooter) {
                        NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                        if (onOpenThemeStudio != null) {
                            SidebarUtilityRow(
                                label = stringResource(R.string.niro_drawer_theme_studio),
                                icon = Icons.Filled.Brush,
                                selected = selectedRoute == "settings/theme",
                                testTag = "shell.rail.themeStudio",
                                onClick = {
                                    haptics(NiroHapticKind.MODE_SWITCH)
                                    onOpenThemeStudio()
                                },
                            )
                        }
                        if (onOpenSettings != null) {
                            val isSettingsSelected = selectedRoute.startsWith("settings") && selectedRoute != "settings/theme"
                            SidebarUtilityRow(
                                label = stringResource(R.string.niro_settings_title),
                                icon = Icons.Filled.Settings,
                                selected = isSettingsSelected,
                                testTag = "shell.rail.settings",
                                onClick = {
                                    haptics(NiroHapticKind.MODE_SWITCH)
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                } else {
                    val railCollapsedDesc = stringResource(R.string.niro_nav_collapsed)
                    NiroIconButton(
                        icon = Icons.Filled.Menu,
                        contentDescription = stringResource(R.string.niro_nav_expand_navigation),
                        onClick = {
                            haptics(NiroHapticKind.MODE_SWITCH)
                            expanded = true
                        },
                        modifier = Modifier
                            .testTag("shell.rail.toggle")
                            .semantics { stateDescription = railCollapsedDesc },
                    )
                    if (onNewChat != null) {
                        NiroIconButton(
                            icon = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.niro_rail_new_chat),
                            onClick = {
                                haptics(NiroHapticKind.CONFIRM)
                                onNewChat()
                            },
                            container = true,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.testTag("shell.rail.newChat"),
                        )
                    }
                    if (onOpenHistory != null) {
                        NiroIconButton(
                            icon = Icons.Filled.History,
                            contentDescription = stringResource(R.string.niro_chat_open_history),
                            onClick = onOpenHistory,
                            modifier = Modifier.testTag("shell.rail.history"),
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("shell.rail.list"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    ) {
                        items(destinations, key = { it.route }) { pillar ->
                            val isSelected = pillar.route == selectedRoute
                            val accessibilityLabel = pillar.localizedLabel()
                            val shortLabel = pillar.localizedRailShortLabel()
                            val pillColor by animateColorAsState(
                                targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                animationSpec = NiroMotion.effectsQuick(),
                                label = "collapsedRailPill",
                            )
                            val contentColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                animationSpec = NiroMotion.effectsQuick(),
                                label = "collapsedRailFg",
                            )
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                                    .niroPressScale()
                                    .clip(NiroShapeTokens.field)
                                    .niroFocusRing(NiroShapeTokens.field)
                                    .clickable(role = Role.Button) {
                                        if (!isSelected) haptics(NiroHapticKind.MODE_SWITCH)
                                        onSelectRoute(pillar.route)
                                    }
                                    .padding(vertical = NiroSpacing.xs)
                                    .testTag("shell.rail.${pillar.route}")
                                    .semantics {
                                        contentDescription = accessibilityLabel
                                        selected = isSelected
                                    },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(FlagshipSpacing.sidebarCollapsedPillWidth)
                                        .height(FlagshipSpacing.sidebarCollapsedPillHeight)
                                        .clip(NiroShapeTokens.pill)
                                        .background(pillColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = pillar.icon(),
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
                                    )
                                }
                                Text(
                                    text = shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (showUtilityFooter) {
                        NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                        if (onOpenThemeStudio != null) {
                            val isThemeSelected = selectedRoute == "settings/theme"
                            NiroIconButton(
                                icon = Icons.Filled.Brush,
                                contentDescription = stringResource(R.string.niro_drawer_theme_studio),
                                onClick = {
                                    haptics(NiroHapticKind.MODE_SWITCH)
                                    onOpenThemeStudio()
                                },
                                container = isThemeSelected,
                                containerColor = if (isThemeSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                contentColor = if (isThemeSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("shell.rail.themeStudio"),
                            )
                        }
                        if (onOpenSettings != null) {
                            val isSettingsSelected = selectedRoute.startsWith("settings") && selectedRoute != "settings/theme"
                            NiroIconButton(
                                icon = Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.niro_settings_title),
                                onClick = {
                                    haptics(NiroHapticKind.MODE_SWITCH)
                                    onOpenSettings()
                                },
                                container = isSettingsSelected,
                                containerColor = if (isSettingsSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                contentColor = if (isSettingsSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("shell.rail.settings"),
                            )
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .width(FlagshipSpacing.splitterVisualWidth)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.dividerSoft)),
        )
    }
}

@Composable
private fun SidebarUtilityRow(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val itemShape = RoundedCornerShape(FlagshipSpacing.sidebarItemCorner)
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = NiroMotion.effectsQuick(),
        label = "sidebarUtilityBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "sidebarUtilityFg",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = FlagshipSpacing.sidebarItemHeight)
            .niroPressScale()
            .clip(itemShape)
            .niroFocusRing(itemShape)
            .background(containerColor, itemShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NiroSpacing.md)
            .testTag(testTag)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
        )
        Spacer(Modifier.width(NiroSpacing.md))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Pure policy: switches the 5-tab horizontal Workspace panel bar to a single dropdown picker when
 * pane width cannot fit all 5 labels cleanly (such as `841dp` split-pane at 200% font).
 */
internal fun shouldUseCompactPanelPicker(availableWidthDp: Float, fontScale: Float): Boolean =
    (fontScale >= 1.5f && availableWidthDp < 560f) || availableWidthDp < 360f

@Composable
private fun NiroLivePanelSwitcher(
    current: NiroLivePanelKind,
    onSelect: (NiroLivePanelKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (!shouldUseCompactPanelPicker(maxWidth.value, density.fontScale)) {
            NiroSlidingPillBar(
                options = NiroLivePanelKind.entries,
                selected = current,
                label = { it.localizedLabel() },
                onSelect = onSelect,
                scrollable = true,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                itemTestTag = { kind -> "shell.livePanel.${kind.name}" },
            )
        } else {
            val activeLabel = current.localizedLabel()
            val pickerDesc = stringResource(R.string.niro_panel_picker_desc, activeLabel)
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                        .niroPressScale()
                        .clip(NiroShapeTokens.pill)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, NiroShapeTokens.pill)
                        .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                        .niroFocusRing(NiroShapeTokens.pill)
                        .clickable(role = Role.Button) { menuOpen = true }
                        .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                        .testTag("shell.livePanel.picker")
                        .semantics(mergeDescendants = true) {
                            contentDescription = pickerDesc
                            stateDescription = activeLabel
                            selected = true
                        },
                ) {
                    Text(
                        text = activeLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                    )
                }
                NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    NiroLivePanelKind.entries.forEach { kind ->
                        val isSelected = kind == current
                        NiroMenuItem(
                            text = kind.localizedLabel(),
                            leadingIcon = if (isSelected) Icons.Filled.Check else null,
                            onClick = {
                                menuOpen = false
                                onSelect(kind)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                                .testTag("shell.livePanel.${kind.name}")
                                .semantics { selected = isSelected },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NiroPillar.localizedLabel(): String = stringResource(
    when (this) {
        NiroPillar.CHATS -> R.string.niro_pillar_chats
        NiroPillar.PROJECTS -> R.string.niro_pillar_projects
        NiroPillar.FILES -> R.string.niro_pillar_files
        NiroPillar.TASKS -> R.string.niro_pillar_tasks
        NiroPillar.AGENT_BRAIN -> R.string.niro_pillar_agent_brain
    },
)

@Composable
private fun NiroPillar.localizedRailShortLabel(): String = stringResource(
    when (this) {
        NiroPillar.CHATS -> R.string.niro_pillar_chats
        NiroPillar.PROJECTS -> R.string.niro_pillar_projects
        NiroPillar.FILES -> R.string.niro_rail_files_short
        NiroPillar.TASKS -> R.string.niro_pillar_tasks
        NiroPillar.AGENT_BRAIN -> R.string.niro_rail_brain_short
    },
)

@Composable
private fun NiroPillar.localizedSupporting(): String = stringResource(
    when (this) {
        NiroPillar.CHATS -> R.string.niro_pillar_chats_description
        NiroPillar.PROJECTS -> R.string.niro_pillar_projects_description
        NiroPillar.FILES -> R.string.niro_pillar_files_description
        NiroPillar.TASKS -> R.string.niro_pillar_tasks_description
        NiroPillar.AGENT_BRAIN -> R.string.niro_pillar_agent_brain_description
    },
)

@Composable
private fun NiroLivePanelKind.localizedLabel(): String = stringResource(
    when (this) {
        NiroLivePanelKind.ARTIFACT -> R.string.niro_panel_artifact
        NiroLivePanelKind.CANVAS -> R.string.niro_panel_canvas
        NiroLivePanelKind.FILES -> R.string.niro_panel_files
        NiroLivePanelKind.SUBAGENT -> R.string.niro_panel_subagent_short
        NiroLivePanelKind.COMPARE -> R.string.niro_panel_compare
    },
)

/** Icons are UI, not model: the enum stays testable on the JVM without Compose. */
@Composable
internal fun NiroPillar.icon(): ImageVector = when (this) {
    NiroPillar.CHATS -> Icons.Filled.ChatBubbleOutline
    NiroPillar.PROJECTS -> Icons.Filled.Folder
    NiroPillar.FILES -> Icons.Filled.InsertDriveFile
    NiroPillar.TASKS -> Icons.Filled.Checklist
    NiroPillar.AGENT_BRAIN -> Icons.Filled.Psychology
}
