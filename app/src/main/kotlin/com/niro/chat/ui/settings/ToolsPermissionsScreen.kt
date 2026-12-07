package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.niro.chat.R
import com.niro.chat.data.AppSettings
import com.niro.chat.data.modes.AgentExecutionProfile
import com.niro.chat.data.modes.AgentProfileStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolGrant
import kotlinx.coroutines.launch

/**
 * Tools and Permissions: the autonomy mode, the user's deny globs, and every approval they have
 * given, revocable one at a time.
 *
 * The screen states the order in plain words because the order is the safety property: sensitive
 * paths first, then the deny list, then stored grants, then the mode. Revoking here takes effect
 * immediately; the mode and the globs are read on the next tool call.
 */
@Composable
fun ToolsPermissionsScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    loadGrants: () -> List<ToolGrant>,
    onRevokeGrant: (ToolGrant) -> Unit,
    onRevokeAll: () -> Unit,
    onBack: () -> Unit,
    agentProfile: AgentProfileStore? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var grants by remember { mutableStateOf(loadGrants()) }
    var globDraft by remember { mutableStateOf("") }
    var globError by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        grants = loadGrants()
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_tools),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.tool_permissions",
    ) {
        if (agentProfile != null) {
            val activeProfile by agentProfile.state.collectAsState()
            SettingsGroup(stringResource(R.string.niro_tools_profile_header)) {
                AgentExecutionProfile.entries.forEachIndexed { index, profile ->
                    if (index > 0) NiroDivider()
                    val labelRes = when (profile) {
                        AgentExecutionProfile.PLAN -> R.string.niro_profile_plan
                        AgentExecutionProfile.RESEARCH -> R.string.niro_profile_research
                        AgentExecutionProfile.BUILD -> R.string.niro_profile_build
                    }
                    val descRes = when (profile) {
                        AgentExecutionProfile.PLAN -> R.string.niro_profile_plan_desc
                        AgentExecutionProfile.RESEARCH -> R.string.niro_profile_research_desc
                        AgentExecutionProfile.BUILD -> R.string.niro_profile_build_desc
                    }
                    NiroRow(
                        title = stringResource(labelRes),
                        supporting = stringResource(descRes),
                        toggleState = activeProfile == profile,
                        toggleRole = Role.RadioButton,
                        trailing = { RadioButton(selected = activeProfile == profile, onClick = null) },
                        onClick = { agentProfile.setProfile(profile) },
                    )
                }
            }
        }
        SettingsGroup(stringResource(R.string.niro_tools_autonomy_header)) {
            AutonomyMode.entries.forEachIndexed { index, mode ->
                if (index > 0) NiroDivider()
                NiroRow(
                    title = stringResource(
                        when (mode) {
                            AutonomyMode.ASK -> R.string.niro_tools_mode_ask
                            AutonomyMode.SMART -> R.string.niro_tools_mode_smart
                            AutonomyMode.TRUST_WORKSPACE -> R.string.niro_tools_mode_trust
                        },
                    ),
                    supporting = stringResource(
                        when (mode) {
                            AutonomyMode.ASK -> R.string.niro_tools_mode_ask_desc
                            AutonomyMode.SMART -> R.string.niro_tools_mode_smart_desc
                            AutonomyMode.TRUST_WORKSPACE -> R.string.niro_tools_mode_trust_desc
                        },
                    ),
                    toggleState = AutonomyMode.fromId(settings.autonomyMode) == mode,
                    toggleRole = Role.RadioButton,
                    trailing = { RadioButton(selected = AutonomyMode.fromId(settings.autonomyMode) == mode, onClick = null) },
                    onClick = { onUpdate { it.copy(autonomyMode = mode.id) } },
                )
            }
            NiroDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(NiroSpacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.niro_tools_floor_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsGroup(stringResource(R.string.niro_tools_deny_header, settings.denyGlobs.size)) {
            if (settings.denyGlobs.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_tools_deny_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                settings.denyGlobs.forEachIndexed { index, glob ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = glob,
                        supporting = stringResource(R.string.niro_tools_deny_supporting),
                        leadingIcon = Icons.Filled.Block,
                        trailing = {
                            NiroIconButton(
                                icon = Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.niro_tools_deny_remove_desc, glob),
                                onClick = {
                                    onUpdate { it.copy(denyGlobs = it.denyGlobs.filterIndexed { position, _ -> position != index }) }
                                },
                            )
                        },
                    )
                }
            }
            NiroDivider()
            SettingsCardBody {
                NiroTextField(
                    value = globDraft,
                    onValueChange = { globDraft = it; globError = null },
                    label = stringResource(R.string.niro_tools_deny_add_label),
                    placeholder = "*rm -rf*",
                    supportingText = globError ?: stringResource(R.string.niro_tools_deny_add_hint),
                    isError = globError != null,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                ) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_tools_deny_add_button),
                        onClick = {
                            val pattern = globDraft.trim()
                            when {
                                pattern.isEmpty() -> globError = context.getString(R.string.niro_tools_deny_empty_error)
                                pattern in settings.denyGlobs -> globError = context.getString(R.string.niro_tools_deny_exists_error)
                                else -> {
                                    onUpdate { it.copy(denyGlobs = it.denyGlobs + pattern) }
                                    globDraft = ""
                                    globError = null
                                    scope.launch { snackbar.showSnackbar(context.getString(R.string.niro_tools_deny_added)) }
                                }
                            }
                        },
                    )
                }
            }
        }

        SettingsGroup(stringResource(R.string.niro_tools_grants_header, grants.size)) {
            if (grants.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_tools_grants_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                grants.forEachIndexed { index, grant ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = grant.tool,
                        supporting = localizedScopeLabel(grant),
                        leadingIcon = Icons.Filled.Lock,
                        trailing = {
                            NiroTextButton(
                                text = stringResource(R.string.niro_tools_grants_revoke),
                                onClick = {
                                    onRevokeGrant(grant)
                                    refresh()
                                    scope.launch {
                                        snackbar.showSnackbar(context.getString(R.string.niro_tools_grants_revoked_one, grant.tool))
                                    }
                                },
                            )
                        },
                    )
                }
                NiroDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(NiroSpacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                ) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_tools_grants_revoke_all),
                        onClick = {
                            onRevokeAll()
                            refresh()
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.niro_tools_grants_revoked_all)) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun localizedScopeLabel(grant: ToolGrant): String = when (grant.scope) {
    PermissionScope.ONCE -> stringResource(R.string.niro_tools_scope_once)
    PermissionScope.CONVERSATION -> stringResource(
        R.string.niro_tools_scope_conversation,
        grant.conversationId ?: stringResource(R.string.niro_tools_scope_unknown),
    )
    PermissionScope.ALWAYS -> stringResource(R.string.niro_tools_scope_always)
}
