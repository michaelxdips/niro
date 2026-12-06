package com.niro.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroControlEdge
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion

/**
 * Geometric brand monogram N. Replaces generic sparkle icons across brand surfaces.
 */
@Composable
fun NiroMonogramIcon(
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    contentDescription: String? = null,
) {
    Icon(
        painter = painterResource(R.drawable.ic_niro_monogram),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier,
    )
}

/**
 * Surface primitives. Niro groups with shape and tint, not with elevation: a card here is a silent
 * container with a hairline edge (see design/DESIGN_SYSTEM.md §5).
 */
@Composable
fun NiroCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape: Shape = NiroShapeTokens.card,
    contentPadding: PaddingValues = PaddingValues(NiroSpacing.lg),
    border: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (border) Modifier.niroHairline(shape) else Modifier.clip(shape))
            .background(containerColor, shape)
            .padding(contentPadding),
        content = content,
    )
}

/** A settings group: one container, rows inside, hairlines between rows. */
@Composable
fun NiroGroupCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .niroHairline(NiroShapeTokens.card)
            .background(containerColor, NiroShapeTokens.card),
        content = content,
    )
}

/** Section label above a group. Sentence case in `primary`, small and heavy. */
@Composable
fun NiroGroupHeader(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .semantics { heading() }
            .padding(
                start = NiroSpacing.lg,
                end = NiroSpacing.lg,
                top = NiroSpacing.lg,
                bottom = NiroSpacing.sm,
            ),
    )
}

@Composable
fun NiroSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .semantics { heading() }
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
    )
}

@Composable
fun NiroDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = NiroSpacing.lg)
            .height(NiroSpacing.hairline)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.dividerLine)),
    )
}

/**
 * Standard list row: optional leading icon, title, supporting text, trailing content, optional
 * "active" marker. Used by settings, provider lists and the drawer, so all rows behave identically.
 *
 * A row that carries a switch or a radio is a *toggle row*: pass [toggleState] and put the control in
 * [trailing] with `onCheckedChange = null` / `onClick = null`. The row is then the one and only click
 * target, it is named by its title, and it reports its value through [Role.Switch]'s toggleable state
 * or [Role.RadioButton]'s selected state. Leaving the control interactive as well gives TalkBack two
 * nodes for one decision, which is how the audited double action happened.
 *
 * [announceChanges] marks the supporting text as a polite live region, for rows whose text is a
 * status ("Loading providers…") rather than static help.
 */
@Composable
fun NiroRow(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leadingIcon: ImageVector? = null,
    leadingIconTint: Color = MaterialTheme.colorScheme.primary,
    trailing: (@Composable () -> Unit)? = null,
    badge: String? = null,
    trailingChevron: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = false,
    toggleState: Boolean? = null,
    toggleRole: Role = Role.Switch,
    announceChanges: Boolean = false,
    tonalIconBadge: Boolean = false,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (showDivider) NiroDivider()
        val action = when {
            onClick == null -> Modifier
            toggleState != null && toggleRole == Role.RadioButton -> Modifier.selectable(
                selected = toggleState,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            toggleState != null -> Modifier.toggleable(
                value = toggleState,
                enabled = enabled,
                role = toggleRole,
                onValueChange = { onClick() },
            )
            else -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                .then(if (onClick != null) Modifier.niroFocusRing(enabled = enabled) else Modifier)
                .semantics { if (!enabled) disabled() }
                .then(action)
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
        ) {
            if (leadingIcon != null) {
                val resolvedIconTint = if (enabled) {
                    leadingIconTint
                } else {
                    leadingIconTint.copy(alpha = FlagshipAlpha.disabledIcon)
                }
                if (tonalIconBadge) {
                    Box(
                        modifier = Modifier
                            .size(FlagshipSpacing.settingsIconBadgeSize)
                            .clip(NiroShapeTokens.pill)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = if (enabled) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = FlagshipAlpha.disabledIcon)
                            },
                            modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
                        )
                    }
                    Spacer(Modifier.width(NiroSpacing.md))
                } else {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = resolvedIconTint,
                        modifier = Modifier.size(NiroSpacing.iconGlyph),
                    )
                    Spacer(Modifier.width(NiroSpacing.lg))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (enabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = FlagshipAlpha.rowDisabledText)
                        },
                        modifier = Modifier.weight(1f, fill = false),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (badge != null) {
                        Spacer(Modifier.width(NiroSpacing.sm))
                        NiroBadge(text = badge, announceChanges = announceChanges)
                    }
                }
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlagshipAlpha.rowDisabledText)
                        },
                        modifier = Modifier
                            .padding(top = Wave8ComponentSpacing.listSupportingTextTopPadding)
                            .then(if (announceChanges) Modifier.niroLiveRegion() else Modifier),
                    )
                }
            }
            when {
                trailing != null -> {
                    Spacer(Modifier.width(NiroSpacing.sm))
                    trailing()
                }
                toggleState != null && toggleRole == Role.RadioButton -> {
                    Spacer(Modifier.width(NiroSpacing.sm))
                    RadioButton(
                        selected = toggleState,
                        onClick = null,
                        enabled = enabled,
                    )
                }
                toggleState != null -> {
                    Spacer(Modifier.width(NiroSpacing.sm))
                    Switch(
                        checked = toggleState,
                        onCheckedChange = null,
                        enabled = enabled,
                    )
                }
            }
            if (trailingChevron != null) {
                Spacer(Modifier.width(NiroSpacing.xs))
                Icon(
                    imageVector = trailingChevron,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(NiroSpacing.supportingGlyph),
                )
            }
        }
    }
}

/** Small status chip. Never colour-only: it always carries text, and announces updates when requested. */
@Composable
fun NiroBadge(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    announceChanges: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(NiroShapeTokens.chip)
            .background(containerColor)
            .padding(horizontal = NiroSpacing.sm, vertical = Wave8ComponentSpacing.badgeVerticalPadding)
            .then(if (announceChanges) Modifier.niroLiveRegion() else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = MaterialTheme.typography.labelSmall, color = contentColor)
    }
}

/** Fully rounded container used by the floating toolbar and composer chrome. */
@Composable
fun NiroPill(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = NiroSpacing.xs, vertical = NiroSpacing.xs),
    shape: Shape = NiroShapeTokens.pill,
    content: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .widthIn(min = NiroSpacing.toolbarHeight)
            .then(if (border) Modifier.niroControlEdge(shape) else Modifier.clip(shape))
            .background(containerColor, shape)
            .padding(contentPadding),
    ) { content() }
}

/**
 * A dot marker. It carries no text, so it is silent unless [contentDescription] names what it
 * reports ("Active", "Streaming"); a caller that has no state to name leaves it decorative.
 */
@Composable
fun NiroStatusDot(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    size: androidx.compose.ui.unit.Dp = Wave8ComponentSpacing.statusDotSize,
    contentDescription: String? = null,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .then(
                if (contentDescription == null) {
                    Modifier.clearAndSetSemantics { }
                } else {
                    Modifier.semantics { this.contentDescription = contentDescription }
                },
            ),
    )
}

/** Vertical spacer helper for grouped content. */
@Composable
fun NiroVSpace(height: androidx.compose.ui.unit.Dp) {
    Spacer(Modifier.height(height))
}

/** Horizontal spacer helper for grouped content. */
@Composable
fun NiroHSpace(width: androidx.compose.ui.unit.Dp) {
    Spacer(Modifier.width(width))
}

/** Arrangement used by every grouped settings column. */
val NiroGroupArrangement = Arrangement.spacedBy(NiroSpacing.sm)
