package com.niro.chat.ui.settings

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.niro.chat.R
import com.niro.chat.data.AppLanguage
import com.niro.chat.data.AppSettings
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.data.KnownModel
import com.niro.chat.lan.LanRuntime
import com.niro.chat.lan.LanServerStatus
import com.niro.chat.ui.components.GenerationSliderModel
import com.niro.chat.ui.components.NiroBadge
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroSegmentedSelector
import com.niro.chat.ui.components.NiroTactileSlider
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.SliderPresetOption
import com.niro.chat.ui.components.formatTokenCount
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.shell.NiroRoutes
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.ThemePreset
import com.niro.chat.ui.theme.niroControlEdge
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.viewmodel.ProviderCatalogStatus
import com.niro.chat.viewmodel.ProviderDetailNotice
import com.niro.chat.viewmodel.ProviderRow
import com.niro.chat.viewmodel.ProvidersViewModel
import com.niro.core.model.ModelId
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Shared settings chrome: a floating back control above a large page title (the audited structure),
 * safe-drawing insets, and a snackbar host. Content scrolls as one column so a long screen never
 * traps its last row under the gesture bar.
 */
@Composable
private fun SettingsScaffold(
    title: String,
    onBack: (() -> Unit)?,
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
    showBackButton: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        SettingsPageScaffold(
            title = title,
            onBack = { onBack?.invoke() },
            snackbar = snackbar,
            testTag = "",
            showBackButton = showBackButton,
            content = content,
        )
    }
}

/** Public row used by settings screens (kept for compatibility with the existing call sites). */
@Composable
fun SettingsRow(title: String, description: String, onClick: () -> Unit) {
    NiroRow(title = title, supporting = description, onClick = onClick)
}

// ---------------------------------------------------------------------------------------------
// Settings root
// ---------------------------------------------------------------------------------------------

