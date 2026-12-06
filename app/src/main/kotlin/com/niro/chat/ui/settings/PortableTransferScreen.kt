package com.niro.chat.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.data.portability.DuplicatePolicy
import com.niro.chat.data.portability.FrontierImporter
import com.niro.chat.data.portability.FrontierImport
import com.niro.chat.data.portability.PortableArchiveCodec
import com.niro.chat.data.portability.PortableExportFormat
import com.niro.chat.data.portability.PortableImportResult
import com.niro.chat.data.portability.PortableSafIo
import com.niro.chat.data.portability.PortableTransfer
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroSegmentedSelector
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.launch

/**
 * Portable transfer, end to end.
 *
 * Export writes through the Storage Access Framework in JSON, Markdown or HTML. Import accepts a
 * Niro archive and the ChatGPT and Claude account exports, because those are the two shapes users
 * actually arrive with. Every import goes through [PortableTransfer]: decode, validate, then one
 * transaction, so a refused file cannot leave a half-imported history.
 *
 * The screen owns no parsing and no redaction. Both live in the portability package and are unit
 * tested; this file only moves bytes between a picker and that package.
 */
@Composable
fun PortableTransferScreen(
    transfer: PortableTransfer,
    safIo: PortableSafIo,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var format by rememberSaveable { mutableStateOf(PortableExportFormat.JSON) }
    var merge by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val policy = if (merge) DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS else DuplicatePolicy.REFUSE

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(format.mimeType),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            status = runCatching {
                val text = transfer.export(format)
                safIo.write(uri, text).getOrThrow()
                val bytes = text.toByteArray(StandardCharsets.UTF_8).size
                context.getString(R.string.niro_transfer_export_written, format.label, bytes)
            }.getOrElse { failure ->
                failure.message ?: context.getString(R.string.niro_transfer_export_failed)
            }
            busy = false
        }
    }

    val importNiroLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            status = runCatching {
                val text = safIo.read(uri).getOrThrow()
                describe(context, transfer.import(text, policy))
            }.getOrElse { failure ->
                failure.message ?: context.getString(R.string.niro_transfer_import_failed)
            }
            busy = false
        }
    }

    val importFrontierLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            status = runCatching {
                val text = safIo.read(uri).getOrThrow()
                when (val converted = FrontierImporter.convert(text)) {
                    is FrontierImport.Rejected -> converted.reason
                    is FrontierImport.Converted -> {
                        val archiveJson = PortableArchiveCodec.encode(converted.archive)
                        val described = describe(context, transfer.import(archiveJson, policy))
                        if (converted.skippedMessages == 0) {
                            described
                        } else {
                            context.getString(
                                R.string.niro_transfer_skipped_messages,
                                described,
                                converted.skippedMessages,
                            )
                        }
                    }
                }
            }.getOrElse { failure ->
                failure.message ?: context.getString(R.string.niro_transfer_import_failed)
            }
            busy = false
        }
    }

    val snackbar = remember { SnackbarHostState() }

    Box(modifier = modifier.fillMaxSize()) {
        SettingsPageScaffold(
            title = stringResource(R.string.niro_transfer_title),
            onBack = onBack,
            snackbar = snackbar,
            testTag = "portability",
        ) {
            SettingsGroup(header = stringResource(R.string.niro_transfer_export_header)) {
                SettingsCardBody {
                    Text(
                        text = stringResource(R.string.niro_transfer_export_format_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NiroSegmentedSelector(
                        options = PortableExportFormat.entries,
                        selected = format,
                        label = { it.label },
                        onSelect = { format = it },
                        itemTestTag = { "portability.format.${it.name}" },
                    )
                    Text(
                        text = stringResource(R.string.niro_transfer_export_redacted_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                NiroDivider()
                SettingsCardBody {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    ) {
                        NiroTonalButton(
                            text = stringResource(
                                if (busy) R.string.niro_transfer_working else R.string.niro_transfer_export_button,
                            ),
                            enabled = !busy,
                            onClick = {
                                exportLauncher.launch(
                                    safIo.suggestedFileName(format),
                                )
                            },
                            modifier = Modifier.testTag("portability.export"),
                        )
                    }
                }
            }

            SettingsGroup(header = stringResource(R.string.niro_transfer_import_header)) {
                NiroRow(
                    title = stringResource(R.string.niro_transfer_merge_title),
                    supporting = stringResource(R.string.niro_transfer_merge_desc),
                    toggleState = merge,
                    onClick = { merge = !merge },
                    modifier = Modifier.testTag("portability.merge"),
                )
                NiroDivider()
                SettingsCardBody {
                    NiroTonalButton(
                        text = stringResource(R.string.niro_transfer_import_niro),
                        enabled = !busy,
                        onClick = {
                            importNiroLauncher.launch(
                                arrayOf("application/json", "text/plain", "*/*"),
                            )
                        },
                        modifier = Modifier.testTag("portability.import.niro"),
                    )
                    NiroTonalButton(
                        text = stringResource(R.string.niro_transfer_import_frontier),
                        enabled = !busy,
                        onClick = {
                            importFrontierLauncher.launch(
                                arrayOf("application/json", "text/plain", "*/*"),
                            )
                        },
                        modifier = Modifier.testTag("portability.import.frontier"),
                    )
                    Text(
                        text = stringResource(R.string.niro_transfer_import_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (busy) {
                NiroLoading(
                    label = stringResource(R.string.niro_transfer_working),
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                )
            }

            status?.let { message ->
                Column(Modifier.fillMaxWidth().padding(NiroSpacing.lg)) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (busy) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier
                            .niroLiveRegion()
                            .testTag("portability.status"),
                    )
                }
            }
        }
    }
}

private fun describe(context: android.content.Context, result: PortableImportResult): String = when (result) {
    is PortableImportResult.Imported -> buildString {
        append(
            context.getString(
                R.string.niro_transfer_imported_counts,
                result.conversations,
                result.messages,
                result.runs,
            ),
        )
        if (result.skippedExistingConversations > 0) {
            append(' ')
            append(
                context.getString(
                    R.string.niro_transfer_imported_skipped,
                    result.skippedExistingConversations,
                ),
            )
        }
    }

    is PortableImportResult.Rejected -> result.rejection.userMessage
}
