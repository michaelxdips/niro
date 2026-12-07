package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.niro.chat.R
import com.niro.chat.remote.AcpCapabilities
import com.niro.chat.remote.DesktopRunnerConfig
import com.niro.chat.remote.DesktopRunnerManager
import com.niro.chat.remote.Layer2Settings
import com.niro.chat.remote.Layer2SettingsStore
import com.niro.chat.remote.RunnerAdapterKind
import com.niro.chat.remote.RunnerPairingPolicy
import com.niro.chat.remote.TermuxRunCommand
import com.niro.chat.security.SecureCredentialStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * Layer 2 consent, off by default.
 *
 * While the master switch is off this renders one row and nothing else: no channel row, no target
 * list, no probe result. That is the UI half of "nothing is loaded, nothing is opened, no entry
 * appears in any picker"; the other half is [com.niro.chat.remote.RemoteExecutionController], which
 * returns an empty channel list without touching `PackageManager`.
 *
 * SSH setup is shown only after opt-in. The empty row explains that this screen cannot add a host.
 */
@Composable
fun Layer2SettingsSection(
    settings: Layer2Settings,
    termuxInstalled: Boolean,
    sshTransportAvailable: Boolean,
    onUpdate: (transform: (Layer2Settings) -> Layer2Settings) -> Unit,
    modifier: Modifier = Modifier,
) {
    NiroGroupHeader(text = stringResource(R.string.niro_layer2_header))
    Column(modifier = modifier.padding(horizontal = NiroSpacing.lg)) {
        NiroGroupCard {
            NiroRow(
                title = stringResource(R.string.niro_layer2_master_title),
                supporting = stringResource(
                    if (settings.enabled) R.string.niro_layer2_master_on else R.string.niro_layer2_master_off,
                ),
                toggleState = settings.enabled,
                trailing = { Switch(checked = settings.enabled, onCheckedChange = null) },
                onClick = {
                    onUpdate { current ->
                        if (current.enabled) {
                            // Turning the master switch off also withdraws the per-channel consent,
                            // so re-enabling it later cannot silently resume execution.
                            current.copy(enabled = false, termuxEnabled = false)
                        } else {
                            current.copy(enabled = true)
                        }
                    }
                },
                modifier = Modifier.testTag("settings.layer2.enabled"),
            )
            if (settings.enabled) {
                NiroDivider()
                NiroRow(
                    title = stringResource(R.string.niro_layer2_termux_title),
                    supporting = stringResource(
                        when {
                            !termuxInstalled -> R.string.niro_layer2_termux_missing
                            settings.termuxEnabled -> R.string.niro_layer2_termux_on
                            else -> R.string.niro_layer2_termux_off
                        },
                    ),
                    enabled = termuxInstalled,
                    toggleState = settings.termuxEnabled,
                    trailing = { Switch(checked = settings.termuxEnabled, onCheckedChange = null) },
                    onClick = { onUpdate { it.copy(termuxEnabled = !it.termuxEnabled) } },
                    modifier = Modifier.testTag("settings.layer2.termux"),
                )
                if (settings.sshTargets.isEmpty()) {
                    NiroDivider()
                    NiroRow(
                        title = stringResource(R.string.niro_layer2_ssh_empty_title),
                        supporting = stringResource(
                            if (sshTransportAvailable) R.string.niro_layer2_ssh_empty_setup
                            else R.string.niro_layer2_ssh_empty_no_transport,
                        ),
                        modifier = Modifier.testTag("settings.layer2.ssh.empty"),
                    )
                }
                settings.sshTargets.forEach { target ->
                    NiroDivider()
                    NiroRow(
                        title = "${target.user}@${target.host}:${target.port}",
                        supporting = if (sshTransportAvailable) {
                            stringResource(R.string.niro_layer2_ssh_pinned, target.pinnedFingerprint.take(24))
                        } else {
                            stringResource(R.string.niro_layer2_ssh_no_transport)
                        },
                        trailing = {
                            NiroTextButton(
                                text = stringResource(R.string.niro_remove),
                                onClick = { onUpdate { it.copy(sshTargets = it.sshTargets - target) } },
                            )
                        },
                    )
                }
                NiroDivider()
                Text(
                    text = stringResource(R.string.niro_layer2_floor_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NiroSpacing.lg)
                        .testTag("settings.layer2.floor"),
                )
            }
        }
    }
}

/**
 * The routable screen around [Layer2SettingsSection].
 *
 * [store] must be the single instance the container owns: a second `preferencesDataStore` on the same
 * file throws at runtime, so this screen never constructs its own. The Termux probe runs only when
 * the master switch is on, which is what keeps "off" free of side effects.
 */
