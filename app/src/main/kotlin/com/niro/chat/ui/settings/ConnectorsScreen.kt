package com.niro.chat.ui.settings

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.connectors.ConnectorCatalogStore
import com.niro.chat.connectors.DriveFileGrant
import com.niro.chat.connectors.DriveScopedGrantStore
import com.niro.chat.connectors.GitHubDeviceFlowConnector
import com.niro.chat.connectors.IntentDraftLauncher
import com.niro.chat.connectors.IntentDraftSpec
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import kotlinx.coroutines.launch

/**
 * Connectors settings screen (`GAP-057`, `GAP-060`): scoped Drive file grants, GitHub repo
 * allowlists & revocation, confirmation-first Intent handoffs, and read-only audit log.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectorsScreen(
    catalog: ConnectorCatalogStore,
    driveGrants: DriveScopedGrantStore,
    githubConnector: GitHubDeviceFlowConnector,
    intentLauncher: IntentDraftLauncher,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var refreshTick by remember { mutableIntStateOf(0) }
    val state = remember(refreshTick) { catalog.read() }
    var repoDraft by remember { mutableStateOf("") }

    val drivePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            var displayName = uri.lastPathSegment ?: "Picked file"
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (col >= 0) {
                        displayName = cursor.getString(col)?.takeIf { it.isNotBlank() } ?: displayName
                    }
                }
            }
            val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
            driveGrants.grant(
                DriveFileGrant(
                    fileId = uri.toString(),
                    displayName = displayName,
                    mimeType = mimeType,
                ),
            )
            refreshTick += 1
            scope.launch {
                snackbar.showSnackbar(context.getString(R.string.niro_connectors_drive_granted_snack, displayName))
            }
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_connectors),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.connectors",
    ) {
        SettingsGroup(stringResource(R.string.niro_connectors_drive_header)) {
            if (state.driveGrants.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_connectors_drive_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                state.driveGrants.forEachIndexed { index, grant ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = grant.displayName,
                        supporting = grant.mimeType,
                        leadingIcon = Icons.Filled.FolderOpen,
                        trailing = {
                            NiroTextButton(
                                text = stringResource(R.string.niro_tools_grants_revoke),
                                onClick = {
                                    driveGrants.revoke(grant.fileId)
                                    refreshTick += 1
                                },
                            )
                        },
                    )
                }
            }
            NiroDivider()
            SettingsCardBody {
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_connectors_drive_pick),
                    onClick = { drivePicker.launch(arrayOf("*/*")) },
                )
            }
        }

        SettingsGroup(stringResource(R.string.niro_connectors_github_header)) {
            val connected = remember(refreshTick) { githubConnector.isConnected() }
            NiroRow(
                title = stringResource(
                    if (connected) R.string.niro_connectors_github_connected else R.string.niro_connectors_github_disconnected,
                ),
                supporting = if (state.githubAllowedRepos.isEmpty()) {
                    stringResource(R.string.niro_connectors_github_repos_empty)
                } else {
                    state.githubAllowedRepos.joinToString(", ")
                },
                leadingIcon = Icons.Filled.Cloud,
            )
            NiroDivider()
            SettingsCardBody {
                NiroTextField(
                    value = repoDraft,
                    onValueChange = { repoDraft = it },
                    label = stringResource(R.string.niro_connectors_github_repo_label),
                    placeholder = "owner/repo",
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroTonalButton(
                        text = stringResource(R.string.niro_connectors_github_add_repo),
                        onClick = {
                            val clean = repoDraft.trim()
                            if (clean.contains('/')) {
                                catalog.update { current ->
                                    current.copy(
                                        githubAllowedRepos = (current.githubAllowedRepos + clean).distinct(),
                                        githubRevoked = false,
                                    )
                                }
                                repoDraft = ""
                                refreshTick += 1
                            }
                        },
                    )
                    NiroTextButton(
                        text = stringResource(R.string.niro_connectors_github_revoke),
                        onClick = {
                            githubConnector.revoke()
                            refreshTick += 1
                            scope.launch {
                                snackbar.showSnackbar(context.getString(R.string.niro_connectors_github_revoked_snack))
                            }
                        },
                    )
                }
            }
        }

        SettingsGroup(stringResource(R.string.niro_connectors_intent_header)) {
            SettingsCardBody {
                Text(
                    text = stringResource(R.string.niro_connectors_intent_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NiroTonalButton(
                    text = stringResource(R.string.niro_connectors_intent_test_calendar),
                    onClick = {
                        val now = System.currentTimeMillis()
                        intentLauncher.openDraft(
                            IntentDraftSpec.CalendarEvent(
                                title = "Niro Draft Check",
                                startEpochMs = now + 3_600_000L,
                                endEpochMs = now + 5_400_000L,
                                description = "Review and confirm inside Calendar app.",
                            ),
                        ).onFailure { err ->
                            scope.launch {
                                snackbar.showSnackbar(err.message ?: context.getString(R.string.niro_connectors_intent_unavailable))
                            }
                        }
                    },
                )
            }
        }

        if (state.auditLog.isNotEmpty()) {
            SettingsGroup(stringResource(R.string.niro_connectors_audit_header)) {
                state.auditLog.asReversed().take(8).forEachIndexed { index, entry ->
                    if (index > 0) NiroDivider()
                    val outcome = if (entry.allowed) {
                        stringResource(R.string.niro_connectors_audit_allowed)
                    } else {
                        stringResource(R.string.niro_connectors_audit_denied)
                    }
                    NiroRow(
                        title = "${entry.connectorId}: ${entry.action}",
                        supporting = "${entry.target} ($outcome)",
                        leadingIcon = Icons.Filled.History,
                    )
                }
            }
        }
    }
}
