package com.niro.chat.ui.artifact

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import com.niro.chat.R
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactKind
import com.niro.chat.data.artifact.ArtifactText
import com.niro.chat.data.artifact.readArtifactText
import com.niro.chat.data.artifact.svgDocument
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.media.FullscreenMediaFileViewer
import com.niro.chat.ui.media.MediaPreviewNotice
import com.niro.chat.ui.media.MediaPreviewState
import com.niro.chat.ui.media.decodeMediaPreview
import com.niro.chat.ui.media.rememberMediaPreview
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shown for a PDF `PdfRenderer` will not open: a password prompt it cannot answer, or damage. */
const val PDF_UNOPENABLE_MESSAGE = "This PDF is locked or damaged."

/**
 * Full-screen view of one produced file or one inline fenced block.
 *
 * What it refuses, by construction:
 * - a file that no longer exists or is no longer a regular file, every branch reads through the
 *   canonical path the projection produced and reports "no longer available" instead of crashing;
 * - a PDF that `PdfRenderer` will not open, explicit message, never a blank page;
 * - remote content in HTML/SVG: JavaScript is enabled only because the document is loaded from a
 *   string (`loadDataWithBaseURL(null, …)`), while file access, content access and network loads are
 *   all off and every non-`data:`/`about:` subresource is answered 403 by the client;
 * - a binary file rendered as text: a NUL in the first 8 KiB is reported, not decoded.
 */
@Composable
fun ArtifactViewerScreen(
    artifact: Artifact,
    onClose: () -> Unit,
    onSave: (Artifact) -> Unit,
    onShare: (Artifact) -> Unit,
    onOpenExternally: (Artifact) -> Unit,
    onCopyText: (String) -> Unit,
    /** Null when the canvas cannot hold this kind, so no control is drawn that leads nowhere. */
    onOpenInCanvas: ((Artifact) -> Unit)? = null,
    modifier: Modifier = Modifier,
    embeddedInPanel: Boolean = false,
) {
    BackHandler(enabled = !embeddedInPanel, onBack = onClose)
    val scheme = MaterialTheme.colorScheme
    val background = scheme.background.toCssHex()
    val onSurface = scheme.onSurface.toCssHex()
    val isDarkTheme = scheme.background.luminance() < 0.5f
    var zoomedImage by remember(artifact.path) { mutableStateOf<File?>(null) }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("artifact.viewer"),
        color = scheme.background,
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(
                modifier = if (embeddedInPanel) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxSize().safeDrawingPadding()
                },
            ) {
                ViewerBar(
                    artifact = artifact,
                    onClose = onClose,
                    onSave = onSave,
                    onShare = onShare,
                    onOpenExternally = onOpenExternally,
                    onOpenInCanvas = onOpenInCanvas,
                    showCloseButton = !embeddedInPanel,
                )
                Box(Modifier.fillMaxSize().weight(1f)) {
                    when (artifact.kind) {
                        ArtifactKind.PDF, ArtifactKind.IMAGE -> {
                            val path = artifact.absolutePath
                            if (path == null) {
                                ViewerMessage(stringResource(R.string.niro_artifact_no_file_block))
                            } else if (artifact.kind == ArtifactKind.PDF) {
                                PdfArtifactView(File(path))
                            } else {
                                val imageFile = File(path)
                                ImageArtifactView(
                                    file = imageFile,
                                    displayName = artifact.displayName,
                                    onZoom = { zoomedImage = imageFile },
                                )
                            }
                        }
                        ArtifactKind.HTML -> WebArtifactView(
                            artifact = artifact,
                            isSvg = false,
                            background = background,
                            onSurface = onSurface,
                            isDarkTheme = isDarkTheme,
                        )
                        ArtifactKind.SVG -> WebArtifactView(
                            artifact = artifact,
                            isSvg = true,
                            background = background,
                            onSurface = onSurface,
                            isDarkTheme = isDarkTheme,
                        )
                        else -> TextArtifactView(artifact, onCopyText)
                    }
                }
            }
            zoomedImage?.let { file ->
                FullscreenMediaFileViewer(
                    file = file,
                    contentDescription = artifact.displayName,
                    onClose = { zoomedImage = null },
                )
            }
        }
    }
}

