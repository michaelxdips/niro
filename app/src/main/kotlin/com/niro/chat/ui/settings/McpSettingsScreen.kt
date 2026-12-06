package com.niro.chat.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.R
import com.niro.chat.data.KeystoreMcpSecretStore
import com.niro.chat.data.McpAuthHeader
import com.niro.chat.data.McpServerConfig
import com.niro.chat.data.McpServerStore
import com.niro.chat.data.McpTransportKind
import com.niro.chat.data.isValidMcpServerUrl
import com.niro.chat.security.SecureCredentialStore
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.tool.mcp.McpClient
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Everything the MCP settings screen draws. The token typed into an editor is never part of it once saved. */
data class McpSettingsUiState(
    val servers: List<McpServerConfig> = emptyList(),
    val loading: Boolean = true,
    val draft: McpServerDraft? = null,
    val tests: Map<String, McpTestStatus> = emptyMap(),
    val message: String? = null,
)

/** In-progress editor. [token] is write-only: it is handed to the Keystore store and dropped. */
data class McpServerDraft(
    val id: String? = null,
    val name: String = "",
    val url: String = "",
    val enabled: Boolean = true,
    val transport: String = McpTransportKind.STREAMABLE_HTTP,
    val headerName: String = "Authorization",
    val token: String = "",
    val storedCredentialId: String? = null,
) {
    val editing: Boolean get() = id != null

    val isValid: Boolean get() = name.isNotBlank() && isValidMcpServerUrl(url)
}

/** Outcome of Test connection: either the discovered tool names or a stage-tagged error. */
data class McpConnectionTest(
    val serverId: String,
    val ok: Boolean,
    val detail: String,
    val tools: List<String> = emptyList(),
)

sealed interface McpTestStatus {
    data class Running internal constructor(val request: Any = Any(), val valid: Boolean = true) : McpTestStatus
    data class Finished(val outcome: McpConnectionTest) : McpTestStatus
}

/** One bundle of callbacks so the content composable stays free of the view model. */
class McpSettingsActions(
    val add: () -> Unit = {},
    val edit: (String) -> Unit = {},
    val toggle: (String, Boolean) -> Unit = { _, _ -> },
    val test: (String) -> Unit = {},
    val remove: (String) -> Unit = {},
    val dismissDraft: () -> Unit = {},
    val changeDraft: ((McpServerDraft) -> McpServerDraft) -> Unit = {},
    val saveDraft: () -> Unit = {},
    val forgetToken: (String) -> Unit = {},
    val messageShown: () -> Unit = {},
)

/**
 * MCP settings state holder.
 *
 * The screen only ever sees [McpServerConfig], which carries credential *ids*. A token travels in
 * exactly two directions: from the editor into [McpServerStore.storeSecret], and from that store into
 * an outgoing request. It is never read back into the UI.
 */
