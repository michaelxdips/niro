package com.niro.chat.ui.chat

import com.niro.core.presentation.StreamingOverlay
import com.niro.data.database.MessageEntity

enum class ChatRole { USER, ASSISTANT, TOOL }

/** One readable answer version of a turn: the sibling rows a regeneration produced, oldest first. */
data class ChatAnswerVersion(
    val id: String,
    val text: String,
    val timestampEpochMs: Long? = null,
)

/**
 * One renderable turn of the transcript. Deliberately a plain data class so the mapping from
 * durable rows + streaming overlay to what the list renders can be unit-tested without Compose.
 */
/** Terminal outcome of the run that produced a turn. Absence of this is how a UI lies. */
enum class TurnOutcome { RUNNING, COMPLETE, STOPPED, FAILED }

data class ChatTurn(
    val id: String,
    val role: ChatRole,
    val text: String,
    val reasoning: String? = null,
    val timestampEpochMs: Long? = null,
    val streaming: Boolean = false,
    val canRegenerate: Boolean = false,
    val canDelete: Boolean = false,
    /** A finalized assistant turn with no content at all: the UI must say so rather than show a blank block. */
    val isEmptyAnswer: Boolean = false,
    /**
     * How the run ended. A failed or stopped Run must not be rendered as a finished answer, which is
     * what happens when the transcript only reads `content`.
     */
    val outcome: TurnOutcome = TurnOutcome.COMPLETE,
    /**
     * How many earlier answers for the same user turn exist (regenerations). They stay in the
     * database as history but are not rendered as separate bubbles: one turn has one active answer.
     */
    val olderVersionCount: Int = 0,
    /** The user turn this answer belongs to; version navigation is anchored on it. */
    val parentId: String? = null,
    /**
     * All answer versions of this turn, oldest first, including the active one. Never rendered as
     * separate bubbles, the block renders exactly one answer and navigates between these.
     */
    val answerVersions: List<ChatAnswerVersion> = emptyList(),
    /** Index of the version currently displayed inside [answerVersions]. */
    val activeVersionIndex: Int = 0,
    /** True when this turn starts a new author run (drives the larger inter-message gap). */
    val startsAuthorRun: Boolean = true,
    /** True when this turn is the last of its author run (only then does the bubble cut its corner). */
    val endsAuthorRun: Boolean = true,
    /**
     * Sibling versions of this turn, oldest first. For a user turn these are the rewrites an edit
     * created; a turn that was never rewritten carries the empty list and renders no navigator.
     */
    val branchIds: List<String> = emptyList(),
    /** Index of the rendered row inside [branchIds]. */
    val branchIndex: Int = 0,
) {
    val versionIds: List<String> get() = answerVersions.map { it.id }
    val versionCount: Int get() = answerVersions.size
    /** True when there is more than one answer to navigate between. */
    val hasVersionNavigation: Boolean get() = answerVersions.size > 1 && parentId != null
    val activeVersion: ChatAnswerVersion? get() = answerVersions.getOrNull(activeVersionIndex)
    val branchCount: Int get() = branchIds.size
    /** True when this turn is one of several rewrites and can be stepped through. */
    val hasBranchNavigation: Boolean get() = branchIds.size > 1
}

/**
 * Merge rule: the durable assistant row and the streaming overlay describe the *same* message, so the
 * overlay wins while it is active, it is the live view of that row, not a second message. Keying by
 * message id is why a run in flight never appears twice.
 *
 * `StreamingOverlay.messageId` is the durable assistant message id (see ChatProjection), so the merge
 * is id-based rather than positional and survives a partially written row.
 *
 * Version rule: assistant rows sharing a `parentMessageId` are regeneration siblings. Exactly one is
 * rendered, `versionSelection[parent]` when it names one of the siblings, otherwise the newest, and
 * the full sibling list is exposed on the turn as [ChatTurn.answerVersions] so the UI can offer
 * "‹ 2 / 3 ›" navigation. A live overlay always wins its own group, so a run in flight is never hidden
 * behind an older selected version.
 */