@Composable
private fun ViewerBar(
    artifact: Artifact,
    onClose: () -> Unit,
    onSave: (Artifact) -> Unit,
    onShare: (Artifact) -> Unit,
    onOpenExternally: (Artifact) -> Unit,
    onOpenInCanvas: ((Artifact) -> Unit)? = null,
    showCloseButton: Boolean = true,
) {
    var menuOpen by remember(artifact.path) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (showCloseButton) NiroSpacing.sm else NiroSpacing.md,
                end = NiroSpacing.sm,
                top = NiroSpacing.xs,
                bottom = NiroSpacing.xs,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCloseButton) {
            NiroIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.niro_artifact_close_view),
                onClick = onClose,
            )
            Spacer(Modifier.width(NiroSpacing.xs))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artifact.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${artifact.kind.labelOf()} · ${artifact.sizeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (onOpenInCanvas != null && com.niro.chat.ui.canvas.artifactSupportsCanvas(artifact)) {
            NiroTextButton(
                text = stringResource(R.string.niro_panel_canvas),
                onClick = { onOpenInCanvas(artifact) },
                modifier = Modifier.testTag("artifact.canvas"),
            )
        }
        if (!artifact.isInline) {
            Box {
                NiroIconButton(
                    icon = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.niro_artifact_actions_desc, artifact.displayName),
                    onClick = { menuOpen = true },
                    size = NiroSpacing.inlineActionSize,
                )
                NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    NiroMenuItem(
                        text = stringResource(R.string.niro_artifact_save_desc, artifact.displayName),
                        onClick = { menuOpen = false; onSave(artifact) },
                        leadingIcon = Icons.Filled.FileDownload,
                    )
                    NiroMenuItem(
                        text = stringResource(R.string.niro_artifact_share_desc, artifact.displayName),
                        onClick = { menuOpen = false; onShare(artifact) },
                        leadingIcon = Icons.Filled.Share,
                    )
                    NiroMenuItem(
                        text = stringResource(R.string.niro_artifact_open_external_desc, artifact.displayName),
                        onClick = { menuOpen = false; onOpenExternally(artifact) },
                        leadingIcon = Icons.AutoMirrored.Filled.OpenInNew,
                    )
                }
            }
        }
    }
}

/* ------------------------------------------------ pdf ------------------------------------------- */

@Composable
private fun PdfArtifactView(file: File, modifier: Modifier = Modifier) {
    var pageCount by remember(file.path) { mutableIntStateOf(0) }
    var pageIndex by remember(file.path) { mutableIntStateOf(0) }
    var attempt by remember(file.path) { mutableIntStateOf(0) }

    Column(modifier = modifier.fillMaxSize().testTag("artifact.pdf")) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val density = LocalDensity.current
            val renderWidth = with(density) { maxWidth.toPx() }.toInt().coerceIn(320, 1440)
            val requestedIndex = pageIndex
            val load = rememberMediaPreview(file.path, requestedIndex, renderWidth, attempt) {
                renderPdfPage(file, requestedIndex, renderWidth)
            }
            when (load) {
                MediaPreviewState.Loading -> MediaPreviewNotice(
                    stringResource(R.string.niro_viewer_pdf_loading),
                    Modifier.testTag("artifact.pdf.loading"),
                    loading = true,
                )
                is MediaPreviewState.Error -> MediaPreviewNotice(
                    stringResource(load.message),
                    Modifier.testTag("artifact.pdf.error"),
                    onRetry = { attempt++ },
                )
                is MediaPreviewState.Ready -> {
                    val page = load.value
                    LaunchedEffect(page) { pageCount = page.count }
                    Box(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Image(
                            bitmap = page.bitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.niro_artifact_pdf_page_desc, page.index + 1, page.count),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().testTag("artifact.pdf.page"),
                        )
                    }
                }
            }
        }
        if (pageCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NiroTextButton(
                    text = stringResource(R.string.niro_common_previous),
                    onClick = { if (pageIndex > 0) pageIndex-- },
                    enabled = pageIndex > 0,
                )
                Text(
                    text = "${pageIndex + 1} / $pageCount",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.md),
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_common_next),
                    onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                    enabled = pageIndex < pageCount - 1,
                )
            }
        }
    }
}

