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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import com.niro.chat.R
import com.niro.chat.data.media.PreparedMedia
import com.niro.chat.data.media.VideoFrameExtractor
import com.niro.chat.data.media.VideoFramePlan
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Frame slicer shown before a video is attached.
 *
 * A video cannot go to a text or vision model as a video, so this picker turns it into stills: the
 * user chooses how many, [VideoFrameExtractor] samples them with `MediaMetadataRetriever`, and each
 * frame is capped at 1568 px before it reaches the attachment pipeline. The frame count is bounded by
 * [VideoFramePlan.MAX_FRAMES] and the stepper is disabled at both ends instead of silently clamping.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoFrameSlicerPicker(
    file: File,
    onDismiss: () -> Unit,
    onAttach: (List<PreparedMedia>) -> Unit,
    modifier: Modifier = Modifier,
    extractor: VideoFrameExtractor = remember { VideoFrameExtractor() },
) {
    val durationState by produceState<Result<Long>?>(initialValue = null, file.path) {
        value = withContext(Dispatchers.IO) { extractor.durationUs(file) }
    }
    val durationUs = durationState?.getOrNull() ?: 0L
    val durationError = durationState?.exceptionOrNull()?.message

    var frameCount by remember(file.path) { mutableIntStateOf(3) }
    var busy by remember(file.path) { mutableStateOf(false) }
    var sliceError by remember(file.path) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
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
                .testTag("video.picker"),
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
                    text = stringResource(R.string.niro_video_picker_title),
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
                    durationState == null -> Row(
                        modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.lg),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (NiroMotion.reduceMotion) {
                            CircularProgressIndicator(
                                progress = { FlagshipAlpha.reducedMotionProgress },
                                modifier = Modifier.testTag("video.loading"),
                            )
                        } else {
                            CircularProgressIndicator(modifier = Modifier.testTag("video.loading"))
                        }
                    }
                    durationError != null || durationUs <= 0L -> Text(
                        text = durationError ?: stringResource(R.string.niro_video_picker_extract_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = NiroSpacing.md).niroLiveRegion().testTag("video.error"),
                    )
                    else -> {
                        Text(
                            text = stringResource(R.string.niro_video_picker_duration, formatDuration(durationUs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = NiroSpacing.sm),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.md),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NiroTextButton(
                                text = stringResource(R.string.niro_video_picker_fewer),
                                onClick = { if (frameCount > 1) frameCount-- },
                                enabled = frameCount > 1 && !busy,
                            )
                            Text(
                                text = if (frameCount == 1) {
                                    stringResource(R.string.niro_video_picker_one_frame, frameCount)
                                } else {
                                    stringResource(R.string.niro_video_picker_many_frames, frameCount)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("video.frameCount"),
                            )
                            NiroTextButton(
                                text = stringResource(R.string.niro_video_picker_more),
                                onClick = { if (frameCount < VideoFramePlan.MAX_FRAMES) frameCount++ },
                                enabled = frameCount < VideoFramePlan.MAX_FRAMES && !busy,
                            )
                        }
                        sliceError?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = NiroSpacing.sm).niroLiveRegion().testTag("video.error"),
                            )
                        }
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
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                ) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_cancel),
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.testTag("video.cancel"),
                    )
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_pdf_picker_attach_count, frameCount),
                        onClick = {
                            if (durationUs <= 0L || busy) return@NiroPrimaryButton
                            busy = true
                            sliceError = null
                            scope.launch {
                                val frames = withContext(Dispatchers.IO) { extractor.slice(file, frameCount) }
                                busy = false
                                frames.fold(
                                    onSuccess = { media ->
                                        onAttach(media)
                                        onDismiss()
                                    },
                                    onFailure = { sliceError = it.message ?: context.getString(R.string.niro_video_picker_extract_error) },
                                )
                            }
                        },
                        enabled = durationUs > 0L && !busy,
                        modifier = Modifier.testTag("video.attach"),
                    )
                }
            }
        }
    }
}

private fun formatDuration(durationUs: Long): String {
    val totalSeconds = (durationUs / 1_000_000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}