class McpSettingsViewModel(
    private val store: McpServerStore,
    private val clientFactory: (McpServerConfig, Map<String, String>) -> McpClient = { config, headers ->
        McpClient(config.name, config.url, headers)
    },
    private val appContext: Context? = null,
) : ViewModel() {

    constructor(context: Context) : this(
        store = McpServerStore.create(context, KeystoreMcpSecretStore(SecureCredentialStore(context))),
        appContext = context.applicationContext,
    )

    private val _state = MutableStateFlow(McpSettingsUiState())
    val state: StateFlow<McpSettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            store.servers().collect { servers ->
                val ids = servers.mapTo(mutableSetOf()) { it.id }
                _state.update { state ->
                    state.copy(servers = servers, loading = false, tests = state.tests.filterKeys { it in ids })
                }
            }
        }
    }

    private fun localizedText(@androidx.annotation.StringRes resId: Int, vararg args: Any, fallback: String): String =
        appContext?.getString(resId, *args) ?: fallback

    fun startAdd() {
        _state.update {
            it.copy(draft = McpServerDraft(), message = null)
        }
    }

    fun startEdit(serverId: String) {
        val server = _state.value.servers.firstOrNull { it.id == serverId } ?: return
        val header = server.authHeaders.firstOrNull()
        _state.update {
            it.copy(
                draft = McpServerDraft(
                    id = server.id,
                    name = server.name,
                    url = server.url,
                    enabled = server.enabled,
                    transport = server.transport,
                    headerName = header?.name ?: "Authorization",
                    storedCredentialId = header?.credentialId,
                ),
                message = null,
            )
        }
    }

    fun dismissDraft() = _state.update { it.copy(draft = null) }

    fun updateDraft(transform: (McpServerDraft) -> McpServerDraft) {
        _state.update { it.copy(draft = it.draft?.let(transform)) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    fun saveDraft() {
        val draft = _state.value.draft ?: return
        if (!draft.isValid) {
            _state.update {
                it.copy(
                    message = localizedText(
                        R.string.niro_mcp_invalid_url_message,
                        fallback = "A name and an http(s) URL are required",
                    ),
                )
            }
            return
        }
        viewModelScope.launch {
            val id = draft.id ?: "mcp-${UUID.randomUUID()}"
            val headerName = draft.headerName.trim().ifBlank { "Authorization" }
            val credentialId = draft.storedCredentialId
                ?: if (draft.token.isNotBlank()) store.credentialIdFor(id, headerName) else null
            if (credentialId != null && draft.token.isNotBlank()) store.storeSecret(credentialId, draft.token)
            val keepHeader = credentialId != null && (draft.storedCredentialId != null || draft.token.isNotBlank())
            val config = McpServerConfig(
                id = id,
                name = draft.name.trim(),
                url = draft.url.trim(),
                enabled = draft.enabled,
                transport = draft.transport,
                authHeaders = credentialId?.takeIf { keepHeader }
                    ?.let { listOf(McpAuthHeader(headerName, it)) }
                    .orEmpty(),
            )
            if (draft.editing) store.update(config) else store.add(config)
            _state.update {
                it.copy(
                    tests = it.tests.invalidate(id),
                    draft = null,
                    message = localizedText(
                        R.string.niro_mcp_saved_snack,
                        config.name,
                        fallback = "Saved ${config.name}",
                    ),
                )
            }
        }
    }

    fun forgetToken(serverId: String) {
        val server = _state.value.servers.firstOrNull { it.id == serverId } ?: return
        viewModelScope.launch {
            store.update(server.copy(authHeaders = emptyList()))
            server.authHeaders.forEach { store.forgetSecret(it.credentialId) }
            _state.update { state ->
                state.copy(
                    tests = state.tests.invalidate(serverId),
                    draft = state.draft?.copy(storedCredentialId = null, token = ""),
                    message = localizedText(R.string.niro_mcp_token_removed, fallback = "Token removed"),
                )
            }
        }
    }

    fun setEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch { store.setEnabled(serverId, enabled) }
    }

    fun remove(serverId: String) {
        viewModelScope.launch {
            store.remove(serverId)
            _state.update { state ->
                state.copy(
                    draft = state.draft?.takeIf { it.id != serverId },
                    servers = state.servers.filterNot { it.id == serverId },
                    tests = state.tests - serverId,
                    message = localizedText(R.string.niro_mcp_server_removed, fallback = "Server removed"),
                )
            }
        }
    }

    /** initialize + tools/list against the saved config; the result drives the inline status line. */
    fun testConnection(serverId: String) {
        val running = McpTestStatus.Running()
        val previous = _state.getAndUpdate { state ->
            if (state.tests[serverId] is McpTestStatus.Running || state.servers.none { it.id == serverId }) {
                state
            } else {
                state.copy(tests = state.tests + (serverId to running))
            }
        }
        if (previous.tests[serverId] is McpTestStatus.Running) return
        val server = previous.servers.firstOrNull { it.id == serverId } ?: return
        viewModelScope.launch {
            val outcome = try {
                val client = clientFactory(server, store.headers(server))
                client.initialize().fold(
                    onSuccess = { info ->
                        client.listTools().fold(
                            onSuccess = { tools ->
                                val titleVer = "${info.name.ifBlank { server.name }} ${info.version}".trim()
                                McpConnectionTest(
                                    serverId = serverId,
                                    ok = true,
                                    detail = localizedText(
                                        R.string.niro_mcp_test_ok_detail,
                                        titleVer,
                                        tools.size,
                                        info.protocolVersion,
                                        fallback = "$titleVer · ${tools.size} tool(s) · protocol ${info.protocolVersion}",
                                    ),
                                    tools = tools.map { it.name },
                                )
                            },
                            onFailure = { it.toTestFailure(serverId, "tools/list", appContext) },
                        )
                    },
                    onFailure = { it.toTestFailure(serverId, "initialize", appContext) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.toTestFailure(serverId, "connection", appContext)
            }
            _state.update { state ->
                if (state.tests[serverId] !== running) return@update state
                val sameConfig = state.servers.any { it.copy(enabled = server.enabled) == server }
                state.copy(tests = if (sameConfig) {
                    state.tests + (serverId to McpTestStatus.Finished(outcome))
                } else {
                    state.tests - serverId
                })
            }
        }
    }
}

private fun Map<String, McpTestStatus>.invalidate(serverId: String): Map<String, McpTestStatus> =
    if (serverId in this) this - serverId else this

private fun Throwable.toTestFailure(serverId: String, stage: String, context: Context?): McpConnectionTest {
    val detail = message ?: this::class.simpleName ?: ""
    val formatted = context?.getString(R.string.niro_mcp_test_failed, stage, detail) ?: "$stage failed: $detail"
    return McpConnectionTest(serverId, false, formatted)
}

// ---------------------------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------------------------

@Composable
fun McpSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val viewModel: McpSettingsViewModel = viewModel(
        factory = viewModelFactory { initializer { McpSettingsViewModel(context) } },
    )
    val state by viewModel.state.collectAsState()
    McpSettingsContent(
        state = state,
        onBack = onBack,
        actions = McpSettingsActions(
            add = viewModel::startAdd,
            edit = viewModel::startEdit,
            toggle = viewModel::setEnabled,
            test = viewModel::testConnection,
            remove = viewModel::remove,
            dismissDraft = viewModel::dismissDraft,
            changeDraft = viewModel::updateDraft,
            saveDraft = viewModel::saveDraft,
            forgetToken = viewModel::forgetToken,
            messageShown = viewModel::clearMessage,
        ),
    )
}

/** Stateless body: every value comes from [state], every action from [actions]. */
@Composable
fun McpSettingsContent(
    state: McpSettingsUiState,
    onBack: () -> Unit,
    actions: McpSettingsActions = McpSettingsActions(),
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val message = state.message
        if (message != null) {
            snackbar.showSnackbar(message)
            actions.messageShown()
        }
    }
    var pendingDelete by remember { mutableStateOf<McpServerConfig?>(null) }
    pendingDelete?.let { server ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_mcp_remove_title, server.name),
            text = stringResource(R.string.niro_mcp_remove_body),
            confirmLabel = stringResource(R.string.niro_remove),
            onConfirm = {
                actions.remove(server.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_mcp),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.mcp",
    ) {
        Text(
            text = stringResource(R.string.niro_mcp_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
        )

        if (state.loading) {
            NiroLoading(label = stringResource(R.string.niro_mcp_loading), modifier = Modifier.padding(NiroSpacing.lg))
        } else {
            McpDraftEditor(state.draft, actions)

            if (state.servers.isEmpty()) {
                NiroEmptyState(
                    title = stringResource(R.string.niro_mcp_empty_title),
                    description = stringResource(R.string.niro_mcp_empty_desc),
                    icon = Icons.Filled.Dns,
                    modifier = Modifier.padding(top = NiroSpacing.lg),
                    action = { NiroPrimaryButton(text = stringResource(R.string.niro_mcp_add_server), onClick = actions.add) },
                )
            } else {
                state.servers.forEach { server ->
                    McpServerBlock(
                        server = server,
                        state = state,
                        onToggle = { actions.toggle(server.id, !server.enabled) },
                        onTest = { actions.test(server.id) },
                        onEdit = { actions.edit(server.id) },
                        onDelete = { pendingDelete = server },
                    )
                }
                if (state.draft == null) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_mcp_add_server),
                        onClick = actions.add,
                        leadingIcon = Icons.Filled.Add,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                    )
                }
            }
        }
    }
}