@Composable
fun ExecutionSettingsScreen(
    store: Layer2SettingsStore,
    credentials: SecureCredentialStore,
    onBack: () -> Unit,
    sshTransportAvailable: Boolean = false,
    desktopRunners: DesktopRunnerManager? = null,
) {
    val context = LocalContext.current
    val settings by store.settings.collectAsState(initial = Layer2Settings())
    val capabilities by (desktopRunners?.capabilitiesByRunner ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
    }).collectAsState()
    val scope = rememberCoroutineScope()
    val termuxInstalled = remember(settings.enabled) {
        if (settings.enabled) TermuxRunCommand(context).installed() else false
    }
    val keyStored = remember(settings.enabled, settings.sshTargets) {
        if (settings.enabled) {
            settings.sshTargets.count { it.credentialId.isNotBlank() && credentials.contains(it.credentialId) }
        } else 0
    }

    val snackbar = remember { SnackbarHostState() }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_execution),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.execution",
    ) {
        Text(
            text = stringResource(R.string.niro_layer2_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = NiroSpacing.lg),
        )

        Layer2SettingsSection(
            settings = settings,
            termuxInstalled = termuxInstalled,
            sshTransportAvailable = sshTransportAvailable,
            onUpdate = { transform -> scope.launch { store.update(transform) } },
        )

        if (settings.enabled) {
            DesktopRunnersSection(
                runners = settings.runners,
                capabilitiesByRunner = capabilities,
                onSaveRunner = { config, token ->
                    scope.launch {
                        RunnerPairingPolicy.validate(config)?.let { reason ->
                            snackbar.showSnackbar(reason)
                            return@launch
                        }
                        if (token.isBlank()) {
                            snackbar.showSnackbar("Pairing token is required.")
                            return@launch
                        }
                        credentials.put(config.credentialId, token.trim())
                        store.putRunner(config).fold(
                            onSuccess = {
                                snackbar.showSnackbar(context.getString(R.string.niro_runner_paired_snack, config.displayName))
                            },
                            onFailure = { err ->
                                credentials.remove(config.credentialId)
                                snackbar.showSnackbar(err.message ?: "Runner pairing failed.")
                            },
                        )
                    }
                },
                onTestRunner = { runner ->
                    val manager = desktopRunners ?: return@DesktopRunnersSection
                    scope.launch {
                        manager.connect(runner.id).fold(
                            onSuccess = { caps ->
                                snackbar.showSnackbar(
                                    context.getString(
                                        R.string.niro_runner_connected_snack,
                                        runner.displayName,
                                        caps.adapterId,
                                        caps.adapterVersion,
                                    ),
                                )
                            },
                            onFailure = { err ->
                                snackbar.showSnackbar(err.message ?: "Connection failed.")
                            },
                        )
                    }
                },
                onRevokeRunner = { runner ->
                    scope.launch {
                        if (desktopRunners != null) {
                            desktopRunners.revokeRunner(runner.id)
                        } else {
                            credentials.remove(runner.credentialId)
                            store.revokeRunner(runner.id)
                        }
                        snackbar.showSnackbar(context.getString(R.string.niro_runner_revoked_snack, runner.displayName))
                    }
                },
            )
        }

        if (settings.enabled && keyStored > 0) {
            Text(
                text = stringResource(R.string.niro_layer2_ssh_keys_stored, keyStored),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopRunnersSection(
    runners: List<DesktopRunnerConfig>,
    capabilitiesByRunner: Map<String, AcpCapabilities>,
    onSaveRunner: (DesktopRunnerConfig, String) -> Unit,
    onTestRunner: (DesktopRunnerConfig) -> Unit,
    onRevokeRunner: (DesktopRunnerConfig) -> Unit,
) {
    var showForm by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var endpointUrl by rememberSaveable { mutableStateOf("") }
    var fingerprint by rememberSaveable { mutableStateOf("") }
    var workspaceId by rememberSaveable { mutableStateOf("default") }
    var workspaceRoot by rememberSaveable { mutableStateOf("") }
    var pairingToken by rememberSaveable { mutableStateOf("") }
    var selectedAdapter by rememberSaveable { mutableStateOf(RunnerAdapterKind.OPENCODE_ACP) }

    NiroGroupHeader(text = stringResource(R.string.niro_runner_header))
    Column(
        modifier = Modifier.padding(horizontal = NiroSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
    ) {
        NiroGroupCard {
            if (runners.isEmpty()) {
                NiroRow(
                    title = stringResource(R.string.niro_runner_empty_title),
                    supporting = stringResource(R.string.niro_runner_empty_desc),
                    modifier = Modifier.testTag("settings.layer2.runners.empty"),
                )
            } else {
                runners.forEachIndexed { index, runner ->
                    if (index > 0) NiroDivider()
                    val caps = capabilitiesByRunner[runner.id]
                    val capsText = caps?.let { capabilitySummary(it) }
                    val revokedSuffix = if (runner.revoked) {
                        " (${stringResource(R.string.niro_runner_revoked_badge)})"
                    } else ""
                    val baseSummary = stringResource(
                        R.string.niro_runner_summary,
                        runner.adapterKind.label,
                        runner.workspaceRoot,
                        runner.pinnedFingerprint.take(18),
                    )
                    val supporting = if (capsText != null) {
                        "$baseSummary\n${stringResource(R.string.niro_runner_caps_summary, capsText)}"
                    } else {
                        baseSummary
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(NiroSpacing.lg)
                            .testTag("settings.layer2.runner.${runner.id}"),
                        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    ) {
                        Text(
                            text = "${runner.displayName}$revokedSuffix",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = runner.endpointUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = supporting,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!runner.revoked) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                            ) {
                                NiroTonalButton(
                                    text = stringResource(R.string.niro_runner_test),
                                    onClick = { onTestRunner(runner) },
                                )
                                NiroTextButton(
                                    text = stringResource(R.string.niro_runner_revoke),
                                    onClick = { onRevokeRunner(runner) },
                                )
                            }
                        }
                    }
                }
            }
            if (!showForm) {
                NiroDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NiroSpacing.lg),
                ) {
                    NiroTonalButton(
                        text = stringResource(R.string.niro_runner_pair_action),
                        onClick = { showForm = true },
                        modifier = Modifier.testTag("settings.layer2.runners.add"),
                    )
                }
            }
        }

        if (showForm) {
            NiroGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NiroSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                ) {
                    NiroTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = stringResource(R.string.niro_runner_field_name),
                        placeholder = "Workstation",
                    )
                    NiroTextField(
                        value = endpointUrl,
                        onValueChange = { endpointUrl = it },
                        label = stringResource(R.string.niro_runner_field_url),
                        placeholder = "http://100.64.0.10:8787",
                    )
                    NiroTextField(
                        value = fingerprint,
                        onValueChange = { fingerprint = it },
                        label = stringResource(R.string.niro_runner_field_fingerprint),
                        placeholder = "SHA256:...",
                    )
                    NiroTextField(
                        value = workspaceId,
                        onValueChange = { workspaceId = it },
                        label = stringResource(R.string.niro_runner_field_workspace_id),
                    )
                    NiroTextField(
                        value = workspaceRoot,
                        onValueChange = { workspaceRoot = it },
                        label = stringResource(R.string.niro_runner_field_workspace_root),
                        placeholder = "/home/user/repo",
                    )
                    NiroTextField(
                        value = pairingToken,
                        onValueChange = { pairingToken = it },
                        label = stringResource(R.string.niro_runner_field_token),
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Text(
                        text = stringResource(R.string.niro_runner_adapter_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    ) {
                        RunnerAdapterKind.entries.forEach { kind ->
                            FilterChip(
                                selected = selectedAdapter == kind,
                                onClick = { selectedAdapter = kind },
                                label = { Text(kind.label) },
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    ) {
                        NiroPrimaryButton(
                            text = stringResource(R.string.niro_runner_save),
                            onClick = {
                                val id = "runner-" + UUID.randomUUID().toString().take(8)
                                val config = DesktopRunnerConfig(
                                    id = id,
                                    displayName = displayName.trim(),
                                    endpointUrl = endpointUrl.trim(),
                                    pinnedFingerprint = fingerprint.trim(),
                                    credentialId = "cred-$id",
                                    workspaceId = workspaceId.trim(),
                                    workspaceRoot = workspaceRoot.trim(),
                                    adapterKind = selectedAdapter,
                                )
                                onSaveRunner(config, pairingToken)
                                if (RunnerPairingPolicy.validate(config) == null && pairingToken.isNotBlank()) {
                                    pairingToken = ""
                                    showForm = false
                                }
                            },
                            modifier = Modifier.testTag("settings.layer2.runners.save"),
                        )
                        NiroTextButton(
                            text = stringResource(R.string.niro_runner_cancel),
                            onClick = { showForm = false },
                        )
                    }
                }
            }
        }
    }
}

private fun capabilitySummary(caps: AcpCapabilities): String = buildList {
    if (caps.supportsPlan) add("plan")
    if (caps.supportsDiff) add("diff")
    if (caps.supportsTests) add("tests")
    if (caps.supportsWorktree) add("worktree")
    if (caps.supportsStop) add("stop")
    if (caps.supportsCursorReplay) add("replay")
}.joinToString(", ")
