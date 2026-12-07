package com.niro.chat.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import com.niro.chat.NiroApplication
import com.niro.chat.R
import com.niro.chat.diagnostics.AppDiagnostics
import com.niro.chat.diagnostics.DiagnosticsExporter
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ExportState { Empty, Preparing, Writing, CollectFailed, WriteFailed, Saved }

/** Exports one redacted JSON bundle into a user-chosen folder. */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val qualityProfile = remember(context, inspection) {
        if (inspection) null
        else (context.applicationContext as? NiroApplication)?.container?.currentQualityProfile()
    }
    var state by remember { mutableStateOf(ExportState.Empty) }
    var target by remember { mutableStateOf<Uri?>(null) }
    var credentialSlots by remember { mutableStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val busy = state == ExportState.Preparing || state == ExportState.Writing

    fun exportTo(uri: Uri) {
        if (state == ExportState.Preparing || state == ExportState.Writing) return
        target = uri
        state = ExportState.Preparing
        scope.launch {
            val (bundle, count) = try {
                withContext(Dispatchers.IO) {
                    val ids = AppDiagnostics.credentialIds(context).distinct()
                    AppDiagnostics.collector(context).collect(ids) to ids.size
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = ExportState.CollectFailed
                return@launch
            }
            state = ExportState.Writing
            val result = withContext(Dispatchers.IO) {
                DiagnosticsExporter(context.contentResolver).export(uri, bundle)
            }
            if (result.isSuccess) {
                credentialSlots = count
                state = ExportState.Saved
            } else {
                state = ExportState.WriteFailed
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) exportTo(uri)
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_diagnostics_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.diagnostics",
    ) {
        qualityProfile?.let { profile ->
            SettingsGroup(header = stringResource(R.string.niro_diagnostics_quality_header)) {
                SettingsCardBody {
                    Text(
                        text = stringResource(
                            R.string.niro_diagnostics_quality_summary,
                            profile.tier.name,
                            profile.maxImageDimensionPx,
                            profile.maxConcurrentJobs,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        SettingsGroup(header = stringResource(R.string.niro_diagnostics_title)) {
            SettingsCardBody(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(NiroSpacing.md)) {
                Text(
                    text = stringResource(R.string.niro_diagnostics_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_diagnostics_export),
                    onClick = { picker.launch(null) },
                    enabled = !busy,
                )
                when (state) {
                    ExportState.Empty -> Text(
                        text = stringResource(R.string.niro_diagnostics_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ExportState.Preparing, ExportState.Writing -> NiroLoading(
                        label = stringResource(
                            if (state == ExportState.Preparing) R.string.niro_diagnostics_preparing
                            else R.string.niro_diagnostics_writing,
                        ),
                        modifier = Modifier.niroLiveRegion(),
                    )
                    ExportState.CollectFailed, ExportState.WriteFailed -> NiroErrorBanner(
                        message = stringResource(
                            if (state == ExportState.CollectFailed) R.string.niro_diagnostics_collect_error
                            else R.string.niro_diagnostics_write_error,
                        ),
                        modifier = Modifier.niroLiveRegion(),
                        onRetry = target?.let { folder -> { exportTo(folder) } },
                    )
                    ExportState.Saved -> Text(
                        text = stringResource(R.string.niro_diagnostics_saved) + "\n" +
                            stringResource(R.string.niro_diagnostics_slots, credentialSlots),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.niroLiveRegion(),
                    )
                }
            }
        }
    }
}
