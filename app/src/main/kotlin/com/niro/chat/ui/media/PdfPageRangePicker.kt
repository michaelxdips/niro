package com.niro.chat.ui.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import com.niro.chat.R
import com.niro.chat.data.media.PdfPageExporter
import com.niro.chat.data.media.PdfPageSelection
import com.niro.chat.data.media.PreparedMedia
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Page range picker shown before a PDF is attached.
 *
 * The page count is read from the PDF itself rather than trusted from a label, the range is validated
 * against that count before the Attach button enables, and attaching renders only the chosen pages to
 * PNG through [PdfPageExporter]. A PDF that cannot be opened shows the reason and no Attach button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PdfPageRangePicker(
    file: File,
    onDismiss: () -> Unit,
    onAttach: (List<PreparedMedia>) -> Unit,
    modifier: Modifier = Modifier,
    exporter: PdfPageExporter = remember { PdfPageExporter() },
) {
    val countState by produceState<Result<Int>?>(initialValue = null, file.path) {
        value = withContext(Dispatchers.IO) { exporter.pageCount(file) }
    }
    val pageCount = countState?.getOrNull() ?: 0
    val countError = countState?.exceptionOrNull()?.message

    var spec by remember(file.path) { mutableStateOf(PdfPageSelection.defaultSpec(pageCount)) }
    var busy by remember(file.path) { mutableStateOf(false) }
    var renderError by remember(file.path) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(pageCount) {
        if (spec.isBlank() && pageCount > 0) spec = PdfPageSelection.defaultSpec(pageCount)
    }
    val parsed = if (pageCount > 0) PdfPageSelection.parse(spec, pageCount) else null
    val validationError = renderError ?: parsed?.exceptionOrNull()?.message
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Surface(
            modifier = modifier
                .widthIn(max = Wave8ComponentSpacing.mediaPickerMaxWidth)
                .niroControlBorder(
                    shape = NiroShapeTokens.card,
                    fill = containerColor,
                    adjacentFill = MaterialTheme.colorScheme.background,
                )
                .testTag("pdf.picker"),
            shape = NiroShapeTokens.card,
            color = containerColor,
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(NiroSpacing.lg),
            ) {
                Text(
                    text = stringResource(R.string.niro_pdf_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = NiroSpacing.xs),
                )

                when {
                    countState == null -> Row(
                        modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.lg),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (NiroMotion.reduceMotion) {
                            CircularProgressIndicator(
                                progress = { FlagshipAlpha.reducedMotionProgress },
                                modifier = Modifier.testTag("pdf.loading"),
                            )
                        } else {
                            CircularProgressIndicator(modifier = Modifier.testTag("pdf.loading"))
                        }
                    }
                    countError != null || pageCount <= 0 -> Text(
                        text = countError ?: stringResource(R.string.niro_pdf_picker_render_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = NiroSpacing.md).niroLiveRegion().testTag("pdf.error"),
                    )
                    else -> {
                        Text(
                            text = stringResource(R.string.niro_pdf_picker_examples, pageCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = NiroSpacing.sm),
                        )
                        NiroTextField(
                            value = spec,
                            onValueChange = {
                                spec = it.take(80)
                                renderError = null
                            },
                            enabled = !busy,
                            singleLine = true,
                            label = stringResource(R.string.niro_pdf_picker_pages_label),
                            isError = validationError != null,
                            supportingText = validationError ?: stringResource(R.string.niro_pdf_picker_hint),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = NiroSpacing.xs)
                                .testTag("pdf.rangeField"),
                        )
                    }
                }

                if (busy) {
                    if (NiroMotion.reduceMotion) {
                        LinearProgressIndicator(
                            progress = { FlagshipAlpha.reducedMotionProgress },
                            modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.md),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.md),
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm, androidx.compose.ui.Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                ) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_cancel),
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.testTag("pdf.cancel"),
                    )
                    val pages = parsed?.getOrNull()
                    NiroPrimaryButton(
                        text = if (pages == null) {
                            stringResource(R.string.niro_pdf_picker_attach)
                        } else {
                            stringResource(R.string.niro_pdf_picker_attach_count, pages.size)
                        },
                        onClick = {
                            if (pages == null || busy) return@NiroPrimaryButton
                            busy = true
                            renderError = null
                            scope.launch {
                                val rendered = withContext(Dispatchers.IO) { exporter.render(file, pages) }
                                busy = false
                                rendered.fold(
                                    onSuccess = { media ->
                                        onAttach(media)
                                        onDismiss()
                                    },
                                    onFailure = { renderError = it.message ?: context.getString(R.string.niro_pdf_picker_render_error) },
                                )
                            }
                        },
                        enabled = pages != null && !busy,
                        modifier = Modifier.testTag("pdf.attach"),
                    )
                }
            }
        }
    }
}
