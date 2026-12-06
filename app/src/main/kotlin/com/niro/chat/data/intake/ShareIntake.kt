package com.niro.chat.data.intake

/**
 * The primitive parts of an intent, extracted so the routing rule can live without Android.
 *
 * Uris stay as strings: the parser never opens them, the dispatcher forwards them to the existing
 * attachment staging path while the activity still holds the grant.
 */
data class IncomingIntent(
    val action: String?,
    val mimeType: String?,
    val streamUris: List<String> = emptyList(),
    val text: String? = null,
    val processText: String? = null,
    val processTextReadOnly: Boolean = false,
)

sealed interface IntakePlan {
    /** Put text in the composer. [replaceSelection] is true for editable ACTION_PROCESS_TEXT. */
    data class Text(val text: String, val replaceSelection: Boolean = false) : IntakePlan

    /** Stage files through the attachment pipeline, optionally with accompanying text. */
    data class Attachments(
        val uris: List<String>,
        val text: String? = null,
        val droppedCount: Int = 0,
    ) : IntakePlan

    /** Nothing to do. [notifyUser] is false for non-share intents such as the launcher. */
    data class Ignored(val reason: String, val notifyUser: Boolean = false) : IntakePlan
}

/**
 * Routes ACTION_SEND, ACTION_SEND_MULTIPLE and ACTION_PROCESS_TEXT into the composer.
 *
 * Kept pure so every branch, including "share with no content" and "more files than the ceiling", is
 * tested without an Activity. The plan is a description; the dispatcher performs it.
 */
object ShareIntake {

    const val ACTION_SEND: String = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE: String = "android.intent.action.SEND_MULTIPLE"
    const val ACTION_PROCESS_TEXT: String = "android.intent.action.PROCESS_TEXT"
    const val ACTION_MAIN: String = "android.intent.action.MAIN"

    /** Every share becomes at most this many chips; the rest are reported, never silently lost. */
    const val MAX_ATTACHMENTS: Int = 10

    fun plan(intent: IncomingIntent): IntakePlan = when (intent.action) {
        ACTION_PROCESS_TEXT -> planProcessText(intent)
        ACTION_SEND -> planSend(intent)
        ACTION_SEND_MULTIPLE -> planSendMultiple(intent)
        ACTION_MAIN, null -> IntakePlan.Ignored("not a share intent")
        else -> IntakePlan.Ignored("unsupported action: ${intent.action}", notifyUser = true)
    }

    private fun planProcessText(intent: IncomingIntent): IntakePlan {
        val text = intent.processText.orEmpty()
        if (text.isBlank()) return IntakePlan.Ignored("the selected text was empty", notifyUser = true)
        return IntakePlan.Text(text, replaceSelection = !intent.processTextReadOnly)
    }

    private fun planSend(intent: IncomingIntent): IntakePlan {
        val text = intent.text?.takeIf { it.isNotBlank() }
        val uris = intent.streamUris.filter { it.isNotBlank() }.distinct()
        if (uris.isEmpty()) {
            return if (text == null) {
                IntakePlan.Ignored("the shared item had no text or file", notifyUser = true)
            } else {
                IntakePlan.Text(text)
            }
        }
        return attachments(uris, text)
    }

    private fun planSendMultiple(intent: IncomingIntent): IntakePlan {
        val text = intent.text?.takeIf { it.isNotBlank() }
        val uris = intent.streamUris.filter { it.isNotBlank() }.distinct()
        if (uris.isEmpty()) {
            return IntakePlan.Ignored("the share contained no files", notifyUser = true)
        }
        return attachments(uris, text)
    }

    private fun attachments(uris: List<String>, text: String?): IntakePlan.Attachments =
        IntakePlan.Attachments(
            uris = uris.take(MAX_ATTACHMENTS),
            text = text,
            droppedCount = (uris.size - MAX_ATTACHMENTS).coerceAtLeast(0),
        )
}
