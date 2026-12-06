package com.niro.chat.ui.media

import android.graphics.BitmapFactory
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.niro.chat.R
import com.niro.chat.data.media.ZoomMath
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.MediaOverlayTokens
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ZOOM_STEP = 1.5f

/** Fullscreen image viewer with pinch, drag, double tap, and keyboard-operable zoom controls. */
@Composable
fun FullscreenMediaViewer(
    image: ImageBitmap?,
    contentDescription: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    var scale by remember(image) { mutableFloatStateOf(ZoomMath.MIN_SCALE) }
    var pan by remember(image) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val contentSize = remember(image, viewport) {
        if (image == null) {
            0f to 0f
        } else {
            ZoomMath.fittedContentSize(
                image.width,
                image.height,
                viewport.width.toFloat(),
                viewport.height.toFloat(),
            )
        }
    }

    fun applyScale(nextScale: Float, nextPan: Offset) {
        val clampedScale = ZoomMath.clampScale(nextScale)
        scale = clampedScale
        pan = if (clampedScale <= ZoomMath.MIN_SCALE) {
            Offset.Zero
        } else {
            Offset(
                ZoomMath.clampPan(nextPan.x, viewport.width.toFloat(), contentSize.first, clampedScale),
                ZoomMath.clampPan(nextPan.y, viewport.height.toFloat(), contentSize.second, clampedScale),
            )
        }
    }

    LaunchedEffect(viewport, image) { applyScale(scale, pan) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        applyScale(scale * zoomChange, pan + panChange)
    }
    val ready = image != null && error == null && !loading

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = modifier.fillMaxSize().testTag("media.viewer"),
            color = MediaOverlayTokens.stage,
            contentColor = MediaOverlayTokens.content,
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NiroIconButton(
                        icon = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.niro_media_close_viewer),
                        onClick = onClose,
                        modifier = Modifier.testTag("media.close"),
                        container = true,
                        containerColor = MediaOverlayTokens.controls,
                        contentColor = MediaOverlayTokens.content,
                    )
                }
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { viewport = it },
                ) {
                    when {
                        error != null -> MediaPreviewNotice(error, Modifier.testTag("media.error"), onRetry = onRetry)
                        loading -> MediaPreviewNotice(
                            stringResource(R.string.niro_viewer_image_loading),
                            Modifier.testTag("media.loading"),
                            loading = true,
                        )
                        image == null -> MediaPreviewNotice(
                            stringResource(R.string.niro_media_image_decode_failed),
                            Modifier.testTag("media.error"),
                            onRetry = onRetry,
                        )
                        else -> Image(
                            bitmap = image,
                            contentDescription = contentDescription,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                                .pointerInput(image, viewport) {
                                    detectTapGestures(onDoubleTap = { tap ->
                                        val next = ZoomMath.nextDoubleTapScale(scale)
                                        val nextPan = if (next <= ZoomMath.MIN_SCALE) {
                                            Offset.Zero
                                        } else {
                                            Offset(
                                                ZoomMath.offsetForDoubleTap(tap.x, size.width.toFloat(), contentSize.first, next),
                                                ZoomMath.offsetForDoubleTap(tap.y, size.height.toFloat(), contentSize.second, next),
                                            )
                                        }
                                        applyScale(next, nextPan)
                                    })
                                }
                                .transformable(transformState)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = pan.x
                                    translationY = pan.y
                                }
                                .testTag("media.image"),
                        )
                    }
                }
                if (ready) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(NiroSpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs, Alignment.CenterHorizontally),
                    ) {
                        NiroIconButton(
                            icon = Icons.Filled.ZoomOut,
                            contentDescription = stringResource(R.string.niro_viewer_zoom_out),
                            onClick = { applyScale(scale / ZOOM_STEP, pan / ZOOM_STEP) },
                            enabled = scale > ZoomMath.MIN_SCALE,
                            modifier = Modifier.testTag("media.zoomOut"),
                            container = true,
                            containerColor = MediaOverlayTokens.controls,
                            contentColor = MediaOverlayTokens.content,
                        )
                        NiroIconButton(
                            icon = Icons.Filled.ZoomIn,
                            contentDescription = stringResource(R.string.niro_viewer_zoom_in),
                            onClick = {
                                val next = ZoomMath.clampScale(scale * ZOOM_STEP)
                                applyScale(next, pan * (next / scale))
                            },
                            enabled = scale < ZoomMath.MAX_SCALE,
                            modifier = Modifier.testTag("media.zoomIn"),
                            container = true,
                            containerColor = MediaOverlayTokens.controls,
                            contentColor = MediaOverlayTokens.content,
                        )
                        NiroIconButton(
                            icon = Icons.Filled.ZoomOutMap,
                            contentDescription = stringResource(R.string.niro_media_reset_zoom),
                            onClick = { applyScale(ZoomMath.MIN_SCALE, Offset.Zero) },
                            enabled = scale > ZoomMath.MIN_SCALE,
                            modifier = Modifier.testTag("media.resetZoom"),
                            container = true,
                            containerColor = MediaOverlayTokens.controls,
                            contentColor = MediaOverlayTokens.content,
                        )
                    }
                }
            }
        }
    }
}

