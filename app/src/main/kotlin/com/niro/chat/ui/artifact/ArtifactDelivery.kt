package com.niro.chat.ui.artifact

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.niro.chat.R
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactResolution
import com.niro.chat.data.artifact.ArtifactSandbox
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one FileProvider authority the integrator must declare in AndroidManifest.xml:
 *
 * ```xml
 * <provider
 *     android:name="androidx.core.content.FileProvider"
 *     android:authorities="${context.packageName}.fileprovider"
 *     android:exported="false"
 *     android:grantUriPermissions="true">
 *     <meta-data
 *         android:name="android.support.FILE_PROVIDER_PATHS"
 *         android:resource="@xml/niro_file_paths" />
 * </provider>
 * ```
 *
 * `@xml/niro_file_paths` is `<paths><files-path name="tool-sandbox" path="tool-sandbox/" /></paths>`.
 * Derived from the package name so a renamed applicationId cannot silently disagree with it.
 */
fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

/** The three delivery paths plus clipboard, all already bound to an Activity result launcher. */
class ArtifactActions(
    val save: (Artifact) -> Unit,
    val share: (Artifact) -> Unit,
    val openExternally: (Artifact) -> Unit,
    val copyText: (String) -> Unit,
)

/**
 * Delivery for files inside the tool sandbox.
 *
 * Every action re-validates the artifact through [sandbox] first: the UI holds an [Artifact], but a
 * stale or hand-made one must not be able to hand an arbitrary path to the system picker or
 * FileProvider. Failure is reported as a sentence through [onMessage]; nothing throws into the UI.
 */
@Composable
fun rememberArtifactActions(
    sandbox: ArtifactSandbox,
    onMessage: (String) -> Unit,
): ArtifactActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentMessage by rememberUpdatedState(onMessage)
    var pendingSave by remember { mutableStateOf<Artifact?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val artifact = pendingSave
        pendingSave = null
        val target = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || target == null || artifact == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) { copyToUri(context, artifact, target) }
            currentMessage(
                if (ok) {
                    context.getString(R.string.niro_artifact_saved, artifact.displayName)
                } else {
                    context.getString(R.string.niro_artifact_save_failed, artifact.displayName)
                },
            )
        }
    }

    return ArtifactActions(
        save = { artifact ->
            val file = verifiedFile(sandbox, artifact)
            if (file == null) {
                currentMessage(unavailableMessage(context, artifact))
            } else {
                pendingSave = artifact
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(artifact.mimeType)
                    .putExtra(Intent.EXTRA_TITLE, artifact.displayName)
                runCatching { saveLauncher.launch(intent) }.onFailure {
                    pendingSave = null
                    currentMessage(context.getString(R.string.niro_artifact_no_picker))
                }
            }
        },
        share = { artifact ->
            if (artifact.isInline) {
                currentMessage(unavailableMessage(context, artifact))
            } else {
                val uri = shareableUri(context, sandbox, artifact)
                if (uri == null) {
                    currentMessage(context.getString(R.string.niro_artifact_share_needs_provider))
                } else {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType(artifact.mimeType)
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val title = context.getString(R.string.niro_artifact_share_title, artifact.displayName)
                    if (!startSafely(context, Intent.createChooser(send, title))) {
                        currentMessage(context.getString(R.string.niro_artifact_no_share_app))
                    }
                }
            }
        },
        openExternally = { artifact ->
            if (artifact.isInline) {
                currentMessage(unavailableMessage(context, artifact))
            } else {
                val uri = shareableUri(context, sandbox, artifact)
                if (uri == null) {
                    currentMessage(context.getString(R.string.niro_artifact_open_needs_provider))
                } else {
                    val view = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, artifact.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (!startSafely(context, view)) {
                        currentMessage(context.getString(R.string.niro_artifact_no_open_app, artifact.displayName))
                    }
                }
            }
        },
        copyText = { text -> copyToClipboard(context, text) },
    )
}

/**
 * Re-resolves the artifact in the sandbox and requires the result to be the exact canonical file the
 * projection produced. A symlink swapped in after projection changes the canonical path, so it fails
 * here rather than being shared.
 */
private fun verifiedFile(sandbox: ArtifactSandbox, artifact: Artifact): File? {
    val path = artifact.absolutePath ?: return null
    val resolved = sandbox.file(artifact.path)
    if (resolved !is ArtifactResolution.Allowed) return null
    val canonical = runCatching { resolved.file.canonicalFile }.getOrNull() ?: return null
    val expected = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
    return canonical.takeIf { it == expected && it.isFile }
}

/** Inline blocks have no file at all: saying "no longer in the sandbox" would be a lie. */
private fun unavailableMessage(context: Context, artifact: Artifact): String =
    if (artifact.isInline) {
        context.getString(R.string.niro_artifact_missing_inline, artifact.displayName)
    } else {
        context.getString(R.string.niro_artifact_missing_disk, artifact.displayName)
    }

private fun shareableUri(context: Context, sandbox: ArtifactSandbox, artifact: Artifact): Uri? {
    val file = verifiedFile(sandbox, artifact) ?: return null
    return runCatching {
        FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
    }.getOrNull()
}

private fun copyToUri(context: Context, artifact: Artifact, target: Uri): Boolean = runCatching {
    val source = File(artifact.absolutePath ?: return false)
    val output = context.contentResolver.openOutputStream(target, "w") ?: return false
    output.use { sink ->
        source.inputStream().use { input -> input.copyTo(sink) }
        sink.flush()
    }
    true
}.getOrDefault(false)

private fun startSafely(context: Context, intent: Intent): Boolean {
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Niro artifact", text))
}
