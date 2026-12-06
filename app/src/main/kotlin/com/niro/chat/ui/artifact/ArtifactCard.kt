package com.niro.chat.ui.artifact

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Html
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactKind
import com.niro.chat.ui.components.NiroCard
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.theme.NiroSpacing

/**
 * One file or inline block the agent produced. Only file-backed cards offer delivery actions;
 * the owning screen handles the Activity result launchers.
 */
@Composable
fun ArtifactCard(
    artifact: Artifact,
    onOpen: (Artifact) -> Unit,
    onSave: (Artifact) -> Unit,
    onShare: (Artifact) -> Unit,
    onOpenExternally: (Artifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember(artifact.path) { mutableStateOf(false) }
    val kindLabel = artifact.kind.labelOf()
    val description = stringResource(R.string.niro_artifact_card_desc, kindLabel, artifact.displayName, artifact.sizeLabel)

    NiroCard(
        modifier = modifier
            .testTag("artifact.card")
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(NiroSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = artifact.kind.iconOf(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(NiroSpacing.iconGlyph),
            )
            Spacer(Modifier.width(NiroSpacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = artifact.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$kindLabel · ${artifact.sizeLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            val openDesc = stringResource(R.string.niro_artifact_open_desc, artifact.displayName)
            NiroTextButton(
                text = stringResource(R.string.niro_common_open),
                onClick = { onOpen(artifact) },
                modifier = Modifier
                    .semantics { contentDescription = openDesc }
                    .testTag("artifact.open"),
            )
            if (!artifact.isInline) {
                Box {
                    NiroIconButton(
                        icon = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.niro_artifact_actions_desc, artifact.displayName),
                        onClick = { menuOpen = true },
                        size = NiroSpacing.inlineActionSize,
                        modifier = Modifier.testTag("artifact.actions"),
                    )
                    NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        NiroMenuItem(
                            text = stringResource(R.string.niro_artifact_save_device),
                            onClick = { menuOpen = false; onSave(artifact) },
                            leadingIcon = Icons.Filled.FileDownload,
                        )
                        NiroMenuItem(
                            text = stringResource(R.string.niro_common_share),
                            onClick = { menuOpen = false; onShare(artifact) },
                            leadingIcon = Icons.Filled.Share,
                        )
                        NiroMenuItem(
                            text = stringResource(R.string.niro_artifact_open_external),
                            onClick = { menuOpen = false; onOpenExternally(artifact) },
                            leadingIcon = Icons.AutoMirrored.Filled.OpenInNew,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The block under a turn. Renders nothing when the turn produced nothing, so a turn without files is
 * exactly as tall as it was before artifacts existed.
 */
@Composable
fun ArtifactStrip(
    artifacts: List<Artifact>,
    onOpen: (Artifact) -> Unit,
    onSave: (Artifact) -> Unit,
    onShare: (Artifact) -> Unit,
    onOpenExternally: (Artifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (artifacts.isEmpty()) return
    val isInlineOnly = artifacts.all { it.isInline }
    val headerText = when {
        isInlineOnly && artifacts.size == 1 -> stringResource(R.string.niro_artifact_one_block)
        isInlineOnly -> stringResource(R.string.niro_artifact_many_blocks, artifacts.size)
        artifacts.size == 1 -> stringResource(R.string.niro_artifact_one_file)
        else -> stringResource(R.string.niro_artifact_many_files, artifacts.size)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("artifact.strip"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Text(
            text = headerText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = NiroSpacing.xs),
        )
        artifacts.forEach { artifact ->
            ArtifactCard(
                artifact = artifact,
                onOpen = onOpen,
                onSave = onSave,
                onShare = onShare,
                onOpenExternally = onOpenExternally,
                modifier = Modifier.testTag("artifact.card.${artifact.path}"),
            )
        }
    }
}

/** Spoken/visible kind name. The enum is machine vocabulary; the user reads this. */
@Composable
fun ArtifactKind.labelOf(): String = when (this) {
    ArtifactKind.PDF -> "PDF"
    ArtifactKind.IMAGE -> stringResource(R.string.niro_artifact_kind_image)
    ArtifactKind.HTML -> "HTML"
    ArtifactKind.SVG -> "SVG"
    ArtifactKind.MARKDOWN -> "Markdown"
    ArtifactKind.CSV -> "CSV"
    ArtifactKind.CODE -> stringResource(R.string.niro_artifact_kind_code)
    ArtifactKind.ARCHIVE -> stringResource(R.string.niro_artifact_kind_archive)
    ArtifactKind.OTHER -> stringResource(R.string.niro_artifact_kind_file)
}

/** Glyph per kind: the icon is the fast scan, the word underneath is the truth. */
fun ArtifactKind.iconOf(): ImageVector = when (this) {
    ArtifactKind.PDF -> Icons.Filled.PictureAsPdf
    ArtifactKind.IMAGE -> Icons.Filled.Image
    ArtifactKind.HTML -> Icons.Filled.Html
    ArtifactKind.SVG -> Icons.Filled.Code
    ArtifactKind.MARKDOWN -> Icons.Filled.Description
    ArtifactKind.CSV -> Icons.Filled.TableChart
    ArtifactKind.CODE -> Icons.Filled.Code
    ArtifactKind.ARCHIVE -> Icons.Filled.FolderZip
    ArtifactKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}
