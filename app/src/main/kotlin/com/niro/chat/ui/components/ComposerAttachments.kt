package com.niro.chat.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.AttachmentStager
import com.niro.chat.data.attachment.AttachmentStore
import com.niro.chat.data.attachment.AttachmentTypes
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.chat.data.media.MediaIntake
import com.niro.chat.data.media.MediaIntakeRoute
import com.niro.chat.data.media.PreparedMedia
import com.niro.chat.data.media.stagePreparedMedia
import com.niro.core.contracts.PendingAttachment
import com.niro.tool.builtin.Sandbox
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A PDF or a video waiting for the user to choose pages or frames. [file] is a private cache copy. */
class PendingMediaPick(
    val file: File,
    val route: MediaIntakeRoute,
    val displayName: String,
    val ownerKey: String? = null,
)

/** Metadata and byte opener returned by a document/photo URI source before staging completes. */
internal data class OpenedAttachmentUri(
    val displayName: String?,
    val mimeType: String?,
    val openStream: () -> InputStream?,
)

/** Abstraction over [android.content.ContentResolver] so SAF timing & revocation can be tested deterministically. */
internal fun interface AttachmentUriOpener {
    fun open(uri: Uri): OpenedAttachmentUri
}

internal object AttachmentUriOpenerOverride {
    @Volatile
    var factory: ((Context) -> AttachmentUriOpener)? = null
}

private class ContentResolverAttachmentUriOpener(
    private val context: Context,
) : AttachmentUriOpener {
    override fun open(uri: Uri): OpenedAttachmentUri {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return OpenedAttachmentUri(
            displayName = name,
            mimeType = mime,
            openStream = { context.contentResolver.openInputStream(uri) },
        )
    }
}

/**
 * Composer-owned attachment state: picked bytes are validated, stored, and (documents) staged into
 * the tool sandbox before they ever reach the send path.
 *
 * Only the app's own cache and files directories are touched, so no storage permission is required.
 * A PDF or a video never reaches the stager as-is: the bytes are copied into the app cache and
 * [pendingPick] asks the host to run the page picker or the frame slicer first, because a text or
 * vision model can read pages and stills but not a document or a video container.
 */