@Composable
private fun McpServerBlock(
    server: McpServerConfig,
    state: McpSettingsUiState,
    onToggle: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val testStatus = state.tests[server.id]
    val testing = testStatus is McpTestStatus.Running
    val outcome = (testStatus as? McpTestStatus.Finished)?.outcome
    val auth = when {
        server.authHeaders.isEmpty() -> stringResource(R.string.niro_mcp_no_auth)
        else -> stringResource(R.string.niro_mcp_auth_keystore, server.authHeaders.joinToString { it.name })
    }
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)) {
        NiroGroupCard {
            NiroRow(
                title = server.name,
                supporting = "${server.url} · $auth",
                leadingIcon = Icons.Filled.Dns,
                trailing = { Switch(checked = server.enabled, onCheckedChange = null) },
                badge = if (server.enabled) null else stringResource(R.string.niro_mcp_off_badge),
                toggleState = server.enabled,
                onClick = onToggle,
            )
            NiroDivider()
            SettingsCardBody(verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs)) {
                if (testing) {
                    NiroLoading(label = stringResource(R.string.niro_mcp_testing_server, server.name))
                } else if (outcome != null) {
                    Text(
                        text = outcome.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (outcome.ok) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    if (outcome.tools.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.niro_mcp_tools_list, outcome.tools.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NiroTextButton(text = stringResource(R.string.niro_conn_test_title), enabled = !testing, onClick = onTest)
                    NiroTextButton(text = stringResource(R.string.niro_mcp_edit), onClick = onEdit)
                    NiroTextButton(text = stringResource(R.string.niro_mcp_delete), onClick = onDelete)
                }
            }
        }
    }
}

