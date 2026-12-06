package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.remote.Layer2Settings
import com.niro.chat.remote.Layer2SettingsStore
import com.niro.chat.remote.TermuxRunCommand
import com.niro.chat.security.SecureCredentialStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.theme.NiroSpacing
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
) {
    val context = LocalContext.current
    val settings by store.settings.collectAsState(initial = Layer2Settings())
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
