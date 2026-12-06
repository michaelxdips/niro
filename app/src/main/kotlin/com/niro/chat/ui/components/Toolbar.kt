package com.niro.chat.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline

/**
 * Pure policy: shortens only the placeholder `"No model selected"` label when available toolbar
 * width cannot fit the full phrase at large font scales (preserving the full label in talkback).
 */
internal fun resolveToolbarModelDisplay(
    modelLabel: String,
    hasActiveModel: Boolean,
    compactNoModelLabel: String,
    fontScale: Float,
    availableWidthDp: Float,
): String = if (!hasActiveModel && (fontScale >= 1.5f || availableWidthDp < 200f)) {
    compactNoModelLabel
} else {
    modelLabel
}

/**
 * Flagship floating chat toolbar:
 * - Left: drawer trigger (or spacer on wide rail workspaces where history lives on the rail)
 * - Center: tactile Model & Run Pill that surfaces the active model at a glance and opens the
 *   Quick Model & Run Sheet without crowding the composer bar below
 * - Right: crisp capsule holding New Chat and Overflow actions
 */
@Composable
fun FloatingToolbar(
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onOpenCompare: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenCanvas: (() -> Unit)? = null,
    modelLabel: String = "",
    hasActiveModel: Boolean = false,
    scrolled: Boolean = false,
    showDrawerButton: Boolean = true,
    showNewChatButton: Boolean = true,
    showSettingsInMenu: Boolean = showDrawerButton,
    onOpenThemeStudio: (() -> Unit)? = null,
    onOpenQuickModelSheet: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val hairlineAlpha by animateFloatAsState(
        targetValue = if (scrolled) FlagshipAlpha.toolbarScrolledHairline else FlagshipAlpha.borderSubtle,
        animationSpec = NiroMotion.effectsQuick(),
        label = "toolbarHairline",
    )
    val pillContainer by animateColorAsState(
        targetValue = if (scrolled) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "toolbarPillContainer",
    )

    if (showDrawerButton) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .testTag("chat.toolbar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            NiroIconButton(
                icon = Icons.Filled.Menu,
                contentDescription = stringResource(R.string.niro_nav_open_drawer),
                onClick = onOpenDrawer,
                container = true,
                containerColor = pillContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .niroHairline(NiroShapeTokens.pill, alpha = hairlineAlpha)
                    .testTag("chat.toolbar.drawer"),
            )

            BoxWithConstraints(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                val density = LocalDensity.current
                val compactNoModelLabel = stringResource(R.string.niro_toolbar_select_model_short)
                val visibleModelLabel = resolveToolbarModelDisplay(
                    modelLabel = modelLabel,
                    hasActiveModel = hasActiveModel,
                    compactNoModelLabel = compactNoModelLabel,
                    fontScale = density.fontScale,
                    availableWidthDp = maxWidth.value,
                )
                ToolbarModelPill(
                    modelLabel = visibleModelLabel,
                    accessibilityModelLabel = modelLabel,
                    hasActiveModel = hasActiveModel,
                    showLeadingDot = !(density.fontScale >= 1.5f && maxWidth.value < 190f),
                    pillContainer = pillContainer,
                    hairlineAlpha = hairlineAlpha,
                    onClick = { (onOpenQuickModelSheet ?: onOpenModelSelector).invoke() },
                )
            }

            ToolbarActionCapsule(
                pillContainer = pillContainer,
                hairlineAlpha = hairlineAlpha,
                showNewChatButton = showNewChatButton,
                showSettingsInMenu = showSettingsInMenu,
                onNewChat = onNewChat,
                menuOpen = menuOpen,
                onMenuOpenChange = { menuOpen = it },
                onOpenSettings = onOpenSettings,
                onOpenThemeStudio = onOpenThemeStudio,
                onOpenCompare = onOpenCompare,
                onOpenCanvas = onOpenCanvas,
            )
        }
    } else {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .testTag("chat.toolbar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            BoxWithConstraints(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                val density = LocalDensity.current
                val compactNoModelLabel = stringResource(R.string.niro_toolbar_select_model_short)
                val visibleModelLabel = resolveToolbarModelDisplay(
                    modelLabel = modelLabel,
                    hasActiveModel = hasActiveModel,
                    compactNoModelLabel = compactNoModelLabel,
                    fontScale = density.fontScale,
                    availableWidthDp = maxWidth.value,
                )
                ToolbarModelPill(
                    modelLabel = visibleModelLabel,
                    accessibilityModelLabel = modelLabel,
                    hasActiveModel = hasActiveModel,
                    showLeadingDot = !(density.fontScale >= 1.5f && maxWidth.value < 190f),
                    pillContainer = pillContainer,
                    hairlineAlpha = hairlineAlpha,
                    onClick = { (onOpenQuickModelSheet ?: onOpenModelSelector).invoke() },
                )
            }
            ToolbarActionCapsule(
                pillContainer = pillContainer,
                hairlineAlpha = hairlineAlpha,
                showNewChatButton = showNewChatButton,
                showSettingsInMenu = showSettingsInMenu,
                onNewChat = onNewChat,
                menuOpen = menuOpen,
                onMenuOpenChange = { menuOpen = it },
                onOpenSettings = onOpenSettings,
                onOpenThemeStudio = onOpenThemeStudio,
                onOpenCompare = onOpenCompare,
                onOpenCanvas = onOpenCanvas,
            )
        }
    }
}

