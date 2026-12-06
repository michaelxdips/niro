package com.niro.chat.ui.components

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.niro.chat.data.intake.PendingShare
import com.niro.chat.data.intake.PendingShareState

/**
 * Process-scoped landing pad between the Activity and the composer.
 *
 * `MainActivity.onCreate` and `onNewIntent` hand their intent to [offer]; the composer observes
 * [pending] and takes it exactly once. It is process scope on purpose: a rotation recreates the
 * Activity but not this object, so a share that arrived while the composer was being built is still
 * there afterwards, and the same intent replayed on the new Activity is recognised as already
 * handled by [PendingShare].
 */
object SharedIntake {

    private val share = PendingShare()

    var pending by mutableStateOf<PendingShareState?>(null)
        private set

    /** True when the intent carried something to show; a launcher intent carries nothing. */
    fun offer(intent: Intent): Boolean {
        if (!share.offer(intent)) return false
        pending = share.peek()
        return true
    }

    fun consume(): PendingShareState? {
        val next = share.take()
        pending = null
        return next
    }

    /** `onSaveInstanceState` / `onCreate` round trip for process death mid-share. */
    fun restore(encoded: String?) {
        share.restore(encoded)
        pending = share.peek()
    }

    fun encode(): String = share.encode()
}

/**
 * Puts shared text in the draft. A share appends on its own line so a sentence the user already typed
 * is never glued to it; an editable `ACTION_PROCESS_TEXT` replaces instead.
 */
fun mergeSharedText(draft: String, text: String, replaceDraft: Boolean): String {
    val shared = text.trim()
    if (shared.isEmpty()) return draft
    return when {
        replaceDraft -> shared
        draft.isBlank() -> shared
        else -> draft.trimEnd() + "\n" + shared
    }
}