/** File-backed viewer for an artifact image or a stored attachment. */
@Composable
fun FullscreenMediaFileViewer(
    file: File,
    contentDescription: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var attempt by remember(file.path) { mutableIntStateOf(0) }
    val load = rememberMediaPreview(file.path, attempt) { decodeMediaPreview(file) }
    FullscreenMediaViewer(
        image = (load as? MediaPreviewState.Ready)?.value,
        contentDescription = contentDescription,
        onClose = onClose,
        modifier = modifier,
        loading = load is MediaPreviewState.Loading,
        error = (load as? MediaPreviewState.Error)?.let { stringResource(it.message) },
        onRetry = { attempt++ },
    )
}

internal sealed interface MediaPreviewState<out T> {
    data object Loading : MediaPreviewState<Nothing>
    data class Ready<T>(val value: T) : MediaPreviewState<T>
    data class Error(@StringRes val message: Int) : MediaPreviewState<Nothing>
}

@Composable
internal fun <T> rememberMediaPreview(
    vararg requestKeys: Any?,
    load: () -> MediaPreviewState<T>,
): MediaPreviewState<T> {
    // Each request gets a fresh state, so neither a prior error nor a prior page flashes during reload.
    val state = remember(*requestKeys) { mutableStateOf<MediaPreviewState<T>>(MediaPreviewState.Loading) }
    LaunchedEffect(*requestKeys) { state.value = withContext(Dispatchers.IO) { load() } }
    return state.value
}

@Composable
internal fun MediaPreviewNotice(
    message: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val foreground = LocalContentColor.current
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(NiroSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            if (loading) {
                if (NiroMotion.reduceMotion) {
                    CircularProgressIndicator(
                        progress = { FlagshipAlpha.reducedMotionProgress },
                        color = foreground,
                    )
                } else {
                    CircularProgressIndicator(color = foreground)
                }
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = foreground,
                textAlign = TextAlign.Center,
                modifier = Modifier.niroLiveRegion(),
            )
            if (onRetry != null) {
                NiroTextButton(
                    text = stringResource(R.string.niro_common_retry),
                    onClick = onRetry,
                    contentColor = foreground,
                )
            }
        }
    }
}

/** Bounds bitmap allocation while leaving higher resolution available to the zoom view. */
internal fun decodeMediaPreview(file: File, maxDimension: Int = 4096): MediaPreviewState<ImageBitmap> {
    return try {
        if (!file.isFile) return MediaPreviewState.Error(R.string.niro_media_image_missing)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return MediaPreviewState.Error(R.string.niro_media_image_decode_failed)
        }
        var sample = 1
        while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
            sample *= 2
        }
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return MediaPreviewState.Error(R.string.niro_media_image_decode_failed)
        MediaPreviewState.Ready(bitmap.asImageBitmap())
    } catch (_: Exception) {
        MediaPreviewState.Error(R.string.niro_media_image_decode_failed)
    }
}