@Composable
@Suppress("UNUSED_PARAMETER")
fun SettingsHomeScreen(
    settings: AppSettings,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenGeneration: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenProjects: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenScheduledTasks: () -> Unit,
    onOpenExecution: () -> Unit,
    onOpenLan: () -> Unit,
    onOpenAnalytics: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenConnectors: () -> Unit = {},
    onOpenRoute: (String) -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val lanController = remember(context, inspection) {
        if (inspection) null else runCatching { LanRuntime.controller(context) }.getOrNull()
    }
    val lanStatus = lanController?.status?.collectAsState()?.value
    val lanRunning = lanStatus is LanServerStatus.Running
    val versionName = remember(context) { appVersionName(context) }
    val hasRail = LocalNiroHasNavigationRail.current

    SettingsScaffold(
        title = stringResource(R.string.niro_settings_title),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.home"),
        showBackButton = !hasRail,
    ) {
        SettingsHeroSummaryCard(
            settings = settings,
            lanRunning = lanRunning,
        )
        Group(stringResource(R.string.niro_settings_services)) {
            NiroRow(
                title = stringResource(R.string.niro_settings_providers),
                supporting = stringResource(R.string.niro_settings_providers_description),
                leadingIcon = Icons.Filled.Cloud,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenProviders,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_models),
                supporting = stringResource(R.string.niro_settings_models_description),
                leadingIcon = Icons.Filled.Dns,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenModels,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_search),
                supporting = stringResource(R.string.niro_settings_search_description),
                leadingIcon = Icons.Filled.Search,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenSearch,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_connectors),
                supporting = stringResource(R.string.niro_settings_connectors_description),
                leadingIcon = Icons.Filled.Link,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenConnectors,
                modifier = Modifier.testTag("settings.home.connectors"),
            )
        }
        Group(stringResource(R.string.niro_group_agent)) {
            NiroRow(
                title = stringResource(R.string.niro_pillar_agent_brain),
                supporting = stringResource(R.string.niro_pillar_agent_brain_description),
                leadingIcon = Icons.Filled.Psychology,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = { onOpenRoute(NiroRoutes.AGENT_BRAIN) },
                modifier = Modifier.testTag("settings.home.agentBrain"),
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_generation),
                supporting = stringResource(R.string.niro_settings_generation_description),
                leadingIcon = Icons.Filled.Tune,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenGeneration,
            )
        }
        Group(stringResource(R.string.niro_group_workspace)) {
            if (!hasRail) {
                NiroRow(
                    title = stringResource(R.string.niro_pillar_projects),
                    supporting = stringResource(R.string.niro_settings_projects_description),
                    leadingIcon = Icons.Filled.Folder,
                    tonalIconBadge = true,
                    trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    onClick = onOpenProjects,
                )
                NiroDivider()
                NiroRow(
                    title = stringResource(R.string.niro_panel_files),
                    supporting = stringResource(R.string.niro_settings_files_description),
                    leadingIcon = Icons.Filled.FolderOpen,
                    tonalIconBadge = true,
                    trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    onClick = onOpenFiles,
                )
                NiroDivider()
            }
            NiroRow(
                title = stringResource(R.string.niro_settings_scheduled_tasks),
                supporting = stringResource(R.string.niro_settings_scheduled_tasks_description),
                leadingIcon = Icons.Filled.Schedule,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenScheduledTasks,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_analytics_title),
                supporting = stringResource(R.string.niro_settings_usage_description),
                leadingIcon = Icons.Filled.Insights,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenAnalytics,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_backup),
                supporting = stringResource(R.string.niro_settings_backup_description),
                leadingIcon = Icons.Filled.Backup,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenBackup,
            )
        }
        SettingsAdvancedEntries(
            onOpenRoute = onOpenRoute,
            entries = settingsAdvancedEntries.take(1),
        )
        Group(stringResource(R.string.niro_settings_network)) {
            NiroRow(
                title = stringResource(R.string.niro_settings_network),
                supporting = stringResource(R.string.niro_settings_network_description),
                leadingIcon = Icons.Filled.SettingsEthernet,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenNetwork,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_execution),
                supporting = stringResource(R.string.niro_settings_execution_description),
                leadingIcon = Icons.Filled.Terminal,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenExecution,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_lan),
                supporting = stringResource(R.string.niro_settings_lan_description),
                leadingIcon = Icons.Filled.Lan,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenLan,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_diagnostics_title),
                supporting = stringResource(R.string.niro_settings_diagnostics_description),
                leadingIcon = Icons.Filled.BugReport,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenDiagnostics,
            )
        }
        Group(stringResource(R.string.niro_settings_appearance_language)) {
            NiroRow(
                title = stringResource(R.string.niro_settings_appearance),
                supporting = stringResource(R.string.niro_settings_appearance_description),
                leadingIcon = Icons.Filled.Palette,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenAppearance,
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_settings_theme_studio),
                supporting = stringResource(R.string.niro_settings_theme_studio_description),
                leadingIcon = Icons.Filled.Brush,
                tonalIconBadge = true,
                trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onClick = onOpenTheme,
            )
        }
        Group(stringResource(R.string.niro_settings_about)) {
            NiroRow(
                title = "Niro $versionName",
                supporting = stringResource(R.string.niro_settings_about_description),
                leadingIcon = Icons.Filled.Info,
                tonalIconBadge = true,
                trailingChevron = null,
            )
        }
    }
}