class ComposerAttachments internal constructor(
    private val scope: CoroutineScope,
    private val stager: AttachmentStager,
    private val attachmentsDir: File,
    private val cacheDir: File,
    private val uriOpener: AttachmentUriOpener = AttachmentUriOpener { error("no URI opener installed") },
    private val cameraUriFactory: ((File) -> Uri)? = null,
) {
    internal constructor(
        context: Context,
        scope: CoroutineScope,
        stager: AttachmentStager,
        uriOpener: AttachmentUriOpener =
            AttachmentUriOpenerOverride.factory?.invoke(context) ?: ContentResolverAttachmentUriOpener(context),
    ) : this(
        scope = scope,
        stager = stager,
        attachmentsDir = File(context.filesDir, "attachments"),
        cacheDir = context.cacheDir,
        uriOpener = uriOpener,
        cameraUriFactory = { file ->
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        },
    )

    private var draft by mutableStateOf(ComposerAttachmentDraft())
    val staged get() = draft.staged
    val promptAdditions get() = draft.promptAdditions
    fun consumePromptAdditions() { draft = draft.consumePromptAdditions() }
    fun acknowledge(token: Long?) {
        val updated = draft.acknowledge(token)
        if (updated !== draft) error = null
        draft = updated
    }

    var error by mutableStateOf<String?>(null)
        private set

    var errorsByOwner by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private val activeReads = AtomicInteger(0)
    var busy by mutableStateOf(false)
        private set

    /** Non-null while a PDF or video picker must run before anything can be staged. */
    val pendingPick get() = draft.pendingPick

    fun pendingPickFor(ownerKey: String?): PendingMediaPick? =
        draft.pendingPick?.takeIf { ownerKey == null || it.ownerKey == null || it.ownerKey == ownerKey }

    fun errorFor(ownerKey: String?): String? =
        if (ownerKey == null) error else errorsByOwner[ownerKey]

    private var onStagedExternal: ((List<StagedAttachment>) -> Unit)? = null
    private var onStagedForOwner: ((ownerKey: String?, List<StagedAttachment>) -> Unit)? = null
    private var ownerHandlerToken: Any? = null

    private val pickerOwnerLock = Any()
    private var pendingPickerOwnerKey: String? = null
    private var cameraOwnerKey: String? = null

    fun beginPickerFor(ownerKey: String?) {
        synchronized(pickerOwnerLock) {
            pendingPickerOwnerKey = ownerKey
        }
    }

    fun consumePendingPickerOwner(): String? = synchronized(pickerOwnerLock) {
        pendingPickerOwnerKey.also { pendingPickerOwnerKey = null }
    }

    fun setStagedHandler(handler: ((List<StagedAttachment>) -> Unit)?) {
        onStagedExternal = handler
    }

    fun setOwnerStagedHandler(handler: ((ownerKey: String?, List<StagedAttachment>) -> Unit)?) {
        setOwnerStagedHandler(handler, handler)
    }

    fun setOwnerStagedHandler(handler: ((ownerKey: String?, List<StagedAttachment>) -> Unit)?, token: Any?) {
        onStagedForOwner = handler
        ownerHandlerToken = token
    }

    internal fun clearOwnerStagedHandlerIfToken(token: Any) {
        if (ownerHandlerToken === token) {
            onStagedForOwner = null
            ownerHandlerToken = null
        }
    }

    /** A content-URI picked from any document or photo provider for [ownerKey]. */
    fun addUri(uri: Uri, ownerKey: String? = null) {
        addOpenedSource(ownerKey) { uriOpener.open(uri) }
    }

    /** Several shared files at once; one refusal does not stop the others. */
    fun addUris(uris: List<Uri>, ownerKey: String? = null) {
        uris.forEach { addUri(it, ownerKey) }
    }

    /** Runs a blocking SAF/provider read on I/O and delivers staged output strictly to [ownerKey]. */
    internal fun addOpenedSource(
        ownerKey: String? = null,
        sourceReader: () -> OpenedAttachmentUri,
    ) {
        scope.launch {
            activeReads.incrementAndGet()
            busy = true
            clearErrorFor(ownerKey)
            val intake = withContext(Dispatchers.IO) { runCatching { intakeSource(ownerKey, sourceReader) } }
            intake.onSuccess { result ->
                when (result) {
                    is Intake.Staged -> addStagedForOwner(ownerKey, listOf(result.attachment))
                    is Intake.Pick -> draft = draft.enqueue(
                        PendingMediaPick(result.file, result.route, result.displayName, ownerKey),
                    )
                }
            }.onFailure { failure ->
                reportFor(ownerKey, AttachmentMessages.humanize(failure.message))
            }
            busy = activeReads.decrementAndGet() > 0
        }
    }

    /**
     * Pages rendered by [com.niro.chat.ui.media.PdfPageRangePicker] or frames sliced by
     * [com.niro.chat.ui.media.VideoFrameSlicerPicker]. Same stager, same store, same chips.
     */
    fun addPrepared(prepared: List<PreparedMedia>, ownerKey: String? = null) {
        if (prepared.isEmpty()) return
        scope.launch {
            activeReads.incrementAndGet()
            busy = true
            clearErrorFor(ownerKey)
            val result = withContext(Dispatchers.IO) { stagePreparedMedia(stager, prepared) }
            if (result.staged.isNotEmpty()) {
                addStagedForOwner(ownerKey, result.staged)
            }
            result.failure?.let { failure -> reportFor(ownerKey, AttachmentMessages.humanize(failure)) }
            busy = activeReads.decrementAndGet() > 0
        }
    }

    /** Drops the cached copy a picker was reading. Safe to call twice; the picker does. */
    fun dismissPick(pick: PendingMediaPick) {
        val updated = draft.dismiss(pick)
        if (updated === draft) return
        draft = updated
        pick.file.delete()
    }

    /** Removes queued picks belonging to a deleted conversation and deletes their temp copies. */
    fun dismissPicksForOwner(deletedConversationId: String, resolvesTo: (String?) -> String?) {
        val dropped = mutableListOf<PendingMediaPick>()
        val kept = draft.picks.filter { pick ->
            val owner = pick.ownerKey
            val shouldDrop = owner == deletedConversationId || resolvesTo(owner) == null
            if (shouldDrop) dropped += pick
            !shouldDrop
        }
        if (dropped.isNotEmpty()) {
            draft = draft.copy(picks = kept)
            dropped.forEach { it.file.delete() }
        }
        errorsByOwner = errorsByOwner - deletedConversationId
    }

    /** The stored file behind an image chip, for the fullscreen viewer. Null for documents. */
    fun fileFor(attachment: StagedAttachment): File? {
        if (attachment.kind != AttachmentKind.IMAGE) return null
        val name = attachment.storedName ?: return null
        val file = File(attachmentsDir, name)
        return file.takeIf { it.isFile }
    }

    /** Uri handed to the camera app; the view tree keeps [ownerKey] until [onCameraResult]. */
    fun newCameraUri(ownerKey: String? = null): Uri {
        val factory = cameraUriFactory ?: error("camera URI factory is unavailable")
        val directory = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(directory, "capture-${System.currentTimeMillis()}.jpg")
        cameraFile = file
        cameraOwnerKey = ownerKey
        return factory(file)
    }

    fun onCameraResult(success: Boolean) {
        val file = cameraFile
        val capturedOwner = cameraOwnerKey
        cameraFile = null
        cameraOwnerKey = null
        if (!success || file == null || !file.isFile) {
            file?.delete()
            return
        }
        scope.launch {
            activeReads.incrementAndGet()
            busy = true
            clearErrorFor(capturedOwner)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = file.readBytes()
                    file.delete()
                    stager.stage(bytes, file.name, "image/jpeg").getOrThrow()
                }
            }
            result.onSuccess { attachment -> addStagedForOwner(capturedOwner, listOf(attachment)) }
                .onFailure { failure -> reportFor(capturedOwner, AttachmentMessages.humanize(failure.message)) }
            busy = activeReads.decrementAndGet() > 0
        }
    }

    fun remove(attachment: StagedAttachment) {
        draft = draft.copy(staged = staged - attachment, promptAdditions = draft.promptAdditions - attachment)
    }

    fun clear() {
        draft.picks.forEach { it.file.delete() }
        cameraFile?.delete()
        cameraFile = null
        cameraOwnerKey = null
        draft = ComposerAttachmentDraft()
        error = null
        errorsByOwner = emptyMap()
    }

    fun dismissError() {
        error = null
        errorsByOwner = emptyMap()
    }

    fun dismissErrorFor(ownerKey: String?) {
        if (ownerKey == null) {
            error = null
        } else {
            errorsByOwner = errorsByOwner - ownerKey
        }
    }

    private fun clearErrorFor(ownerKey: String?) {
        if (ownerKey == null) {
            error = null
        } else {
            errorsByOwner = errorsByOwner - ownerKey
        }
    }

    /** Surfaces a picker-level refusal (a denied permission, an unreadable provider). */
    fun report(message: String) {
        error = message
    }

    fun reportFor(ownerKey: String?, message: String) {
        if (ownerKey == null) {
            error = message
        } else {
            errorsByOwner = errorsByOwner + (ownerKey to message)
        }
    }

    /** Wire-ready images for this turn; documents stay on the sandbox path. The engine mints the id. */
    fun pendingPayload(): Result<List<PendingAttachment>> = stager.pendingPayload(staged)

    private var cameraFile: File? = null

    private fun addStagedForOwner(ownerKey: String?, incoming: List<StagedAttachment>) {
        val ownerHandler = onStagedForOwner
        if (ownerHandler != null) {
            ownerHandler(ownerKey, incoming)
            return
        }
        val external = onStagedExternal
        if (external != null) {
            external(incoming)
        } else {
            draft = draft.addStaged(incoming)
        }
    }

    /** Runs off the main thread: reads the provider, then either stages or asks for a picker. */
    private fun intakeSource(ownerKey: String?, sourceReader: () -> OpenedAttachmentUri): Intake {
        val opened = sourceReader()
        val name = opened.displayName
        val mime = opened.mimeType
        val route = MediaIntake.routeFor(name, mime)
        if (route == MediaIntakeRoute.DIRECT) {
            val bytes = opened.openStream()?.use { it.readBytes() }
                ?: error("the selected file could not be opened")
            return Intake.Staged(stager.stage(bytes, name, mime).getOrThrow())
        }
        val copy = copyToCache(opened, name)
        return Intake.Pick(copy, route, name ?: copy.name, ownerKey)
    }

    /** Pickers take a private [File]; the SAF URI grant is not ours to hand to a dialog. */
    private fun copyToCache(opened: OpenedAttachmentUri, name: String?): File {
        val directory = File(cacheDir, "intake").apply { mkdirs() }
        val target = File(directory, "${System.currentTimeMillis()}-${AttachmentTypes.sanitizeFileName(name)}")
        return try {
            val stream = opened.openStream() ?: error("the selected file could not be opened")
            stream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    private sealed interface Intake {
        class Staged(val attachment: StagedAttachment) : Intake
        class Pick(val file: File, val route: MediaIntakeRoute, val displayName: String, val ownerKey: String?) : Intake
    }
}

private class ComposerAttachmentsViewModel(context: Context) : ViewModel() {
    val attachments = ComposerAttachments(
        context = context,
        scope = viewModelScope,
        stager = AttachmentStager(
            AttachmentStore(File(context.filesDir, "attachments")),
            Sandbox.under(context.filesDir),
        ),
    )

    override fun onCleared() { attachments.clear() }
}

@Composable
fun rememberComposerAttachments(
    owner: ViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current),
): ComposerAttachments {
    val context = LocalContext.current.applicationContext
    return viewModel<ComposerAttachmentsViewModel>(
        viewModelStoreOwner = owner,
        factory = viewModelFactory { initializer { ComposerAttachmentsViewModel(context) } },
    ).attachments
}