@Composable
private fun McpDraftEditor(draft: McpServerDraft?, actions: McpSettingsActions) {
    if (draft == null) return
    val urlInvalid = draft.url.isNotBlank() && !isValidMcpServerUrl(draft.url)
    Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)) {
        NiroGroupCard {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                Text(
                    text = stringResource(if (draft.editing) R.string.niro_mcp_edit_server else R.string.niro_mcp_add_server),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                NiroTextField(
                    value = draft.name,
                    onValueChange = { value -> actions.changeDraft { it.copy(name = value) } },
                    label = stringResource(R.string.niro_mcp_name_label),
                    placeholder = stringResource(R.string.niro_mcp_name_placeholder),
                )
                NiroTextField(
                    value = draft.url,
                    onValueChange = { value -> actions.changeDraft { it.copy(url = value) } },
                    label = stringResource(R.string.niro_mcp_url_label),
                    placeholder = "https://example.test/mcp",
                    supportingText = if (urlInvalid) stringResource(R.string.niro_mcp_url_error) else null,
                    isError = urlInvalid,
                )
                NiroTextField(
                    value = draft.headerName,
                    onValueChange = { value -> actions.changeDraft { it.copy(headerName = value) } },
                    label = stringResource(R.string.niro_mcp_header_label),
                    placeholder = "Authorization",
                    supportingText = stringResource(R.string.niro_mcp_header_hint),
                )
                NiroTextField(
                    value = draft.token,
                    onValueChange = { value -> actions.changeDraft { it.copy(token = value) } },
                    label = stringResource(R.string.niro_mcp_token_label),
                    supportingText = stringResource(
                        if (draft.storedCredentialId != null) {
                            R.string.niro_mcp_token_stored_hint
                        } else {
                            R.string.niro_mcp_token_new_hint
                        },
                    ),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_mcp_enabled_title),
                supporting = stringResource(R.string.niro_mcp_enabled_desc),
                trailing = { Switch(checked = draft.enabled, onCheckedChange = null) },
                toggleState = draft.enabled,
                onClick = { actions.changeDraft { it.copy(enabled = !it.enabled) } },
            )
            NiroDivider()
            SettingsCardBody {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val existingId = draft.id
                    if (existingId != null && draft.storedCredentialId != null) {
                        NiroTextButton(text = stringResource(R.string.niro_mcp_forget_token), onClick = { actions.forgetToken(existingId) })
                    }
                    NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = actions.dismissDraft)
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_save),
                        onClick = actions.saveDraft,
                        enabled = draft.isValid,
                        modifier = Modifier.padding(start = NiroSpacing.xs),
                    )
                }
            }
        }
    }
}