private fun appVersionName(context: android.content.Context): String = runCatching {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(0),
        )
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    info.versionName?.takeIf { it.isNotBlank() } ?: "0.2.0"
}.getOrDefault("0.2.0")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsHeroSummaryCard(
    settings: AppSettings,
    lanRunning: Boolean,
) {
    val presetName = stringResource(
        when (ThemePreset.fromId(settings.themePreset)) {
            ThemePreset.EVERGREEN -> R.string.niro_theme_preset_evergreen
            ThemePreset.WARM_PAPER -> R.string.niro_theme_preset_warm_paper
            ThemePreset.OBSIDIAN -> R.string.niro_theme_preset_obsidian
        },
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)
            .clip(NiroShapeTokens.card)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, NiroShapeTokens.card)
            .niroHairline(NiroShapeTokens.card, alpha = FlagshipAlpha.borderSubtle)
            .padding(NiroSpacing.lg)
            .testTag("settings.heroCard"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.niro_settings_status_header),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = activeModelSummary(settings),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            NiroBadge(text = stringResource(R.string.niro_settings_status_theme, presetName))
            NiroBadge(
                text = stringResource(
                    if (settings.localModelsEnabled) R.string.niro_settings_status_local_on else R.string.niro_settings_status_local_off,
                ),
                containerColor = if (settings.localModelsEnabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (settings.localModelsEnabled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            NiroBadge(
                text = stringResource(
                    if (lanRunning) R.string.niro_settings_status_lan_on else R.string.niro_settings_status_lan_off,
                ),
                containerColor = if (lanRunning) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (lanRunning) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun activeModelSummary(settings: AppSettings): String {
    val provider = settings.activeProviderId
    val model = settings.activeModelId
    return when {
        provider == null -> stringResource(R.string.niro_settings_active_model_missing)
        model == null -> stringResource(R.string.niro_settings_model_missing_for_provider, provider)
        else -> stringResource(R.string.niro_settings_model_on_provider, model, provider)
    }
}

@Composable
private fun Group(
    header: String,
    selectableGroup: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    NiroGroupHeader(text = header)
    Column(
        modifier = Modifier
            .padding(horizontal = NiroSpacing.lg)
            .then(if (selectableGroup) Modifier.selectableGroup() else Modifier),
    ) {
        NiroGroupCard { content() }
    }
}

// ---------------------------------------------------------------------------------------------
// Providers
// ---------------------------------------------------------------------------------------------

@Composable
fun ProvidersScreen(
    viewModel: ProvidersViewModel,
    onBack: () -> Unit,
    onOpenProvider: (String) -> Unit,
    onAddProvider: () -> Unit,
) {
    val rows by viewModel.rows.collectAsState()
    val catalogStatus by viewModel.catalogStatus.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.niro_settings_providers),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.providers"),
    ) {
        if (catalogStatus == ProviderCatalogStatus.FAILED) {
            NiroErrorBanner(
                message = stringResource(R.string.niro_provider_catalog_failed),
                onRetry = { viewModel.refresh() },
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            )
        }
        if (catalogStatus == ProviderCatalogStatus.LOADING && rows.isEmpty()) {
            NiroLoading(
                label = stringResource(R.string.niro_providers_loading),
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
            )
        } else {
            Group(stringResource(R.string.niro_providers_builtin)) {
                if (rows.none { !it.isCustom }) {
                    NiroRow(title = stringResource(R.string.niro_providers_loading), announceChanges = true)
                } else {
                    rows.filterNot { it.isCustom }.forEachIndexed { index, row ->
                        if (index > 0) NiroDivider()
                        ProviderItem(row = row, onOpenProvider = onOpenProvider)
                    }
                }
            }

            Group(stringResource(R.string.niro_providers_custom)) {
                val custom = rows.filter { it.isCustom }
                if (custom.isEmpty()) {
                    NiroRow(
                        title = stringResource(R.string.niro_providers_custom_empty),
                        supporting = stringResource(R.string.niro_providers_custom_empty_desc),
                    )
                } else {
                    custom.forEachIndexed { index, row ->
                        if (index > 0) NiroDivider()
                        ProviderItem(row = row, onOpenProvider = onOpenProvider)
                    }
                }
            }
        }

        NiroPrimaryButton(
            text = stringResource(R.string.niro_providers_add),
            onClick = onAddProvider,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.lg)
                .testTag("settings.providers.add"),
        )
    }
}

@Composable
private fun ProviderItem(row: ProviderRow, onOpenProvider: (String) -> Unit) {
    NiroRow(
        title = row.displayName,
        supporting = when {
            !row.implemented -> stringResource(R.string.niro_providers_adapter_unimplemented)
            row.modelCount == 0 -> stringResource(R.string.niro_providers_not_configured)
            else -> stringResource(R.string.niro_providers_item_summary, row.modelCount, row.baseUrl)
        },
        leadingIcon = Icons.Filled.Cloud,
        badge = if (row.isActive) stringResource(R.string.niro_providers_active_badge) else null,
        trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        onClick = { onOpenProvider(row.id) },
    )
}

@Composable
fun ProviderDetailScreen(
    providerId: String,
    viewModel: ProvidersViewModel,
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
) {
    val snackbar = remember(providerId) { SnackbarHostState() }
    val state by viewModel.detail.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val detail = state?.takeIf { it.providerId == providerId }
    val models = detail?.models.orEmpty()
    val loading = detail == null || detail.loading
    val discovering = detail?.discovering == true
    val modelsEditable = !loading && !discovering
    var keyDraft by remember(providerId) { mutableStateOf("") }
    var manualModel by remember(providerId) { mutableStateOf("") }
    var confirmRemove by remember(providerId) { mutableStateOf(false) }

    DisposableEffect(viewModel, providerId) {
        viewModel.open(providerId)
        viewModel.refresh()
        onDispose { viewModel.close(providerId) }
    }
    val notice = detail?.notice
    val noticeText = notice?.let { providerDetailNotice(it) }
    LaunchedEffect(providerId, notice, noticeText) {
        if (notice != null && noticeText != null) {
            snackbar.showSnackbar(noticeText)
            viewModel.clearDetailNotice(providerId, notice)
        }
    }

    val row = rows.firstOrNull { it.id == providerId }
    val known = rows.isNotEmpty()

    SettingsScaffold(
        title = row?.displayName ?: providerId,
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.provider.detail"),
    ) {
        if (known && row == null) {
            Box(modifier = Modifier.fillMaxWidth().padding(NiroSpacing.xxl), contentAlignment = Alignment.Center) {
                NiroEmptyState(
                    title = stringResource(R.string.niro_providers_not_found),
                    description = stringResource(R.string.niro_providers_not_found_desc, providerId),
                )
            }
            return@SettingsScaffold
        }

        Group(stringResource(R.string.niro_providers_connection_header)) {
            NiroRow(
                title = stringResource(R.string.niro_conn_test_title),
                supporting = stringResource(R.string.niro_providers_test_conn_desc),
                leadingIcon = Icons.Filled.NetworkCheck,
                onClick = onOpenDiagnostics,
            )
        }

        Group(stringResource(R.string.niro_providers_api_key_header)) {
            val hasKey = viewModel.hasKey(providerId)
            NiroRow(
                title = stringResource(
                    if (hasKey) R.string.niro_providers_key_stored else R.string.niro_providers_key_missing,
                ),
                supporting = stringResource(
                    if (hasKey) R.string.niro_providers_key_stored_desc else R.string.niro_providers_key_missing_desc,
                ),
                badge = if (hasKey) stringResource(R.string.niro_providers_key_secure_badge) else null,
                trailingChevron = null,
            )
            NiroDivider()
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                NiroTextField(
                    value = keyDraft,
                    onValueChange = { keyDraft = it },
                    label = stringResource(R.string.niro_providers_new_key_label),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.testTag("settings.provider.key"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm)) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_providers_save_key),
                        enabled = keyDraft.isNotBlank(),
                        onClick = {
                            viewModel.saveKey(providerId, keyDraft)
                            keyDraft = ""
                        },
                    )
                    NiroTonalButton(
                        text = stringResource(R.string.niro_remove),
                        enabled = hasKey,
                        onClick = { viewModel.saveKey(providerId, "") },
                    )
                }
            }
        }

        Group(stringResource(R.string.niro_settings_models)) {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                if (loading || discovering) {
                    NiroLoading(label = stringResource(
                        if (discovering) R.string.niro_providers_fetching_models else R.string.niro_provider_models_loading,
                    ))
                } else {
                    NiroTonalButton(
                        text = stringResource(R.string.niro_providers_fetch_models),
                        onClick = { viewModel.discoverModels(providerId) },
                    )
                }
                NiroTextField(
                    value = manualModel,
                    onValueChange = { manualModel = it },
                    label = stringResource(R.string.niro_providers_add_manual_model),
                    singleLine = true,
                    enabled = modelsEditable,
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_providers_add_model),
                    enabled = modelsEditable && manualModel.isNotBlank(),
                    onClick = {
                        viewModel.addManualModel(providerId, manualModel.trim())
                        manualModel = ""
                    },
                )
            }
            if (models.isEmpty() && modelsEditable) {
                NiroDivider()
                NiroRow(
                    title = stringResource(R.string.niro_providers_no_models),
                    supporting = stringResource(R.string.niro_providers_no_models_desc),
                    trailingChevron = null,
                    announceChanges = true,
                )
            } else {
                models.forEach { model: KnownModel ->
                    NiroDivider()
                    ModelRow(
                        model = model,
                        enabled = modelsEditable,
                        onUse = { viewModel.activate(providerId, model.modelId) },
                        onRemove = { viewModel.removeModel(providerId, model.modelId) },
                    )
                }
            }
        }

        Group(stringResource(R.string.niro_providers_danger_zone)) {
            NiroRow(
                title = stringResource(R.string.niro_providers_remove),
                supporting = stringResource(R.string.niro_providers_remove_desc),
                leadingIcon = Icons.Filled.Delete,
                trailingChevron = null,
                onClick = { confirmRemove = true },
            )
        }
    }

    if (confirmRemove) {
        NiroConfirmDialog(
            title = stringResource(R.string.niro_providers_remove_confirm_title),
            text = stringResource(R.string.niro_providers_remove_confirm_body, row?.displayName ?: providerId),
            confirmLabel = stringResource(R.string.niro_remove),
            onConfirm = {
                viewModel.removeProvider(providerId)
                confirmRemove = false
                onBack()
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

@Composable
private fun providerDetailNotice(notice: ProviderDetailNotice): String = when (notice.kind) {
    ProviderDetailNotice.Kind.LOAD_FAILED -> stringResource(R.string.niro_provider_models_load_failed)
    ProviderDetailNotice.Kind.DISCOVERY_UNAVAILABLE -> stringResource(R.string.niro_provider_discovery_unavailable)
    ProviderDetailNotice.Kind.DISCOVERY_FAILED -> stringResource(R.string.niro_provider_discovery_failed)
    ProviderDetailNotice.Kind.DISCOVERED -> stringResource(R.string.niro_provider_discovery_success, notice.count)
    ProviderDetailNotice.Kind.EDIT_FAILED -> stringResource(R.string.niro_provider_models_edit_failed)
    ProviderDetailNotice.Kind.MODEL_ALREADY_LISTED -> stringResource(R.string.niro_provider_model_already_listed)
    ProviderDetailNotice.Kind.MODEL_ADDED -> stringResource(R.string.niro_provider_model_added, notice.modelId)
    ProviderDetailNotice.Kind.KEY_REMOVED -> stringResource(R.string.niro_provider_key_removed)
    ProviderDetailNotice.Kind.KEY_STORED -> stringResource(R.string.niro_provider_key_saved)
    ProviderDetailNotice.Kind.ACTIVATED -> stringResource(R.string.niro_provider_model_activated)
}

@Composable
private fun ModelRow(model: KnownModel, enabled: Boolean, onUse: () -> Unit, onRemove: () -> Unit) {
    val context = model.contextWindowTokens
    val suffix = if (context != null && context > 0) {
        stringResource(R.string.niro_providers_model_tokens_suffix, formatTokenCount(context))
    } else {
        ""
    }
    NiroRow(
        title = model.displayName,
        supporting = model.modelId + suffix,
        badge = null,
        trailingChevron = null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NiroTextButton(text = stringResource(R.string.niro_providers_model_use), onClick = onUse, enabled = enabled)
                NiroIconButton(
                    icon = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.niro_providers_model_remove_desc, model.displayName),
                    onClick = onRemove,
                    enabled = enabled,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
fun AddProviderScreen(viewModel: ProvidersViewModel, onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val message by viewModel.message.collectAsState()
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(CustomProviderConfig.ApiFormat.OPENAI) }
    var formatMenu by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    val urlValid = baseUrl.isBlank() || isValidBaseUrl(baseUrl)

    SettingsScaffold(
        title = stringResource(R.string.niro_providers_add),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.provider.add"),
    ) {
        Group(stringResource(R.string.niro_providers_endpoint_header)) {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                NiroTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = stringResource(R.string.niro_providers_name_label),
                    placeholder = stringResource(R.string.niro_providers_name_placeholder),
                )
                NiroTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = stringResource(R.string.niro_providers_base_url_label),
                    placeholder = "https://api.example.com/v1",
                    isError = !urlValid,
                    supportingText = stringResource(
                        if (urlValid) R.string.niro_providers_base_url_hint else R.string.niro_providers_base_url_error,
                    ),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    ),
                )
            }
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_providers_api_format),
                supporting = stringResource(
                    when (format) {
                        CustomProviderConfig.ApiFormat.OPENAI -> R.string.niro_providers_format_openai
                        CustomProviderConfig.ApiFormat.OPENAI_RESPONSES -> R.string.niro_providers_format_responses
                        CustomProviderConfig.ApiFormat.ANTHROPIC -> R.string.niro_providers_format_anthropic
                        CustomProviderConfig.ApiFormat.GEMINI -> R.string.niro_providers_format_gemini
                        else -> R.string.niro_providers_format_unknown
                    },
                ),
                trailing = {
                    Box {
                        NiroTonalButton(text = format, onClick = { formatMenu = true })
                        NiroDropdownMenu(expanded = formatMenu, onDismissRequest = { formatMenu = false }) {
                            val supportedLabel = stringResource(R.string.niro_providers_format_supported)
                            CustomProviderConfig.ApiFormat.all.forEach { option ->
                                NiroMenuItem(
                                    text = option,
                                    supporting = supportedLabel,
                                    onClick = {
                                        format = option
                                        formatMenu = false
                                    },
                                )
                            }
                        }
                    }
                },
            )
        }

        NiroPrimaryButton(
            text = stringResource(R.string.niro_providers_add),
            enabled = name.isNotBlank() && baseUrl.isNotBlank() && urlValid,
            onClick = { viewModel.saveCustomProvider(null, name.trim(), baseUrl.trim(), format) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.lg),
        )
    }
}

