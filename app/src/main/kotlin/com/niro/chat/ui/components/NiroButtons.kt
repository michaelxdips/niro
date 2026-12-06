package com.niro.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.niro.chat.ui.theme.NiroControlScale
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroFocusRing

/**
 * Button family. Only three levels exist (primary / tonal / text): a fourth would be a design smell.
 * Every button is at least 48dp tall so it stays reachable at 200% font scale.
 */
@Composable
fun NiroPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale(enabled = enabled)
            .niroFocusRing(NiroShapeTokens.pill),
        shape = NiroShapeTokens.pill,
        contentPadding = PaddingValues(horizontal = NiroSpacing.xl, vertical = NiroSpacing.md),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(NiroSpacing.supportingGlyph))
            Spacer(Modifier.width(NiroSpacing.sm))
        }
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun NiroTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale(enabled = enabled)
            .niroFocusRing(NiroShapeTokens.field),
        shape = NiroShapeTokens.field,
        contentPadding = PaddingValues(horizontal = NiroSpacing.xl, vertical = NiroSpacing.md),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(NiroSpacing.supportingGlyph))
            Spacer(Modifier.width(NiroSpacing.sm))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun NiroTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentColor: Color = MaterialTheme.colorScheme.primary,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale(enabled = enabled)
            .niroFocusRing(NiroShapeTokens.field),
        shape = NiroShapeTokens.field,
        colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(NiroSpacing.supportingGlyph))
            Spacer(Modifier.width(NiroSpacing.sm))
        }
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Icon action. [contentDescription] is a required parameter with no default on purpose: an icon-only
 * control without a label is invisible to TalkBack, and this design does not ship those.
 *
 * Visual container is 44dp inside a 48dp touch target, so the control is comfortable without looking
 * oversized on a phone.
 */
@Composable
fun NiroIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    size: Dp = NiroSpacing.iconButtonSize,
    containerShape: Shape = CircleShape,
) {
    val target = modifier
        .size(size.coerceAtLeast(NiroSpacing.minTouchTarget))
        .niroPressScale(enabled = enabled)
        .niroFocusRing(containerShape)
    val glyph: @Composable () -> Unit = {
        Icon(icon, contentDescription, modifier = Modifier.size(NiroSpacing.iconGlyph))
    }
    if (container) {
        FilledTonalIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = target,
            shape = containerShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = containerColor, contentColor = contentColor,
            ),
            content = glyph,
        )
    } else {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = target,
            colors = IconButtonDefaults.iconButtonColors(contentColor = contentColor),
            content = glyph,
        )
    }
}

/** Circular primary action (send / stop). */
@Composable
fun NiroCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    size: Dp = NiroControlScale.minimumVisual,
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(size.coerceAtLeast(NiroSpacing.minTouchTarget))
            .niroPressScale(enabled = enabled, strong = true)
            .niroFocusRing(CircleShape),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = containerColor, contentColor = contentColor,
        ),
    ) {
        Icon(icon, contentDescription, modifier = Modifier.size(NiroSpacing.iconGlyph))
    }
}

/** Convenience for toolbars: filled primary icon button with the label kept. */
@Composable
fun NiroPrimaryIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = NiroCircleButton(
    icon = icon,
    contentDescription = contentDescription,
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    containerColor = ButtonDefaults.buttonColors().containerColor,
    contentColor = ButtonDefaults.buttonColors().contentColor,
)
