package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.niro.chat.R
import com.niro.chat.data.ResolvedSearchTarget
import com.niro.chat.data.SearchEndpointResolver
import com.niro.chat.data.SearchMode
import com.niro.chat.data.SearchProviderKind
import com.niro.chat.data.SearchSettings
import com.niro.chat.data.SearchSettingsStore
import com.niro.chat.data.SearchTargetProblem
import com.niro.chat.security.SecureCredentialStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.data.database.security.CredentialRead
import com.niro.tool.builtin.ApiKeySearchProvider
import com.niro.tool.builtin.HtmlSearchProvider
import com.niro.tool.builtin.SearchOutcome
import kotlinx.coroutines.launch

/**
 * Web-search configuration: how the tool reaches a backend, and one real search so the user can see
 * the path work (or the exact error) before a chat needs it. The key is written through
 * [SearchSettingsStore.saveApiKey] into the Keystore-backed store; it never enters the settings file.
 */
@Composable
fun SearchSettingsScreen(
    store: SearchSettingsStore,
    credentials: SecureCredentialStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val saved by store.settings.collectAsState(initial = SearchSettings())
    var mode by remember(saved.mode) { mutableStateOf(saved.mode) }
    var provider by remember(saved.provider) { mutableStateOf(saved.provider) }
    var endpoint by remember(saved.endpoint) { mutableStateOf(saved.endpoint) }
    var keyDraft by remember { mutableStateOf("") }
    var hasKey by remember(saved.credentialId) { mutableStateOf(credentials.contains(saved.credentialId)) }
    var status by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun persist(message: String? = null) {
        scope.launch {
            store.update { it.copy(mode = mode, provider = provider, endpoint = endpoint.trim()) }
            if (message != null) status = message
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_search),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.search",
    ) {
        SettingsGroup(header = stringResource(R.string.niro_search_mode_header), selectableGroup = true) {
            ModeOption(
                optionKey = "Off",
                title = stringResource(R.string.niro_search_mode_off),
                description = stringResource(R.string.niro_search_mode_off_desc),
                selected = mode == SearchMode.OFF,
                onSelect = { mode = SearchMode.OFF; persist() },
            )
            NiroDivider()
            ModeOption(
                optionKey = "Search API key",
                title = stringResource(R.string.niro_search_mode_api),
                description = stringResource(R.string.niro_search_mode_api_desc),
                selected = mode == SearchMode.API_KEY,
                onSelect = { mode = SearchMode.API_KEY; persist() },
            )
            NiroDivider()
            ModeOption(
                optionKey = "Custom HTML endpoint",
                title = stringResource(R.string.niro_search_mode_html),
                description = stringResource(R.string.niro_search_mode_html_desc),
                selected = mode == SearchMode.CUSTOM_HTML_ENDPOINT,
                onSelect = { mode = SearchMode.CUSTOM_HTML_ENDPOINT; persist() },
            )
        }

        if (mode == SearchMode.API_KEY) {
            SettingsGroup(header = stringResource(R.string.niro_search_provider_header), selectableGroup = true) {
                SearchProviderKind.all.forEachIndexed { index, kind ->
                    if (index > 0) NiroDivider()
                    val label = SearchProviderKind.label(kind)
                    ModeOption(
                        optionKey = label,
                        title = label,
                        description = stringResource(
                            if (kind == SearchProviderKind.BRAVE) {
                                R.string.niro_search_provider_brave_desc
                            } else {
                                R.string.niro_search_provider_custom_desc
                            },
                        ),
                        selected = provider == kind,
                        onSelect = {
                            provider = kind
                            if (endpoint.isBlank()) endpoint = SearchProviderKind.defaultEndpoint(kind)
                            persist()
                        },
                    )
                }
            }

            SettingsGroup(header = stringResource(R.string.niro_search_key_header)) {
                SettingsCardBody(verticalArrangement = Arrangement.spacedBy(NiroSpacing.md)) {
                    Text(
                        text = if (hasKey) {
                            stringResource(R.string.niro_search_key_stored_desc, saved.credentialId)
                        } else {
                            stringResource(R.string.niro_search_key_missing_desc)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NiroTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = stringResource(R.string.niro_providers_new_key_label),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        supportingText = stringResource(R.string.niro_search_key_hint),
                        modifier = Modifier.testTag("settings.search.key"),
                    )
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_providers_save_key),
                        enabled = keyDraft.isNotBlank(),
                        onClick = {
                            scope.launch {
                                val stored = store.saveApiKey(keyDraft)
                                if (stored) {
                                    keyDraft = ""
                                    hasKey = credentials.contains(saved.credentialId)
                                    status = context.getString(R.string.niro_search_key_stored_snack)
                                } else {
                                    status = context.getString(R.string.niro_search_key_enter_first)
                                }
                            }
                        },
                        modifier = Modifier.testTag("settings.search.saveKey"),
                    )
                }
            }
        }

        SettingsGroup(header = stringResource(R.string.niro_providers_endpoint_header)) {
            SettingsCardBody(verticalArrangement = Arrangement.spacedBy(NiroSpacing.md)) {
                NiroTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = stringResource(R.string.niro_search_endpoint_label),
                    placeholder = "https://\u2026",
                    supportingText = when (mode) {
                        SearchMode.CUSTOM_HTML_ENDPOINT ->
                            stringResource(R.string.niro_search_endpoint_html_hint)
                        SearchMode.API_KEY -> {
                            val fallback = SearchProviderKind.defaultEndpoint(provider)
                            if (fallback.isNotBlank() && endpoint.isBlank()) {
                                stringResource(R.string.niro_search_endpoint_default_hint, fallback)
                            } else {
                                stringResource(R.string.niro_search_endpoint_api_hint)
                            }
                        }
                        else -> stringResource(R.string.niro_search_endpoint_off_hint)
                    },
                    modifier = Modifier.testTag("settings.search.endpoint"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm)) {
                    val savedLabel = stringResource(R.string.niro_saved)
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_save),
                        onClick = { persist(savedLabel) },
                        modifier = Modifier.testTag("settings.search.save"),
                    )
                    NiroTonalButton(
                        text = stringResource(
                            if (busy) R.string.niro_search_searching else R.string.niro_search_test_button,
                        ),
                        enabled = !busy && mode != SearchMode.OFF,
                        onClick = {
                            scope.launch {
                                busy = true
                                status = null
                                val key = keyDraft.trim().ifBlank {
                                    (credentials.read(saved.credentialId) as? CredentialRead.Readable)?.value
                                }
                                status = describe(
                                    context,
                                    runSearch(context, mode, provider, endpoint.trim(), key),
                                )
                                busy = false
                            }
                        },
                        modifier = Modifier.testTag("settings.search.test"),
                    )
                }
                if (busy) {
                    NiroLoading(label = stringResource(R.string.niro_search_searching))
                }
                status?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().niroLiveRegion().testTag("settings.search.status"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeOption(
    optionKey: String,
    title: String,
    description: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)
            .testTag("settings.search.option.$optionKey"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = NiroSpacing.md)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One real search, so the test button proves the path instead of restating the settings. */
private suspend fun runSearch(
    context: android.content.Context,
    mode: String,
    provider: String,
    endpoint: String,
    key: String?,
): SearchOutcome = when (
    val target = SearchEndpointResolver.resolve(
        SearchSettings(mode = mode, provider = provider, endpoint = endpoint),
        key,
    )
) {
    is ResolvedSearchTarget.ApiKey ->
        ApiKeySearchProvider({ key }, target.endpoint).search(TEST_QUERY, TEST_COUNT, null)
    is ResolvedSearchTarget.CustomHtml ->
        HtmlSearchProvider(target.endpoint).search(TEST_QUERY, TEST_COUNT, null)
    is ResolvedSearchTarget.Unavailable -> SearchOutcome.Failed(
        context.getString(
            when (target.reason) {
                SearchTargetProblem.OFF -> R.string.niro_search_err_off
                SearchTargetProblem.MISSING_API_KEY -> R.string.niro_search_err_no_key
                SearchTargetProblem.MISSING_ENDPOINT -> R.string.niro_search_err_no_endpoint
                SearchTargetProblem.INVALID_ENDPOINT -> R.string.niro_search_err_invalid_endpoint
            },
        ),
    )
}

private fun describe(context: android.content.Context, outcome: SearchOutcome): String = when (outcome) {
    is SearchOutcome.Failed -> context.getString(R.string.niro_search_failed, outcome.message)
    is SearchOutcome.Hits -> if (outcome.hits.isEmpty()) {
        context.getString(R.string.niro_search_no_results)
    } else {
        val first = outcome.hits.first().title
        context.getString(R.string.niro_search_results, outcome.hits.size, first)
    }
}

private const val TEST_QUERY = "Niro search connectivity test"
private const val TEST_COUNT = 5
