package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.niro.chat.R
import com.niro.chat.data.network.ProxySpec
import com.niro.chat.data.network.ProviderNetworkStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.viewmodel.ProviderCatalogStatus
import kotlinx.coroutines.launch

internal data class ProviderNetworkDraft(
    val protocol: String = "http",
    val host: String = "",
    val port: String = "8080",
    val headerName: String = "",
    val headerValue: String = "",
) {
    override fun toString(): String = "ProviderNetworkDraft([redacted])"

    fun proxy(): ProxySpec? = if (host.isEmpty()) null else ProxySpec(protocol, host, port.toIntOrNull() ?: -1)
}

internal class ProviderNetworkDrafts {
    private var selectedId by mutableStateOf<String?>(null)
    private val drafts = mutableStateMapOf<String, ProviderNetworkDraft>()

    fun selected(providerIds: List<String>): String? = selectedId?.takeIf(providerIds::contains) ?: providerIds.firstOrNull()

    fun select(providerIds: List<String>, providerId: String) {
        if (providerId in providerIds) selectedId = providerId
    }

    fun retain(providerIds: List<String>) {
        selectedId = selected(providerIds)
        drafts.keys.toList().filterNot(providerIds::contains).forEach { drafts.remove(it) }
    }

    fun draft(providerId: String, saved: ProxySpec?): ProviderNetworkDraft = drafts[providerId] ?: if (saved == null) {
        ProviderNetworkDraft()
    } else {
        ProviderNetworkDraft(protocol = saved.protocol, host = saved.host, port = saved.port.toString())
    }

    fun update(providerId: String, saved: ProxySpec?, change: (ProviderNetworkDraft) -> ProviderNetworkDraft) {
        drafts[providerId] = change(draft(providerId, saved))
    }

    fun withSelected(providerIds: List<String>, providerId: String, action: () -> Unit) {
        if (selected(providerIds) == providerId) action()
    }
}

