package com.niro.chat.data.intake

import android.content.Intent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What one consumed share carries into the composer.
 *
 * [replaceDraft] is true only for an editable `ACTION_PROCESS_TEXT`: replacing the selection is what
 * the sending app asked for. A plain share appends, so a draft the user already typed survives.
 */
@Serializable
data class PendingShareState(
    val text: String? = null,
    val uris: List<String> = emptyList(),
    val notices: List<String> = emptyList(),
    val replaceDraft: Boolean = false,
) {
    val isEmpty: Boolean get() = text.isNullOrBlank() && uris.isEmpty() && notices.isEmpty()
}

@Serializable
private data class PendingShareDocument(
    val state: PendingShareState? = null,
    val handled: String? = null,
)

/**
 * The one landing pad for `ACTION_SEND`, `ACTION_SEND_MULTIPLE` and `ACTION_PROCESS_TEXT`.
 *
 * Three rules, all enforced here rather than in an Activity:
 * - **exactly once** - [take] empties the holder, so two collectors cannot stage the same files;
 * - **replay-proof** - the fingerprint of the intent that was handled is remembered, so an Activity
 *   recreation that replays its original intent (`singleTop` + `onNewIntent`) cannot duplicate text;
 * - **rotation-safe** - [encode]/[restore] round-trip both the unconsumed state and the handled
 *   fingerprint through `onSaveInstanceState`, so process death mid-share does not double-stage.
 *
 * The holder never opens a URI. Files are forwarded as strings to the caller, which stages them while
 * the grant from the sending app is still alive.
 */
class PendingShare {

    private var pending: PendingShareState? = null
    private var handledFingerprint: String? = null

    val hasPending: Boolean get() = pending != null

    fun peek(): PendingShareState? = pending

    /** True when something new was queued. A replayed or empty intent queues nothing. */
    fun offer(incoming: IncomingIntent): Boolean {
        val fingerprint = fingerprintOf(incoming)
        if (fingerprint == handledFingerprint) return false
        val state = when (val plan = ShareIntake.plan(incoming)) {
            is IntakePlan.Text -> PendingShareState(text = plan.text, replaceDraft = plan.replaceSelection)
            is IntakePlan.Attachments -> PendingShareState(
                text = plan.text,
                uris = plan.uris,
                notices = if (plan.droppedCount > 0) {
                    listOf("${plan.droppedCount} files were not added (limit ${ShareIntake.MAX_ATTACHMENTS})")
                } else {
                    emptyList()
                },
            )
            is IntakePlan.Ignored -> {
                if (!plan.notifyUser) return false
                // A refusal is still something to say; it lands in the composer's error slot.
                PendingShareState(notices = listOf(plan.reason))
            }
        }
        if (state.isEmpty) return false
        pending = state
        handledFingerprint = fingerprint
        return true
    }

    /** Android edge: only primitives leave the intent. */
    fun offer(intent: Intent): Boolean = offer(intent.toIncomingIntent())

    /** Consumes the queued share. A second call returns null and stages nothing. */
    fun take(): PendingShareState? {
        val next = pending
        pending = null
        return next
    }

    fun clear() {
        pending = null
    }

    fun encode(): String =
        json.encodeToString(PendingShareDocument.serializer(), PendingShareDocument(pending, handledFingerprint))

    fun restore(encoded: String?) {
        if (encoded.isNullOrBlank()) return
        val document = runCatching {
            json.decodeFromString(PendingShareDocument.serializer(), encoded)
        }.getOrNull() ?: return
        pending = document.state
        handledFingerprint = document.handled
    }

    private fun fingerprintOf(incoming: IncomingIntent): String = buildString {
        append(incoming.action.orEmpty()).append('|')
        append(incoming.mimeType.orEmpty()).append('|')
        append(incoming.text.orEmpty()).append('|')
        append(incoming.processText.orEmpty()).append('|')
        append(incoming.processTextReadOnly).append('|')
        append(incoming.streamUris.joinToString(","))
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