@Composable
private fun ToolbarModelPill(
    modelLabel: String,
    accessibilityModelLabel: String,
    hasActiveModel: Boolean,
    showLeadingDot: Boolean,
    pillContainer: androidx.compose.ui.graphics.Color,
    hairlineAlpha: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (accessibilityModelLabel.isBlank() && modelLabel.isBlank()) return
    val modelDesc = stringResource(R.string.niro_composer_model_accessibility, accessibilityModelLabel.ifBlank { modelLabel })
    val fillColor = if (hasActiveModel) pillContainer else MaterialTheme.colorScheme.secondaryContainer
    val textColor = if (hasActiveModel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSecondaryContainer
    val chevronTint = if (hasActiveModel) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSecondaryContainer
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale()
            .clip(NiroShapeTokens.pill)
            .background(fillColor, NiroShapeTokens.pill)
            .niroHairline(NiroShapeTokens.pill, alpha = hairlineAlpha)
            .niroFocusRing(NiroShapeTokens.pill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
            .semantics { contentDescription = modelDesc }
            .testTag("chat.toolbar.model"),
    ) {
        if (showLeadingDot) {
            NiroStatusDot(
                size = Wave8ComponentSpacing.statusDotSize,
                color = if (hasActiveModel) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
            )
            Spacer(Modifier.width(NiroSpacing.sm))
        }
        Text(
            text = modelLabel,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = FlagshipSpacing.toolbarPillMaxWidth),
        )
        Spacer(Modifier.width(NiroSpacing.xs))
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = chevronTint,
            modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
        )
    }
}

@Composable
private fun ToolbarActionCapsule(
    pillContainer: androidx.compose.ui.graphics.Color,
    hairlineAlpha: Float,
    showNewChatButton: Boolean,
    showSettingsInMenu: Boolean,
    onNewChat: () -> Unit,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenThemeStudio: (() -> Unit)?,
    onOpenCompare: (() -> Unit)?,
    onOpenCanvas: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    @Composable
    fun overflowMenu() {
        NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuOpenChange(false) }) {
            if (showSettingsInMenu) {
                NiroMenuItem(
                    text = stringResource(R.string.niro_settings_title),
                    leadingIcon = Icons.Filled.Settings,
                    onClick = {
                        onMenuOpenChange(false)
                        onOpenSettings()
                    },
                )
            }
            if (onOpenThemeStudio != null) {
                NiroMenuItem(
                    text = stringResource(R.string.niro_drawer_theme_studio),
                    leadingIcon = Icons.Filled.Brush,
                    onClick = {
                        onMenuOpenChange(false)
                        onOpenThemeStudio()
                    },
                )
            }
            if (onOpenCompare != null) {
                NiroMenuItem(
                    text = stringResource(R.string.niro_nav_compare_models),
                    onClick = {
                        onMenuOpenChange(false)
                        onOpenCompare()
                    },
                )
            }
            if (onOpenCanvas != null) {
                NiroMenuItem(
                    text = stringResource(R.string.niro_panel_canvas),
                    onClick = {
                        onMenuOpenChange(false)
                        onOpenCanvas()
                    },
                )
            }
        }
    }

    if (showNewChatButton) {
        NiroPill(
            containerColor = pillContainer,
            border = false,
            contentPadding = PaddingValues(horizontal = NiroSpacing.xs),
            modifier = modifier.niroHairline(NiroShapeTokens.pill, alpha = hairlineAlpha),
        ) {
            NiroIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.niro_nav_new_chat),
                onClick = onNewChat,
                container = false,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("chat.toolbar.newChat"),
            )
            Box {
                NiroIconButton(
                    icon = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.niro_nav_chat_options),
                    onClick = { onMenuOpenChange(true) },
                    container = false,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("chat.toolbar.overflow"),
                )
                overflowMenu()
            }
        }
    } else {
        Box(modifier = modifier) {
            NiroIconButton(
                icon = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.niro_nav_chat_options),
                onClick = { onMenuOpenChange(true) },
                container = true,
                containerColor = pillContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .niroHairline(NiroShapeTokens.pill, alpha = hairlineAlpha)
                    .testTag("chat.toolbar.overflow"),
            )
            overflowMenu()
        }
    }
}