/** The picker, camera and sheet wiring the composer renders; kept out of the layout code. */
class ComposerAttachmentActions internal constructor(
    private val attachments: ComposerAttachments,
    private val launchPhotoPicker: () -> Unit,
    private val launchDocumentPicker: () -> Unit,
    private val launchCamera: () -> Unit,
) {
    val state: ComposerAttachments get() = attachments
    fun pickPhoto() = launchPhotoPicker()
    fun pickDocument() = launchDocumentPicker()
    fun capturePhoto() = launchCamera()

    /**
     * Drops every staged chip and the picker error. Chips are never cleared when the send button is
     * pressed: a rejected send must keep them. [ComposerBar] calls this from `draftClearToken`, and a
     * host rendering its own composer must call it from the same signal.
     */
    fun clearAttachments() = attachments.clear()
}

/** Pickers plus the camera permission gate. The camera intent itself needs no runtime grant. */
@Composable
fun rememberComposerAttachmentActions(
    onStaged: ((List<StagedAttachment>) -> Unit)? = null,
    draftOwnerKey: String? = null,
    onStagedForOwner: ((ownerKey: String?, List<StagedAttachment>) -> Unit)? = null,
    attachmentsOwner: ViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current),
): ComposerAttachmentActions {
    val attachments = rememberComposerAttachments(attachmentsOwner)
    val latestOwnerKey by rememberUpdatedState(draftOwnerKey)
    val latestOnStaged by rememberUpdatedState(onStaged)
    val latestOnStagedForOwner by rememberUpdatedState(onStagedForOwner)

    androidx.compose.runtime.DisposableEffect(attachments, onStagedForOwner != null, onStaged != null) {
        val ownerToken = Any()
        if (onStagedForOwner != null) {
            attachments.setOwnerStagedHandler(
                handler = { ownerKey, incoming -> latestOnStagedForOwner?.invoke(ownerKey, incoming) },
                token = ownerToken,
            )
            attachments.setStagedHandler(null)
        } else if (onStaged != null) {
            attachments.setStagedHandler { incoming -> latestOnStaged?.invoke(incoming) }
        }
        onDispose {
            attachments.clearOwnerStagedHandlerIfToken(ownerToken)
        }
    }
    val context = LocalContext.current

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val capturedOwner = attachments.consumePendingPickerOwner()
        uri?.let { attachments.addUri(it, capturedOwner) }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val capturedOwner = attachments.consumePendingPickerOwner()
        uri?.let { attachments.addUri(it, capturedOwner) }
    }
    val camera = rememberLauncherForActivityResult(CaptureToUri()) { success ->
        attachments.onCameraResult(success)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val capturedOwner = attachments.consumePendingPickerOwner()
        if (granted) {
            camera.launch(attachments.newCameraUri(capturedOwner))
        } else {
            attachments.reportFor(capturedOwner, "Camera permission is required to take a photo")
        }
    }

    return remember(attachments) {
        ComposerAttachmentActions(
            attachments = attachments,
            launchPhotoPicker = {
                attachments.beginPickerFor(latestOwnerKey)
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            launchDocumentPicker = {
                // The extra media types are what let a PDF reach the page picker and a video the slicer.
                attachments.beginPickerFor(latestOwnerKey)
                documentPicker.launch(AttachmentTypes.PICKER_MIME_TYPES + MediaIntake.PICKER_EXTRA_MIME_TYPES)
            },
            launchCamera = {
                val ownerAtStart = latestOwnerKey
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (granted) {
                    camera.launch(attachments.newCameraUri(ownerAtStart))
                } else {
                    attachments.beginPickerFor(ownerAtStart)
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
        )
    }
}

/**
 * `TakePicture` without the write grant would hand the camera app a URI it cannot open. The contract
 * builds the intent, so the flags belong on it.
 */
private class CaptureToUri : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
