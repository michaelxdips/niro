package com.niro.chat.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.work.WorkManager
import com.niro.chat.R
import com.niro.chat.data.backup.AutoBackupScheduler
import com.niro.chat.data.backup.AutoBackupSettings
import com.niro.chat.data.backup.AutoBackupStore
import com.niro.chat.data.backup.AutoBackupWorker
import com.niro.chat.data.backup.BackupWorkPhase
import com.niro.chat.data.backup.BackupWorkSnapshot
import com.niro.chat.data.backup.BackupWorkStatus
import com.niro.chat.data.backup.summarizeBackupWork
import com.niro.chat.ui.components.BackupSliderModel
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTactileSlider
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.SliderPresetOption
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Scheduled backup into a folder the user picks.
 *
 * The folder is taken through the system tree picker and its grant is persisted before it is stored.
 * If the provider refuses a lasting grant, the URI is not saved: a schedule that will fail at 3 a.m.
 * is worse than no schedule.
 */
@Composable
fun AutoBackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AutoBackupStore(File(context.filesDir, AutoBackupWorker.STORE_FILE)) }
    val workManager = remember(context) { WorkManager.getInstance(context) }
    val manualInfos by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkFlow(AutoBackupScheduler.RUN_NOW_NAME)
    }.collectAsState(initial = emptyList())
    val periodicInfos by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkFlow(AutoBackupScheduler.UNIQUE_NAME)
    }.collectAsState(initial = emptyList())
    val workStatus = remember(manualInfos, periodicInfos) {
        summarizeBackupWork(
            manual = manualInfos.map { BackupWorkSnapshot(it.state, it.outputData.getString(AutoBackupWorker.KEY_ERROR)) },
            periodic = periodicInfos.map { BackupWorkSnapshot(it.state, it.outputData.getString(AutoBackupWorker.KEY_ERROR)) },
        )
    }
    var settings by remember { mutableStateOf(store.read()) }
    var draftIntervalHours by remember(settings.intervalHours) { mutableIntStateOf(settings.intervalHours) }
    var draftKeepCopies by remember(settings.keepCopies) {
        mutableIntStateOf(settings.keepCopies.coerceIn(BackupSliderModel.MIN_KEEP_COPIES, BackupSliderModel.MAX_KEEP_COPIES))
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(workStatus) {
        if (workStatus.phase == BackupWorkPhase.SUCCEEDED ||
            workStatus.phase == BackupWorkPhase.FAILED ||
            workStatus.phase == BackupWorkPhase.CANCELLED
        ) {
            settings = withContext(Dispatchers.IO) { store.read() }
        }
    }

    fun message(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    fun persist(transform: (AutoBackupSettings) -> AutoBackupSettings) {
        scope.launch {
            val updated = withContext(Dispatchers.IO) { store.update(transform) }
            settings = updated
            AutoBackupScheduler.apply(context, updated)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val granted = runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }.isSuccess
        if (!granted) {
            message(context.getString(R.string.niro_backup_no_persist))
            return@rememberLauncherForActivityResult
        }
        persist { it.copy(treeUri = uri.toString()) }
        message(context.getString(R.string.niro_backup_folder_saved))
    }

    SettingsPageScaffold(
        title = context.getString(R.string.niro_backup_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.backup",
    ) {
        SettingsGroup(header = context.getString(R.string.niro_backup_title)) {
            NiroRow(
                title = context.getString(R.string.niro_backup_enable),
                supporting = context.getString(R.string.niro_backup_note),
                showDivider = true,
                toggleState = settings.enabled,
                onClick = {
                    val enabled = !settings.enabled
                    if (enabled && settings.treeUri == null) {
                        message(context.getString(R.string.niro_backup_no_folder))
                    } else {
                        persist { it.copy(enabled = enabled) }
                    }
                },
                trailing = { Switch(checked = settings.enabled, onCheckedChange = null) },
            )
            NiroRow(
                title = context.getString(R.string.niro_backup_folder),
                supporting = settings.treeUri ?: context.getString(R.string.niro_backup_no_folder),
                onClick = { picker.launch(null) },
                showDivider = false,
            )
        }
        SettingsGroup(header = context.getString(R.string.niro_backup_folder)) {
            SettingsCardBody {
                Row(modifier = Modifier.fillMaxWidth()) {
                    NiroTonalButton(
                        text = context.getString(R.string.niro_backup_choose_folder),
                        onClick = { picker.launch(null) },
                    )
                }
            }
            NiroDivider()
            NiroRow(
                title = lastBackupTitle(context, settings),
                showDivider = true,
            )
            val statusText = workStatusText(context, workStatus, settings.lastError)
            if (statusText != null) {
                val isError = workStatus.phase == BackupWorkPhase.FAILED ||
                    (workStatus.phase == BackupWorkPhase.IDLE && !settings.lastError.isNullOrBlank())
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                        .niroLiveRegion(),
                )
                NiroDivider()
            }
            val backupBusy = workStatus.phase == BackupWorkPhase.RUNNING || workStatus.phase == BackupWorkPhase.ENQUEUED
            NiroRow(
                title = context.getString(R.string.niro_backup_run_now),
                enabled = !backupBusy,
                onClick = {
                    if (settings.treeUri == null) {
                        message(context.getString(R.string.niro_backup_no_folder))
                    } else {
                        AutoBackupScheduler.runNow(context)
                        message(context.getString(R.string.niro_backup_queued))
                    }
                },
            )
        }

        SettingsGroup(header = context.getString(R.string.niro_backup_interval, draftIntervalHours)) {
            Column(
                modifier = Modifier.padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                val intervalIdx = BackupSliderModel.indexForIntervalHours(draftIntervalHours)
                NiroTactileSlider(
                    title = stringResource(R.string.niro_backup_interval_title),
                    supporting = stringResource(R.string.niro_backup_interval, draftIntervalHours),
                    valueLabel = stringResource(R.string.niro_backup_interval_badge, draftIntervalHours),
                    value = intervalIdx.toFloat(),
                    onValueChange = { raw ->
                        draftIntervalHours = BackupSliderModel.intervalHoursForIndex(raw.roundToInt())
                    },
                    valueRange = 0f..BackupSliderModel.intervalHourStops.lastIndex.toFloat(),
                    steps = (BackupSliderModel.intervalHourStops.size - 2).coerceAtLeast(0),
                    presets = listOf(6, 12, 24, 72, 168).map { hours ->
                        SliderPresetOption(
                            label = stringResource(R.string.niro_backup_interval_badge, hours),
                            value = BackupSliderModel.indexForIntervalHours(hours).toFloat(),
                        )
                    },
                    sliderTestTag = "settings.backup.intervalSlider",
                )
                NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                NiroTactileSlider(
                    title = stringResource(R.string.niro_backup_keep_title),
                    supporting = stringResource(R.string.niro_backup_keep, draftKeepCopies),
                    valueLabel = stringResource(R.string.niro_backup_keep_badge, draftKeepCopies),
                    value = draftKeepCopies.toFloat(),
                    onValueChange = { raw -> draftKeepCopies = BackupSliderModel.snapKeepCopies(raw) },
                    valueRange = BackupSliderModel.MIN_KEEP_COPIES.toFloat()..BackupSliderModel.MAX_KEEP_COPIES.toFloat(),
                    steps = BackupSliderModel.MAX_KEEP_COPIES - BackupSliderModel.MIN_KEEP_COPIES - 1,
                    sliderTestTag = "settings.backup.keepSlider",
                )
                Row(modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs)) {
                    NiroPrimaryButton(
                        text = context.getString(R.string.niro_save),
                        onClick = {
                            val candidate = settings.copy(intervalHours = draftIntervalHours, keepCopies = draftKeepCopies)
                            val problem = candidate.validationError()
                            if (problem != null) {
                                message(problem)
                            } else {
                                persist { it.copy(intervalHours = draftIntervalHours, keepCopies = draftKeepCopies) }
                                message(context.getString(R.string.niro_saved))
                            }
                        },
                    )
                }
                NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
                Text(
                    text = context.getString(R.string.niro_backup_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun workStatusText(
    context: android.content.Context,
    status: BackupWorkStatus,
    persistedError: String?,
): String? = when (status.phase) {
    BackupWorkPhase.RUNNING -> context.getString(R.string.niro_backup_status_running)
    BackupWorkPhase.ENQUEUED, BackupWorkPhase.BLOCKED -> context.getString(R.string.niro_backup_status_enqueued)
    BackupWorkPhase.SUCCEEDED -> context.getString(R.string.niro_backup_status_succeeded)
    BackupWorkPhase.FAILED -> {
        val reason = status.error?.takeIf { it.isNotBlank() } ?: persistedError?.takeIf { it.isNotBlank() }
        if (reason != null) {
            context.getString(R.string.niro_backup_status_failed, reason)
        } else {
            context.getString(R.string.niro_backup_status_failed_generic)
        }
    }
    BackupWorkPhase.CANCELLED -> context.getString(R.string.niro_backup_status_cancelled)
    BackupWorkPhase.IDLE -> persistedError?.takeIf { it.isNotBlank() }?.let {
        context.getString(R.string.niro_backup_status_failed, it)
    }
}

private fun lastBackupTitle(context: android.content.Context, settings: AutoBackupSettings): String {
    val at = settings.lastBackupAtEpochMs ?: return context.getString(R.string.niro_backup_never)
    val formatted = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))
    return context.getString(R.string.niro_backup_last, formatted)
}