fun buildChatTimeline(
    messages: List<MessageEntity>,
    overlay: StreamingOverlay? = null,
    versionSelection: Map<String, String> = emptyMap(),
    selectedBranchId: String? = null,
): List<ChatTurn> {
    val visible = messages.filter { it.role != "SYSTEM" }
    val consumed = overlay != null && visible.any { it.id == overlay.messageId }

    // Rows without a parent cannot be proven to be siblings, so each stays visible on its own;
    // keying on the parent id, never on text, keeps identical answers to different turns visible.
    val assistantRows = visible.filter { it.role.equals("ASSISTANT", ignoreCase = true) && it.parentMessageId != null }
    val siblingGroups: Map<String, List<MessageEntity>> = assistantRows
        .groupBy { it.parentMessageId!! }
        .mapValues { (_, siblings) -> siblings.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })) }

    /** parent id -> the sibling row that is rendered. */
    val activeByParent: Map<String, MessageEntity> = siblingGroups.mapValues { (parentId, siblings) ->
        val newest = siblings.last()
        val requested = versionSelection[parentId]
        val overlaySibling = overlay?.messageId?.let { id -> siblings.firstOrNull { it.id == id } }
        overlaySibling
            ?: siblings.firstOrNull { it.id == requested }
            ?: newest
    }

    /**
     * Rewritten user questions form a group; ordinary questions do not.
     *
     * A rewrite of the first question keeps its parent null, so the parent alone cannot tell a
     * rewrite from a second, separate question. The branch does: a rewrite lands on its own branch,
     * while two independent questions share one. Root rows therefore form a single sibling group
     * only when they disagree on branch, which is exactly when a rewrite exists. Grouping them
     * unconditionally collapsed a whole conversation into its last exchange.
     */
    val rootUserRows = visible.filter {
        it.role.equals("USER", ignoreCase = true) && it.parentMessageId == null
    }
    val rootUserGroups: Map<String, List<MessageEntity>> =
        if (rootUserRows.map { it.branchId }.distinct().size > 1) {
            mapOf(
                ROOT_PARENT_KEY to rootUserRows.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })),
            )
        } else {
            emptyMap()
        }

    val userGroups: Map<String, List<MessageEntity>> = rootUserGroups + visible
        .filter { it.role.equals("USER", ignoreCase = true) && it.parentMessageId != null }
        .groupBy { it.parentMessageId!! }
        .filterValues { it.size > 1 }
        .mapValues { (_, siblings) -> siblings.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })) }

    val activeUserByGroup: Map<String, MessageEntity> = userGroups.mapValues { (_, siblings) ->
        siblings.firstOrNull { it.branchId == selectedBranchId } ?: siblings.last()
    }

    fun userGroupKey(row: MessageEntity): String? =
        (row.parentMessageId ?: ROOT_PARENT_KEY).takeIf { userGroups.containsKey(it) }

    /**
     * Questions of a branch that is not rendered. Their answers are durable too, and leaving those
     * answers visible would read as replies to the question that replaced them, so the whole subtree
     * below a hidden rewrite is dropped with it.
     */
    val hiddenRoots: Set<String> = userGroups.entries.flatMap { (key, siblings) ->
        val activeId = activeUserByGroup[key]?.id
        siblings.filter { it.id != activeId }.map { it.id }
    }.toSet()
    val byId: Map<String, MessageEntity> = visible.associateBy { it.id }

    fun underHiddenRewrite(row: MessageEntity): Boolean {
        var cursor = row.parentMessageId
        val seen = HashSet<String>()
        while (cursor != null && seen.add(cursor)) {
            if (cursor in hiddenRoots) return true
            cursor = byId[cursor]?.parentMessageId
        }
        return false
    }

    val turns = visible
        .filterNot { message ->
            message.role.equals("ASSISTANT", ignoreCase = true) &&
                message.parentMessageId != null &&
                activeByParent[message.parentMessageId]?.id != message.id
        }
        .filterNot { message ->
            val key = userGroupKey(message) ?: return@filterNot false
            activeUserByGroup[key]?.id != message.id
        }
        .filterNot(::underHiddenRewrite)
        .map { message ->
        val isOverlay = overlay != null && message.id == overlay.messageId
        val role = message.role.toChatRole()
        val text = if (isOverlay) overlay!!.text else message.content
        val reasoning = if (isOverlay) overlay!!.thinking ?: message.reasoning else message.reasoning
        val streaming = isOverlay
        val siblings = message.parentMessageId?.let { siblingGroups[it] }.orEmpty()
        val versions = siblings.map { sibling ->
            ChatAnswerVersion(
                id = sibling.id,
                text = if (overlay != null && sibling.id == overlay.messageId) overlay.text else sibling.content,
                timestampEpochMs = sibling.createdAtEpochMs.takeIf { it > 0 },
            )
        }
        val branchSiblings = userGroupKey(message)?.let(userGroups::get).orEmpty()
        ChatTurn(
            id = message.id,
            role = role,
            text = text,
            reasoning = reasoning?.takeIf { it.isNotBlank() },
            timestampEpochMs = message.createdAtEpochMs.takeIf { it > 0 },
            streaming = streaming,
            canRegenerate = role == ChatRole.ASSISTANT && !streaming,
            canDelete = !streaming,
            outcome = when {
                streaming -> TurnOutcome.RUNNING
                message.status == com.niro.data.database.MessageStatus.FAILED -> TurnOutcome.FAILED
                // A cancelled row, or one left unfinished by a process death, cannot claim to be finished.
                message.status == com.niro.data.database.MessageStatus.CANCELLED ||
                    message.status == com.niro.data.database.MessageStatus.STREAMING -> TurnOutcome.STOPPED
                else -> TurnOutcome.COMPLETE
            },
            isEmptyAnswer = role == ChatRole.ASSISTANT && !streaming &&
                message.finalizedAtEpochMs != null && text.isBlank() && reasoning == null,
            olderVersionCount = if (role == ChatRole.ASSISTANT) (siblings.size - 1).coerceAtLeast(0) else 0,
            parentId = message.parentMessageId,
            answerVersions = if (role == ChatRole.ASSISTANT) versions else emptyList(),
            activeVersionIndex = versions.indexOfFirst { it.id == message.id }.coerceAtLeast(0),
            branchIds = if (role == ChatRole.USER) branchSiblings.map { it.id } else emptyList(),
            branchIndex = if (role == ChatRole.USER) {
                branchSiblings.indexOfFirst { it.id == message.id }.coerceAtLeast(0)
            } else {
                0
            },
        )
    }.toMutableList()

    if (overlay != null && !consumed) {
        turns += ChatTurn(
            id = overlay.messageId.ifBlank { "overlay:${overlay.runId}" },
            role = ChatRole.ASSISTANT,
            text = overlay.text,
            reasoning = overlay.thinking?.takeIf { it.isNotBlank() },
            timestampEpochMs = null,
            streaming = true,
        )
    }

    return turns.mapIndexed { index, turn ->
        turn.copy(
            startsAuthorRun = index == 0 || turns[index - 1].role != turn.role,
            endsAuthorRun = index == turns.lastIndex || turns[index + 1].role != turn.role,
        )
    }
}

/** Grouping key for rows that have no parent; valid in a Map key, unlike `null`. */
private const val ROOT_PARENT_KEY: String = "\u0000root"

private fun String.toChatRole(): ChatRole = when (uppercase()) {    "USER" -> ChatRole.USER
    "TOOL" -> ChatRole.TOOL
    // Unknown/absent roles are treated as assistant content: showing an answer is safer than hiding it.
    else -> ChatRole.ASSISTANT
}

/** Author label shown above a block. */
fun ChatRole.displayName(): String = when (this) {
    ChatRole.USER -> "You"
    ChatRole.ASSISTANT -> "Niro"
    ChatRole.TOOL -> "Tool"
}