/** Absolute http(s) URL with a host. Kept pure so the rule is obvious. */
internal fun isValidBaseUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return false
    val host = trimmed.substringAfter("://").substringBefore('/').substringBefore('?')
    return host.isNotBlank() && !host.startsWith(":") && host.any { it == '.' || it == ':' || it.isLetter() }
}

// ---------------------------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------------------------

@Composable
fun ModelsScreen(viewModel: ProvidersViewModel, onBack: () -> Unit, onOpenProvider: (String) -> Unit) {
    val rows by viewModel.rows.collectAsState()
    val catalogStatus by viewModel.catalogStatus.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.refresh() }

    SettingsScaffold(
        title = stringResource(R.string.niro_settings_models),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.models"),
    ) {
        if (catalogStatus == ProviderCatalogStatus.FAILED) {
            NiroErrorBanner(
                message = stringResource(R.string.niro_provider_catalog_failed),
                onRetry = { viewModel.refresh() },
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            )
        }
        if (catalogStatus == ProviderCatalogStatus.LOADING && rows.isEmpty()) {
            NiroLoading(
                label = stringResource(R.string.niro_providers_loading),
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
            )
        } else if (rows.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().padding(NiroSpacing.xxl), contentAlignment = Alignment.Center) {
                NiroEmptyState(
                    title = stringResource(R.string.niro_models_empty_title),
                    description = stringResource(R.string.niro_models_empty_desc),
                )
            }
        } else {
            Group(stringResource(R.string.niro_settings_providers)) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = row.displayName,
                        supporting = if (row.modelCount == 0) {
                            stringResource(R.string.niro_models_none_configured)
                        } else {
                            stringResource(R.string.niro_models_count_tap, row.modelCount)
                        },
                        badge = if (row.isActive) stringResource(R.string.niro_providers_active_badge) else null,
                        trailingChevron = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = { onOpenProvider(row.id) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Appearance
// ---------------------------------------------------------------------------------------------

@Composable
fun AppearanceScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }

    SettingsScaffold(
        title = stringResource(R.string.niro_settings_appearance),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.appearance"),
    ) {
        Group(stringResource(R.string.niro_language_title), selectableGroup = true) {
            val activeLanguage = AppLanguage.normalize(settings.language)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroSegmentedSelector(
                    options = AppLanguage.all,
                    selected = activeLanguage,
                    label = { language ->
                        stringResource(
                            when (language) {
                                AppLanguage.ENGLISH -> R.string.niro_language_english
                                AppLanguage.INDONESIAN -> R.string.niro_language_id_short
                                else -> R.string.niro_language_system
                            },
                        )
                    },
                    itemContentDescription = { language ->
                        stringResource(
                            when (language) {
                                AppLanguage.ENGLISH -> R.string.niro_language_english
                                AppLanguage.INDONESIAN -> R.string.niro_language_indonesian
                                else -> R.string.niro_language_system
                            },
                        )
                    },
                    onSelect = { language -> onUpdate { it.copy(language = language) } },
                    itemTestTag = { language -> "settings.language.$language" },
                )
                Text(
                    text = stringResource(
                        when (activeLanguage) {
                            AppLanguage.ENGLISH -> R.string.niro_language_english_description
                            AppLanguage.INDONESIAN -> R.string.niro_language_indonesian_description
                            else -> R.string.niro_language_system_description
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Group(stringResource(R.string.niro_appearance_theme), selectableGroup = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroSegmentedSelector(
                    options = AppSettings.ThemeMode.all,
                    selected = settings.themeMode,
                    label = { mode -> themeModeShortLabel(mode) },
                    itemContentDescription = { mode -> themeModeLabel(mode) },
                    icon = { mode ->
                        when (mode) {
                            AppSettings.ThemeMode.LIGHT -> Icons.Filled.LightMode
                            AppSettings.ThemeMode.DARK -> Icons.Filled.DarkMode
                            else -> Icons.Filled.BrightnessAuto
                        }
                    },
                    onSelect = { mode -> onUpdate { it.copy(themeMode = mode) } },
                    itemTestTag = { mode -> "settings.theme.$mode" },
                )
                Text(
                    text = themeModeDescription(settings.themeMode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Group(stringResource(R.string.niro_appearance_motion)) {
            // A preference the app honours must be reachable: this row was a dead label for a stored
            // value (NiroMotion.reduceMotion), so the setting existed and nothing could change it.
            NiroRow(
                title = stringResource(R.string.niro_appearance_reduce_motion),
                supporting = stringResource(R.string.niro_appearance_reduce_motion_description),
                toggleState = settings.reduceMotion,
                trailing = {
                    Switch(
                        checked = settings.reduceMotion,
                        onCheckedChange = null,
                    )
                },
                onClick = { onUpdate { it.copy(reduceMotion = !it.reduceMotion) } },
            )
        }
    }
}

@Composable
private fun themeModeShortLabel(mode: String): String = stringResource(when (mode) {
    AppSettings.ThemeMode.LIGHT -> R.string.niro_appearance_light
    AppSettings.ThemeMode.DARK -> R.string.niro_appearance_dark
    else -> R.string.niro_appearance_auto_short
})

@Composable
private fun themeModeLabel(mode: String): String = stringResource(when (mode) {
    AppSettings.ThemeMode.LIGHT -> R.string.niro_appearance_light
    AppSettings.ThemeMode.DARK -> R.string.niro_appearance_dark
    else -> R.string.niro_appearance_follow_device
})

@Composable
private fun themeModeDescription(mode: String): String = stringResource(when (mode) {
    AppSettings.ThemeMode.LIGHT -> R.string.niro_appearance_light_description
    AppSettings.ThemeMode.DARK -> R.string.niro_appearance_dark_description
    else -> R.string.niro_appearance_follow_device_description
})

// ---------------------------------------------------------------------------------------------
// Generation
// ---------------------------------------------------------------------------------------------

@Composable
fun GenerationScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var prompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt.orEmpty()) }
    var temperature by remember(settings.temperature) { mutableStateOf(settings.temperature?.toString().orEmpty()) }
    var useDefaultTokens by remember(settings.maxOutputTokens) { mutableStateOf(settings.maxOutputTokens == null) }
    var maxTokens by remember(settings.maxOutputTokens) { mutableStateOf(settings.maxOutputTokens?.toString() ?: "4096") }
    var showExactTokens by remember { mutableStateOf(false) }

    val temperatureValue = parseTemperature(temperature)
    val maxTokensValue = parseMaxTokens(maxTokens)
    val usingDefaultTemp = temperature.isBlank()
    val usingDefaultTokens = useDefaultTokens
    val tokensValid = useDefaultTokens || (maxTokens.isNotBlank() && maxTokensValue != null)

    SettingsScaffold(
        title = stringResource(R.string.niro_settings_generation),
        onBack = onBack,
        snackbar = snackbar,
        modifier = Modifier.testTag("settings.generation"),
    ) {
        Group(stringResource(R.string.niro_generation_instructions)) {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                NiroTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = stringResource(R.string.niro_generation_system_prompt),
                    supportingText = stringResource(R.string.niro_generation_system_prompt_hint),
                    singleLine = false,
                    minLines = 4,
                    maxLines = 10,
                )
            }
        }

        Group(stringResource(R.string.niro_generation_sampling)) {
            NiroRow(
                title = stringResource(R.string.niro_generation_temp_default),
                supporting = stringResource(R.string.niro_generation_temp_default_desc),
                toggleState = usingDefaultTemp,
                trailing = { Switch(checked = usingDefaultTemp, onCheckedChange = null) },
                onClick = {
                    temperature = if (usingDefaultTemp) "0.70" else ""
                },
                modifier = Modifier.testTag("settings.generation.tempDefault"),
            )
            AnimatedVisibility(
                visible = !usingDefaultTemp,
                enter = expandVertically(NiroMotion.spatialFast()) + fadeIn(NiroMotion.effectsQuick()),
                exit = shrinkVertically(NiroMotion.spatialFast()) + fadeOut(NiroMotion.effectsQuick()),
            ) {
                val numericTemp = (temperature.toDoubleOrNull() ?: 0.7).coerceIn(0.0, 2.0)
                Column(
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroTactileSlider(
                        title = stringResource(R.string.niro_generation_temperature),
                        supporting = stringResource(R.string.niro_generation_temperature_valid),
                        valueLabel = GenerationSliderModel.formatTemperature(numericTemp),
                        value = numericTemp.toFloat(),
                        onValueChange = { raw ->
                            val snapped = GenerationSliderModel.snapTemperature(raw)
                            temperature = GenerationSliderModel.formatTemperature(snapped)
                        },
                        valueRange = GenerationSliderModel.MIN_TEMP..GenerationSliderModel.MAX_TEMP,
                        steps = GenerationSliderModel.TEMP_STEPS,
                        presets = listOf(
                            SliderPresetOption(stringResource(R.string.niro_generation_temp_precise), 0.2f),
                            SliderPresetOption(stringResource(R.string.niro_generation_temp_balanced), 0.7f),
                            SliderPresetOption(stringResource(R.string.niro_generation_temp_creative), 1.2f),
                        ),
                        sliderTestTag = "settings.generation.tempSlider",
                    )
                }
            }

            NiroDivider()

            NiroRow(
                title = stringResource(R.string.niro_generation_tokens_default),
                supporting = stringResource(R.string.niro_generation_tokens_default_desc),
                toggleState = usingDefaultTokens,
                trailing = { Switch(checked = usingDefaultTokens, onCheckedChange = null) },
                onClick = {
                    useDefaultTokens = !useDefaultTokens
                    if (!useDefaultTokens && maxTokens.isBlank()) maxTokens = "4096"
                },
                modifier = Modifier.testTag("settings.generation.tokensDefault"),
            )
            AnimatedVisibility(
                visible = !usingDefaultTokens,
                enter = expandVertically(NiroMotion.spatialFast()) + fadeIn(NiroMotion.effectsQuick()),
                exit = shrinkVertically(NiroMotion.spatialFast()) + fadeOut(NiroMotion.effectsQuick()),
            ) {
                val numericTokens = (maxTokens.toIntOrNull() ?: 4096).coerceIn(1, 1_000_000)
                val sliderIdx = GenerationSliderModel.indexForMaxTokens(numericTokens)
                Column(
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroTactileSlider(
                        title = stringResource(R.string.niro_generation_max_tokens),
                        supporting = stringResource(R.string.niro_generation_max_tokens_valid),
                        valueLabel = stringResource(
                            R.string.niro_generation_tokens_badge,
                            GenerationSliderModel.formatTokenStep(numericTokens),
                        ),
                        value = sliderIdx.toFloat(),
                        onValueChange = { raw ->
                            val next = GenerationSliderModel.maxTokensForIndex(raw.roundToInt())
                            maxTokens = next.toString()
                        },
                        valueRange = 0f..GenerationSliderModel.tokenStops.lastIndex.toFloat(),
                        steps = (GenerationSliderModel.tokenStops.size - 2).coerceAtLeast(0),
                        presets = listOf(1024, 4096, 16384, 65536).map { stop ->
                            SliderPresetOption(
                                label = GenerationSliderModel.formatTokenStep(stop),
                                value = GenerationSliderModel.indexForMaxTokens(stop).toFloat(),
                            )
                        },
                        sliderTestTag = "settings.generation.tokensSlider",
                    )
                    NiroTextButton(
                        text = stringResource(R.string.niro_generation_tokens_exact_toggle),
                        onClick = { showExactTokens = !showExactTokens },
                    )
                    AnimatedVisibility(visible = showExactTokens) {
                        NiroTextField(
                            value = maxTokens,
                            onValueChange = { maxTokens = it },
                            label = stringResource(R.string.niro_generation_max_tokens),
                            supportingText = stringResource(
                                when {
                                    maxTokens.isBlank() -> R.string.niro_generation_max_tokens_error
                                    maxTokensValue == null -> R.string.niro_generation_max_tokens_error
                                    else -> R.string.niro_generation_max_tokens_valid
                                },
                            ),
                            isError = maxTokens.isBlank() || maxTokensValue == null,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                            ),
                        )
                    }
                }
            }
        }

        NiroPrimaryButton(
            text = stringResource(R.string.niro_save),
            enabled = temperatureValue != null && tokensValid,
            onClick = {
                onUpdate {
                    it.copy(
                        systemPrompt = prompt.ifBlank { null },
                        temperature = temperature.trim().takeIf { value -> value.isNotEmpty() }?.toDoubleOrNull(),
                        maxOutputTokens = if (useDefaultTokens) null else maxTokensValue,
                    )
                }
                scope.launch { snackbar.showSnackbar(context.getString(R.string.niro_saved)) }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.lg)
                .testTag("settings.generation.save"),
        )

        Text(
            text = stringResource(R.string.niro_generation_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = NiroSpacing.lg),
        )
    }
}

/** null = invalid input, blank handled by the caller. */
internal fun parseTemperature(value: String): Double? {
    if (value.isBlank()) return 0.0
    val parsed = value.toDoubleOrNull() ?: return null
    return if (parsed in 0.0..2.0) parsed else null
}

internal fun parseMaxTokens(value: String): Int? {
    if (value.isBlank()) return 0
    val parsed = value.toIntOrNull() ?: return null
    return if (parsed in 1..1_000_000) parsed else null
}