private data class PdfPagePreview(val bitmap: Bitmap, val index: Int, val count: Int)

private fun renderPdfPage(file: File, index: Int, targetWidth: Int): MediaPreviewState<PdfPagePreview> {
    if (!file.isFile) return MediaPreviewState.Error(R.string.niro_viewer_pdf_missing)
    val descriptor = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } catch (_: FileNotFoundException) {
        val message = if (file.isFile) R.string.niro_artifact_pdf_unopenable else R.string.niro_viewer_pdf_missing
        return MediaPreviewState.Error(message)
    } catch (_: SecurityException) {
        return MediaPreviewState.Error(R.string.niro_artifact_pdf_unopenable)
    }
    val renderer = try {
        PdfRenderer(descriptor)
    } catch (error: Exception) {
        // Ownership transfers to the renderer only if construction succeeds.
        runCatching { descriptor.close() }
        val message = if (error is SecurityException) R.string.niro_viewer_pdf_locked else R.string.niro_artifact_pdf_unopenable
        return MediaPreviewState.Error(message)
    }
    return try {
        renderer.use {
            val count = it.pageCount
            if (count <= 0) return MediaPreviewState.Error(R.string.niro_viewer_pdf_empty)
            if (index !in 0 until count) return MediaPreviewState.Error(R.string.niro_viewer_pdf_page_failed)
            it.openPage(index).use { page ->
                // Cap both axes so a very tall page does not allocate an unbounded bitmap.
                val aspect = page.height.toDouble() / page.width
                val width = minOf(targetWidth, (2880 / aspect).toInt()).coerceAtLeast(1)
                val height = (width * aspect).toInt().coerceIn(1, 2880)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                MediaPreviewState.Ready(PdfPagePreview(bitmap, index, count))
            }
        }
    } catch (_: Exception) {
        MediaPreviewState.Error(R.string.niro_viewer_pdf_page_failed)
    }
}

/* ------------------------------------------------ web ------------------------------------------- */

/**
 * HTML and SVG, from the sandbox or from a fenced block, rendered with JavaScript on for local
 * documents only.
 *
 * The document is loaded from a string with a null base URL, so it has no origin it could read files
 * from; `allowFileAccess`/`allowContentAccess` are off, network loads are blocked, link navigation is
 * cancelled, and [WebViewClient.shouldInterceptRequest] answers every request that is not `data:`,
 * `about:` or `blob:` with 403. A page cannot phone home, read the sandbox or navigate away.
 *
 * An SVG is wrapped by [svgDocument] with the active theme's background and text colours, so dark and
 * AMOLED modes never flash the old light surface behind the drawing.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebArtifactView(
    artifact: Artifact,
    isSvg: Boolean,
    background: String,
    onSurface: String,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val load by produceState<Load<String>>(
        initialValue = Load(),
        artifact.path,
        artifact.content,
        background,
        onSurface,
        isDarkTheme,
    ) {
        value = withContext(Dispatchers.IO) {
            val text = readArtifactText(artifact.content, maxBytes = 2 * 1024 * 1024)
            val document = when {
                text == null -> null
                isSvg -> svgDocument(text.body, background, onSurface)
                else -> injectHtmlThemeStyle(text.body, background, onSurface, isDarkTheme)
            }
            Load(value = document, done = true)
        }
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    val body = load.value
    when {
        !load.done -> ViewerLoading(modifier)
        body == null -> ViewerMessage(
            stringResource(R.string.niro_artifact_web_unreadable, if (isSvg) "SVG" else "HTML"),
            modifier,
        )
        else -> AndroidView(
            modifier = modifier.fillMaxSize().testTag("artifact.web"),
            factory = { context ->
                WebView(context).apply {
                    webViewRef = this
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.allowFileAccessFromFileURLs = false
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.domStorageEnabled = false
                    settings.databaseEnabled = false
                    runCatching { settings.blockNetworkLoads = true }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val scheme = request.url.scheme?.lowercase()
                            return when (scheme) {
                                null, "data", "about", "blob" -> null
                                else -> WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    403,
                                    "Blocked",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            }
                        }
                    }
                }
            },
            update = { view ->
                if (view.tag != body) {
                    view.tag = body
                    view.loadDataWithBaseURL(null, body, "text/html", "utf-8", null)
                }
            },
        )
    }
}

private fun injectHtmlThemeStyle(
    html: String,
    background: String,
    onSurface: String,
    isDark: Boolean,
): String {
    val schemeName = if (isDark) "dark" else "light"
    val styleTag = "<style>:root{color-scheme:$schemeName;}html,body{background-color:$background;color:$onSurface;font-family:sans-serif;line-height:1.5;}</style>"
    val headClose = Regex("</head>", RegexOption.IGNORE_CASE)
    val match = headClose.find(html)
    return if (match != null) {
        html.substring(0, match.range.first) + styleTag + match.value + html.substring(match.range.last + 1)
    } else {
        "$styleTag$html"
    }
}

/* ------------------------------------------------ image ----------------------------------------- */

