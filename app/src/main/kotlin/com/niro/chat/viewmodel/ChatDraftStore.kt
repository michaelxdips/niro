package com.niro.chat.viewmodel

import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.StagedAttachment
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Key used when composing a message before a conversation row has been created. */
internal const val NEW_CHAT_DRAFT_KEY: String = "__new_chat__"

/**
 * Single authoritative draft snapshot for one conversation (or an unsent new-chat slot),
 * hoisted above adaptive layout branches so window-class changes keep text and attachment chips
 * synchronized across 360dp, 660dp, and 1280dp.
 *
 * [revision] increments on every draft edit or attachment change so late submission acknowledgments
 * can only clear the exact revision that was sent.
 */
data class ConversationDraftState(
    val text: String = "",
    val staged: List<StagedAttachment> = emptyList(),
    val promptAdditions: List<StagedAttachment> = emptyList(),
    val clearToken: Long? = null,
    val revision: Long = 0L,
)

internal class ChatDraftStore {

    private val slotSeq = AtomicLong(0L)
    private val ownershipLock = Any()
    private val migratedOwners = mutableMapOf<String, String>()
    private val deletedOwners = mutableSetOf<String>()

    private val _drafts = MutableStateFlow<Map<String, ConversationDraftState>>(emptyMap())
    val drafts: StateFlow<Map<String, ConversationDraftState>> = _drafts.asStateFlow()

    fun newDraftSlotKey(): String = "$NEW_CHAT_DRAFT_KEY:${slotSeq.incrementAndGet()}"

    fun keyFor(conversationId: String?): String = conversationId ?: NEW_CHAT_DRAFT_KEY

    /**
     * Resolves an owner captured at intake start (such as a new-chat slot or conversation ID) to its
     * current live owner key, following migrations and returning `null` if the owner was deleted.
     */
    fun resolveOwner(ownerKey: String?): String? {
        val start = ownerKey ?: return null
        synchronized(ownershipLock) {
            var current: String = start
            val visited = mutableSetOf<String>()
            while (current !in deletedOwners) {
                val next = migratedOwners[current] ?: return current
                if (!visited.add(current)) return null
                current = next
            }
            return null
        }
    }

    fun draftFor(conversationId: String?): ConversationDraftState =
        _drafts.value[keyFor(conversationId)] ?: ConversationDraftState()

    fun updateText(conversationId: String?, text: String) {
        val key = keyFor(conversationId)
        synchronized(ownershipLock) {
            if (key in deletedOwners) return
            _drafts.update { current ->
                val previous = current[key] ?: ConversationDraftState()
                if (previous.text == text) current
                else current + (key to previous.copy(text = text, revision = previous.revision + 1))
            }
        }
    }

    fun addStaged(conversationId: String?, incoming: List<StagedAttachment>) {
        if (incoming.isEmpty()) return
        val key = keyFor(conversationId)
        synchronized(ownershipLock) {
            if (key in deletedOwners) return
            _drafts.update { current ->
                val previous = current[key] ?: ConversationDraftState()
                val merged = (previous.staged + incoming).distinctBy { it.kind to it.token }
                val newlyAddedDocs = merged.filter {
                    it.kind == AttachmentKind.DOCUMENT && it !in previous.staged
                }
                if (merged == previous.staged && newlyAddedDocs.isEmpty()) return@update current
                val next = previous.copy(
                    staged = merged,
                    promptAdditions = previous.promptAdditions + newlyAddedDocs,
                    revision = previous.revision + 1,
                )
                current + (key to next)
            }
        }
    }

    /** Atomically appends document prompt lines onto [conversationId]'s draft and consumes them. */
    fun applyPromptAdditions(
        conversationId: String?,
        append: (String, List<StagedAttachment>) -> String,
    ) {
        val key = resolveOwner(keyFor(conversationId)) ?: return
        synchronized(ownershipLock) {
            if (key in deletedOwners) return
            _drafts.update { current ->
                val previous = current[key] ?: return@update current
                if (previous.promptAdditions.isEmpty()) return@update current
                val nextText = append(previous.text, previous.promptAdditions)
                val nextRevision = if (nextText == previous.text) previous.revision else previous.revision + 1
                current + (
                    key to previous.copy(
                        text = nextText,
                        promptAdditions = emptyList(),
                        revision = nextRevision,
                    )
                )
            }
        }
    }

    fun consumePromptAdditions(conversationId: String?) {
        val key = keyFor(conversationId)
        _drafts.update { current ->
            val previous = current[key] ?: return@update current
            if (previous.promptAdditions.isEmpty()) current
            else current + (key to previous.copy(promptAdditions = emptyList()))
        }
    }

    fun removeStaged(conversationId: String?, attachment: StagedAttachment) {
        val key = keyFor(conversationId)
        _drafts.update { current ->
            val previous = current[key] ?: return@update current
            val nextStaged = previous.staged - attachment
            if (nextStaged == previous.staged && attachment !in previous.promptAdditions) return@update current
            val nextAdditions = previous.promptAdditions - attachment
            current + (
                key to previous.copy(
                    staged = nextStaged,
                    promptAdditions = nextAdditions,
                    revision = previous.revision + 1,
                )
            )
        }
    }

    fun migrateDraft(fromKey: String, newConversationId: String) {
        if (fromKey == newConversationId) return
        synchronized(ownershipLock) {
            migratedOwners[fromKey] = newConversationId
            deletedOwners.remove(newConversationId)
            _drafts.update { current ->
                val pendingNew = current[fromKey] ?: return@update current
                val withoutNew = current - fromKey
                val target = current[newConversationId]
                if (target == null || (target.text.isEmpty() && target.staged.isEmpty())) {
                    withoutNew + (newConversationId to pendingNew)
                } else {
                    withoutNew
                }
            }
        }
    }

    fun migrateNewChatDraft(newConversationId: String) {
        migrateDraft(NEW_CHAT_DRAFT_KEY, newConversationId)
    }

    /**
     * Clears [conversationId]'s draft once for [token], only when the draft is still at
     * [expectedRevision] (if supplied). Returns `true` when the draft was actually cleared.
     */
    fun acknowledge(
        conversationId: String?,
        token: Long,
        expectedRevision: Long? = null,
    ): Boolean {
        val key = keyFor(conversationId)
        var cleared = false
        _drafts.update { current ->
            val previous = current[key] ?: ConversationDraftState()
            if (previous.clearToken == token) return@update current
            if (expectedRevision != null && previous.revision != expectedRevision) {
                return@update current
            }
            cleared = true
            current + (
                key to ConversationDraftState(
                    clearToken = token,
                    revision = previous.revision + 1,
                )
            )
        }
        return cleared
    }

    /** Marks [conversationId] deleted and returns any dropped draft so staged files can be cleaned up. */
    fun markDeleted(conversationId: String): ConversationDraftState? {
        var removed: ConversationDraftState? = null
        synchronized(ownershipLock) {
            deletedOwners += conversationId
            _drafts.update { current ->
                removed = current[conversationId]
                current - conversationId
            }
        }
        return removed
    }

    fun forget(conversationId: String) {
        markDeleted(conversationId)
    }

    fun referencedStoredNames(): Set<String> =
        _drafts.value.values.flatMap { it.staged }.mapNotNull { it.storedName }.toSet()

    fun referencedSandboxPaths(): Set<String> =
        _drafts.value.values.flatMap { it.staged }.mapNotNull { it.sandboxPath }.toSet()
}