private class NetworkValidation(val missingSecrets: List<String>, val invalidProxy: String?)
@Composable
fun ProviderNetworkScreen(
    store: ProviderNetworkStore,
    providers: List<Pair<String, String>>,
    onBack: () -> Unit,
    catalogStatus: ProviderCatalogStatus = ProviderCatalogStatus.READY,
    onRetry: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val drafts = remember(store) { ProviderNetworkDrafts() }
    val providerIds = remember(providers) { providers.map { it.first } }
    val latestProviderIds by rememberUpdatedState(providerIds)
    val selectedId = drafts.selected(providerIds)
    SideEffect { drafts.retain(providerIds) }
    val snackbar = remember(selectedId) { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    SettingsPageScaffold(
        title = context.getString(R.string.niro_network_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.network",
    ) {
        if (catalogStatus == ProviderCatalogStatus.FAILED) {
            SettingsGroup(header = context.getString(R.string.niro_network_provider)) {
                NiroRow(title = context.getString(R.string.niro_provider_catalog_failed), announceChanges = true)
                if (onRetry != null) {
                    NiroDivider()
                    SettingsCardBody {
                        NiroTextButton(text = context.getString(R.string.niro_provider_catalog_retry), onClick = onRetry)
                    }
                }
            }
        }
        if (selectedId == null) {
            when (catalogStatus) {
                ProviderCatalogStatus.LOADING -> NiroLoading(label = context.getString(R.string.niro_providers_loading))
                ProviderCatalogStatus.READY -> NiroEmptyState(
                    title = context.getString(R.string.niro_network_provider),
                    description = context.getString(R.string.niro_network_no_providers),
                    modifier = Modifier.padding(top = NiroSpacing.xl),
                )
                ProviderCatalogStatus.FAILED -> Unit
            }
            return@SettingsPageScaffold
        }

        SettingsGroup(header = context.getString(R.string.niro_network_provider)) {
            providers.forEachIndexed { index, (id, name) ->
                if (index > 0) NiroDivider()
                NiroRow(
                    title = name,
                    supporting = id,
                    showDivider = false,
                    badge = if (id == selectedId) context.getString(R.string.niro_projects_selected) else null,
                    onClick = { drafts.select(latestProviderIds, id) },
                )
            }
        }

        key(selectedId) {
            ProviderNetworkEditor(
                store = store,
                providerId = selectedId,
                drafts = drafts,
                currentProviderIds = { latestProviderIds },
                message = { text -> scope.launch { snackbar.showSnackbar(text) } },
            )
        }
    }
}

@Composable
private fun ProviderNetworkEditor(
    store: ProviderNetworkStore,
    providerId: String,
    drafts: ProviderNetworkDrafts,
    currentProviderIds: () -> List<String>,
    message: (String) -> Unit,
) {
    val context = LocalContext.current
    var refreshToken by remember(store) { mutableStateOf(0) }
    val entry = remember(store, refreshToken) { store.entry(providerId) }
    val validation = remember(store, refreshToken) {
        store.resolved(providerId).let { NetworkValidation(it.missingSecrets, it.invalidProxy) }
    }
    val draft = drafts.draft(providerId, entry.proxy)

    fun withSelected(action: () -> Unit) = drafts.withSelected(currentProviderIds(), providerId, action)

    fun edit(change: (ProviderNetworkDraft) -> ProviderNetworkDraft) = withSelected {
        drafts.update(providerId, entry.proxy, change)
    }

    SettingsGroup(header = context.getString(R.string.niro_network_proxy_label)) {
        SettingsCardBody {
            NiroTextField(
                value = draft.protocol,
                onValueChange = { input -> edit { it.copy(protocol = input.trim().lowercase()) } },
                label = context.getString(R.string.niro_network_proxy_type),
                supportingText = context.getString(R.string.niro_network_proxy_hint),
            )
            NiroTextField(
                value = draft.host,
                onValueChange = { input -> edit { it.copy(host = input.trim()) } },
                label = context.getString(R.string.niro_network_proxy_host),
                modifier = Modifier.padding(top = NiroSpacing.xs),
            )
            NiroTextField(
                value = draft.port,
                onValueChange = { input -> edit { it.copy(port = input.filter(Char::isDigit).take(5)) } },
                label = context.getString(R.string.niro_network_proxy_port),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.padding(top = NiroSpacing.xs),
            )
            Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                NiroPrimaryButton(
                    text = context.getString(R.string.niro_save),
                    onClick = {
                        withSelected {
                            val spec = drafts.draft(providerId, entry.proxy).proxy()
                            val problem = store.saveProxy(providerId, spec)
                            if (problem == null) refreshToken++
                            message(problem ?: context.getString(R.string.niro_saved))
                        }
                    },
                )
            }
        }
        NiroDivider()
        SettingsCardBody {
            val savedProxy = entry.proxy
            Text(
                text = if (savedProxy == null) {
                    context.getString(R.string.niro_network_proxy_none)
                } else {
                    context.getString(R.string.niro_network_proxy_saved, savedProxy.protocol, savedProxy.host, savedProxy.port)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            validation.invalidProxy?.let { invalid ->
                Text(text = invalid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    SettingsGroup(header = context.getString(R.string.niro_network_headers)) {
        entry.headers.forEachIndexed { index, reference ->
            if (index > 0) NiroDivider()
            NiroRow(
                title = reference.name,
                supporting = reference.credentialId,
                trailing = {
                    NiroTextButton(
                        text = context.getString(R.string.niro_remove),
                        onClick = {
                            withSelected {
                                store.removeHeader(providerId, reference.credentialId)
                                refreshToken++
                            }
                        },
                    )
                },
            )
        }
        if (entry.headers.isNotEmpty()) NiroDivider()
        SettingsCardBody {
            if (entry.headers.isEmpty()) {
                Text(
                    text = context.getString(R.string.niro_network_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (validation.missingSecrets.isNotEmpty()) {
                Text(
                    text = context.getString(R.string.niro_network_missing_secrets, validation.missingSecrets.joinToString()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            NiroTextField(
                value = draft.headerName,
                onValueChange = { input -> edit { it.copy(headerName = input) } },
                label = context.getString(R.string.niro_network_header_name),
                supportingText = context.getString(R.string.niro_network_note),
            )
            NiroTextField(
                value = draft.headerValue,
                onValueChange = { input -> edit { it.copy(headerValue = input) } },
                label = context.getString(R.string.niro_network_header_secret),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.padding(top = NiroSpacing.xs),
            )
            Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                NiroPrimaryButton(
                    text = context.getString(R.string.niro_network_add_header),
                    enabled = draft.headerName.isNotBlank() && draft.headerValue.isNotEmpty(),
                    onClick = {
                        withSelected {
                            val current = drafts.draft(providerId, entry.proxy)
                            val problem = store.addHeader(providerId, current.headerName, current.headerValue)
                            if (problem == null) {
                                edit { it.copy(headerName = "", headerValue = "") }
                                refreshToken++
                            } else {
                                message(problem)
                            }
                        }
                    },
                )
            }
        }
    }
}
