package com.niro.chat.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline

/** Transient surface #1: dropdown menu. Rounded, high container, no shadow games. */
@Composable
fun NiroDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.niroHairline(NiroShapeTokens.menu, alpha = FlagshipAlpha.menuBorderAlpha),
        shape = NiroShapeTokens.menu,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = content,
    )
}

@Composable
fun NiroMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    supporting: String? = null,
) {
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = FlagshipAlpha.menuDisabledAlpha)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlagshipAlpha.menuDisabledAlpha)
    }
    DropdownMenuItem(
        text = {
            Column {
                Text(text = text, style = MaterialTheme.typography.bodyLarge, color = contentColor)
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = supportingColor,
                    )
                }
            }
        },
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.niroFocusRing(enabled = enabled),
        leadingIcon = leadingIcon?.let { icon ->
            {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(NiroSpacing.supportingGlyph),
                )
            }
        },
    )
}

/** Transient surface #2: dialog. */
@Composable
fun NiroAlertDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismissLabel: String = stringResource(R.string.niro_cancel),
    destructive: Boolean = false,
    confirmEnabled: Boolean = true,
) {
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier.niroControlBorder(
            shape = NiroShapeTokens.card,
            fill = containerColor,
            adjacentFill = MaterialTheme.colorScheme.background,
        ),
        shape = NiroShapeTokens.card,
        containerColor = containerColor,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        },
        text = text?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
        confirmButton = {
            NiroTextButton(
                text = confirmLabel,
                onClick = onConfirm,
                enabled = confirmEnabled,
                contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        },
        dismissButton = {
            NiroTextButton(
                text = dismissLabel,
                onClick = onDismissRequest,
            )
        },
    )
}

/** Destructive confirm preset: deletion must never be a single accidental tap. */
@Composable
fun NiroConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) = NiroAlertDialog(
    title = title,
    text = text,
    confirmLabel = confirmLabel,
    onConfirm = onConfirm,
    onDismissRequest = onDismiss,
    destructive = true,
)

/** Transient surface #3: bottom sheet, used by the model selector and the attachment menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NiroBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = NiroShapeTokens.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        dragHandle = { androidx.compose.material3.BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = NiroSpacing.lg),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .semantics { heading() }
                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs),
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs),
                )
            }
            content()
        }
    }
}

/** Row used inside sheets for a selectable option. */
@Composable
fun NiroSheetOption(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    supporting: String? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    trailingText: String? = null,
) {
    NiroRow(
        title = text,
        supporting = supporting,
        leadingIcon = leadingIcon,
        modifier = modifier,
        enabled = enabled,
        badge = if (selected) stringResource(R.string.niro_nav_active) else null,
        trailing = trailingText?.let { label ->
            { Text(label, style = MaterialTheme.typography.labelMedium) }
        },
        onClick = if (enabled) onClick else null,
    )
}
