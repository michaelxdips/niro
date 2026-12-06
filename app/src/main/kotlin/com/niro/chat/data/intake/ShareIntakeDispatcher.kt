package com.niro.chat.data.intake

import android.content.Intent
import android.net.Uri

/**
 * Android edge of [ShareIntake].
 *
 * Extracts only primitives from the intent: ACTION_SEND/TEXT/EXTRA_STREAM/EXTRA_PROCESS_TEXT and the
 * clip data some producers use instead of EXTRA_STREAM. HTML text is deliberately not read, so markup
 * cannot enter the draft as raw HTML.
 */
@Suppress("DEPRECATION")
fun Intent.toIncomingIntent(): IncomingIntent {
    val streams = when (action) {
        ShareIntake.ACTION_SEND -> singleStream(this)
        ShareIntake.ACTION_SEND_MULTIPLE -> multipleStreams(this)
        else -> emptyList()
    }
    return IncomingIntent(
        action = action,
        mimeType = type,
        streamUris = streams,
        text = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        processText = getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString(),
        processTextReadOnly = getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false),
    )
}

private fun singleStream(intent: Intent): List<String> {
    val extra = (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.toString()
    if (!extra.isNullOrBlank()) return listOf(extra)
    return clipUris(intent)
}

private fun multipleStreams(intent: Intent): List<String> {
    val extras = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        ?.mapNotNull { it?.toString() }
        ?.filter { it.isNotBlank() }
        .orEmpty()
    return extras.ifEmpty { clipUris(intent) }
}

private fun clipUris(intent: Intent): List<String> =
    intent.clipData?.let { clip ->
        (0 until clip.itemCount).mapNotNull { index -> clip.getItemAt(index).uri?.toString() }
    }.orEmpty()

/**
 * Performs an [IntakePlan] against callbacks the composer already exposes.
 *
 * The host calls [handle] from `onCreate` and `onNewIntent`, before the URI grant expires: [onAttach]
 * is expected to be `ComposerAttachments.addUri`, which reads and stages the bytes immediately.
 * Nothing here opens a stream or copies a file itself, so there is exactly one staging path.
 */
class ShareIntakeDispatcher(
    private val onText: (String) -> Unit,
    private val onReplaceSelection: (String) -> Unit,
    private val onAttach: (Uri) -> Unit,
    private val onRefused: (String) -> Unit,
) {

    fun handle(intent: Intent): IntakePlan {
        val plan = ShareIntake.plan(intent.toIncomingIntent())
        when (plan) {
            is IntakePlan.Text -> {
                if (plan.replaceSelection) onReplaceSelection(plan.text) else onText(plan.text)
            }
            is IntakePlan.Attachments -> {
                plan.text?.let(onText)
                plan.uris.forEach { uri ->
                    val parsed = runCatching { Uri.parse(uri) }.getOrNull()
                    if (parsed == null || parsed.scheme.isNullOrBlank()) {
                        onRefused("One shared file could not be opened")
                    } else {
                        onAttach(parsed)
                    }
                }
                if (plan.droppedCount > 0) {
                    onRefused("${plan.droppedCount} files were not added (limit ${ShareIntake.MAX_ATTACHMENTS})")
                }
            }
            is IntakePlan.Ignored -> if (plan.notifyUser) onRefused(plan.reason)
        }
        return plan
    }
}
