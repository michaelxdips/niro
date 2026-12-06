package com.niro.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.niro.chat.R
import com.niro.chat.ui.preview.Wave8Preview
import com.niro.chat.ui.preview.Wave8PreviewTheme
import com.niro.chat.ui.theme.ApprovalDialogTokens
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.viewmodel.ToolConfirmation

@Composable
fun ToolConfirmDialog(
    request: ToolConfirmation?,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    if (request == null) return
    Dialog(
        onDismissRequest = onDeny,
        properties = DialogProperties(dismissOnClickOutside = false),
    ) {
        key(request.callId) { ToolConfirmContent(request, onAllow, onDeny) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolConfirmContent(request: ToolConfirmation, onAllow: () -> Unit, onDeny: () -> Unit) {
    var rawExpanded by rememberSaveable { mutableStateOf(true) }
    val toolLabel = request.toolName.ifBlank { stringResource(R.string.niro_common_this_tool) }
    val title = stringResource(R.string.niro_tool_confirm_title, toolLabel)
    val rawState = stringResource(if (rawExpanded) R.string.niro_nav_expanded else R.string.niro_nav_collapsed)
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    Surface(
        modifier = Modifier
            .widthIn(max = ApprovalDialogTokens.approvalDialogMaxWidth)
            .fillMaxWidth()
            .niroControlBorder(
                shape = NiroShapeTokens.card,
                fill = containerColor,
                adjacentFill = MaterialTheme.colorScheme.background,
            )
            .testTag("tool.confirm.dialog")
            .semantics { paneTitle = title },
        shape = NiroShapeTokens.card,
        color = containerColor,
    ) {
        Column {
            // A single scroll owner keeps the entire request reachable without moving the actions.
            Column(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = NiroSpacing.xl, vertical = NiroSpacing.lg)
                    .testTag("tool.confirm.body"),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(
                    text = stringResource(R.string.niro_tool_confirm_scope_once, toolLabel),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("tool.confirm.scope"),
                )
                NiroTextButton(
                    text = if (rawExpanded) stringResource(R.string.niro_tool_confirm_hide_raw)
                    else stringResource(R.string.niro_tool_confirm_show_raw, request.argumentsJson.length),
                    onClick = { rawExpanded = !rawExpanded },
                    leadingIcon = if (rawExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    modifier = Modifier.testTag("tool.confirm.raw.toggle").semantics { stateDescription = rawState },
                )
                if (rawExpanded) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = FlagshipSpacing.dialogJsonMaxHeight)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        SelectionContainer {
                            Text(
                                text = request.argumentsJson.ifBlank { stringResource(R.string.niro_tool_confirm_raw_empty) },
                                style = NiroTypography.toolOutput,
                                modifier = Modifier.fillMaxWidth().testTag("tool.confirm.arguments"),
                            )
                        }
                    }
                }
            }
            NiroDivider()
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                    .testTag("tool.confirm.footer"),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm, androidx.compose.ui.Alignment.End),
            ) {
                NiroTonalButton(
                    text = stringResource(R.string.niro_tool_confirm_deny),
                    onClick = onDeny,
                    modifier = Modifier.testTag("tool.confirm.deny"),
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_approval_allow_once),
                    onClick = onAllow,
                    modifier = Modifier.testTag("tool.confirm.allow"),
                )
            }
        }
    }
}

@Wave8Preview
@Composable
private fun ToolConfirmDialogPreview() = Wave8PreviewTheme {
    ToolConfirmContent(
        request = ToolConfirmation("preview", "workspace.read_file", """{"path":"notes/field-guide.txt"}"""),
        onAllow = {},
        onDeny = {},
    )
}

/** Human-readable label for callers that do not need the exact permission identifier. */
internal fun humanizeToolName(rawName: String, fallback: String = "this tool"): String {
    val name = rawName.substringAfterLast('.').substringAfterLast('/').trim()
    if (name.isEmpty()) return fallback
    return name
        .replace('_', ' ')
        .replace('-', ' ')
        .split(' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part -> part.lowercase().replaceFirstChar { it.uppercase() } }
}
