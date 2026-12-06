package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.niro.chat.R
import com.niro.chat.lan.LanAddress
import com.niro.chat.lan.LanRuntime
import com.niro.chat.lan.LanServerConfig
import com.niro.chat.lan.LanServerStatus
import com.niro.chat.lan.LanWebServerService
import com.niro.chat.lan.PasswordProblem
import com.niro.chat.lan.text
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LanServerSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember(context) { LanRuntime.controller(context) }
    val config by controller.config.collectAsState()
    val status by controller.status.collectAsState()
    val running = status as? LanServerStatus.Running
    val active = running != null || status == LanServerStatus.Starting
    var password by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf(config.port.toString()) }
    var hasPassword by remember(controller) { mutableStateOf(controller.hasPassword()) }
    var working by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun operate(action: suspend () -> Int?) {
        if (working) return
        working = true
        scope.launch {
            val message = try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                R.string.niro_lan_failed_settings
            } finally {
                working = false
            }
            if (message != null) snackbar.showSnackbar(context.getString(message))
        }
    }

    SettingsPageScaffold(
        title = context.getString(R.string.niro_lan_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.lan",
    ) {
        SettingsGroup(header = context.getString(R.string.niro_lan_title)) {
            SettingsCardBody {
                Text(
                    text = context.getString(R.string.niro_lan_off_by_default),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NiroDivider()
            NiroRow(
                title = context.getString(R.string.niro_lan_enable),
                supporting = status.text(context),
                showDivider = false,
                enabled = !working,
                toggleState = config.enabled,
                announceChanges = true,
                modifier = Modifier.testTag("settings.lan.status"),
                onClick = {
                    val enabled = !config.enabled
                    operate {
                        val saved = withContext(Dispatchers.IO) { controller.setEnabled(enabled) }
                        if (enabled && saved) LanWebServerService.start(context)
                        if (!enabled) LanWebServerService.stop(context)
                        null
                    }
                },
                trailing = { Switch(checked = config.enabled, onCheckedChange = null, enabled = !working) },
            )
        }

        SettingsGroup(header = context.getString(R.string.niro_lan_password_label)) {
            SettingsCardBody {
                NiroTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = context.getString(R.string.niro_lan_password_label),
                    placeholder = context.getString(R.string.niro_lan_password_hint),
                    visualTransformation = PasswordVisualTransformation(),
                )
                Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                    NiroPrimaryButton(
                        text = context.getString(R.string.niro_lan_password_save),
                        enabled = password.length >= 12 && !working,
                        onClick = {
                            operate {
                                val chars = password.toCharArray()
                                password = ""
                                val problem = try {
                                    withContext(Dispatchers.IO) { controller.setPassword(chars) }
                                } finally {
                                    chars.fill('\u0000')
                                }
                                if (problem == null) hasPassword = true
                                when (problem) {
                                    null -> R.string.niro_lan_password_saved
                                    PasswordProblem.TOO_COMMON -> R.string.niro_lan_password_common
                                    else -> R.string.niro_lan_password_hint
                                }
                            }
                        },
                    )
                }
            }
            NiroDivider()
            NiroRow(
                title = context.getString(R.string.niro_lan_password_clear),
                supporting = if (hasPassword) context.getString(R.string.niro_lan_tls_note) else null,
                enabled = hasPassword && !working,
                onClick = if (hasPassword) {
                    {
                        operate {
                            val saved = withContext(Dispatchers.IO) { controller.clearPassword() }
                            LanWebServerService.stop(context)
                            hasPassword = withContext(Dispatchers.IO) { controller.hasPassword() }
                            if (saved) R.string.niro_lan_status_no_password else null
                        }
                    }
                } else null,
            )
        }

        SettingsGroup(header = context.getString(R.string.niro_lan_port_label)) {
            SettingsCardBody {
                NiroTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { char -> char.isDigit() }.take(5) },
                    label = context.getString(R.string.niro_lan_port_label),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (active) {
                    Text(
                        text = context.getString(R.string.niro_lan_port_requires_stop),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                    NiroTonalButton(
                        text = context.getString(R.string.niro_save),
                        enabled = !active && !working,
                        onClick = {
                            val port = portText.toIntOrNull()
                            operate {
                                if (port == null || port !in LanServerConfig.PORT_RANGE) {
                                    R.string.niro_lan_port_invalid
                                } else {
                                    withContext(Dispatchers.IO) { controller.setPort(port) }
                                    null
                                }
                            }
                        },
                    )
                }
            }
        }

        SettingsGroup(header = context.getString(R.string.niro_lan_url_label)) {
            SettingsCardBody {
                val url = remember(running) { running?.let { LanAddress.url(it.port) } }
                Text(
                    text = url ?: context.getString(R.string.niro_lan_address_unavailable),
                    style = MaterialTheme.typography.bodyLarge,
                )
                val fingerprint = running?.fingerprint?.chunked(3)?.take(6)?.joinToString(" ")?.uppercase(Locale.US)
                if (fingerprint != null) {
                    Text(
                        text = context.getString(R.string.niro_lan_fingerprint_label) + ": " + fingerprint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = context.getString(R.string.niro_lan_tls_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = context.getString(R.string.niro_lan_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                    if (active) {
                        NiroTonalButton(
                            text = context.getString(R.string.niro_lan_stop),
                            onClick = { LanWebServerService.stop(context) },
                        )
                    } else {
                        NiroPrimaryButton(
                            text = context.getString(R.string.niro_lan_start),
                            enabled = config.enabled && !working,
                            onClick = { LanWebServerService.start(context) },
                        )
                    }
                }
            }
        }
    }
}