@Composable
private fun ImageArtifactView(
    file: File,
    displayName: String,
    onZoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var attempt by remember(file.path) { mutableIntStateOf(0) }
    val image = when (val load = rememberMediaPreview(file.path, attempt) { decodeMediaPreview(file, maxDimension = 2048) }) {
        MediaPreviewState.Loading -> {
            MediaPreviewNotice(
                stringResource(R.string.niro_viewer_image_loading),
                modifier.testTag("artifact.image.loading"),
                loading = true,
            )
            return
        }
        is MediaPreviewState.Error -> {
            MediaPreviewNotice(
                stringResource(load.message),
                modifier.testTag("artifact.image.error"),
                onRetry = { attempt++ },
            )
            return
        }
        is MediaPreviewState.Ready -> load.value
    }
    val zoomLabel = stringResource(R.string.niro_artifact_image_zoom)
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .clickable(onClickLabel = zoomLabel, onClick = onZoom),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = image,
                contentDescription = displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        NiroIconButton(
            icon = Icons.Filled.ZoomOutMap,
            contentDescription = zoomLabel,
            onClick = onZoom,
            container = true,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(NiroSpacing.md)
                .testTag("artifact.image.zoom"),
        )
    }
}

/* ------------------------------------------------ text ------------------------------------------ */

@Composable
private fun TextArtifactView(
    artifact: Artifact,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val load by produceState<Load<ArtifactText>>(initialValue = Load(), artifact.path, artifact.content) {
        value = withContext(Dispatchers.IO) {
            Load(value = readArtifactText(artifact.content), done = true)
        }
    }
    val content = load.value
    when {
        !load.done -> ViewerLoading(modifier)
        content == null -> ViewerMessage(stringResource(R.string.niro_artifact_binary_or_missing), modifier)
        else -> Column(modifier = modifier.fillMaxSize().testTag("artifact.text")) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (content.truncated) {
                    Text(
                        text = stringResource(R.string.niro_artifact_first_mb),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                NiroTextButton(
                    text = stringResource(R.string.niro_common_copy),
                    onClick = { onCopyText(content.body) },
                    leadingIcon = Icons.Filled.ContentCopy,
                )
            }
            SelectionContainer(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Text(
                    text = content.body,
                    style = NiroTypography.code,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm),
                )
            }
        }
    }
}

/* ----------------------------------------------- shared ----------------------------------------- */

/** A state read that can tell "still loading" from "loaded nothing". */
private data class Load<T>(val value: T? = null, val done: Boolean = false)

@Composable
private fun ViewerLoading(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        NiroLoading(label = stringResource(R.string.niro_viewer_image_loading))
    }
}

@Composable
private fun ViewerMessage(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            modifier = Modifier.padding(NiroSpacing.xxl),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NiroSpacing.illustrationGlyph),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * `#RRGGBB` for CSS. The alpha channel is dropped on purpose: a document background is opaque, and a
 * translucent theme surface behind an SVG would let the WebView's own white through.
 */
private fun Color.toCssHex(): String = "#%08X".format(toArgb()).takeLast(6)
