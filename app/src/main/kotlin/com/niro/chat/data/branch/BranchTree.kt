package com.niro.chat.data.branch

import com.niro.data.database.MessageEntity

/**
 * Pure branch arithmetic over the columns the schema already has.
 *
 * The model is deliberately *ancestry based*, not "one branch owns its whole prefix":
 * [resolveBranchPath] walks `parentMessageId` from the tip of the selected branch, so a row that
 * starts a new branch keeps its ancestors where they were. Copying a prefix into every branch would
 * duplicate history and make the existing transcript render every branch at once.
 */
data class BranchPosition(
    val index: Int,
    val count: Int,
    val ids: List<String>,
) {
    val hasSiblings: Boolean get() = count > 1
}

/** Rows that answer the same parent, oldest first. Ties break on id so the order is deterministic. */
fun siblingsOf(messages: List<MessageEntity>, parentMessageId: String): List<MessageEntity> =
    messages
        .filter { it.parentMessageId == parentMessageId }
        .sortedWith(compareBy({ it.createdAtEpochMs }, { it.id }))

/** Where [activeId] sits among its siblings, or null when the row is not part of that group. */
fun branchPosition(messages: List<MessageEntity>, activeId: String): BranchPosition? {
    val active = messages.firstOrNull { it.id == activeId } ?: return null
    val parent = active.parentMessageId ?: return BranchPosition(index = 0, count = 1, ids = listOf(active.id))
    val siblings = siblingsOf(messages, parent)
    val index = siblings.indexOfFirst { it.id == activeId }
    if (index < 0) return null
    return BranchPosition(index = index, count = siblings.size, ids = siblings.map { it.id })
}

/**
 * The chain the conversation is currently showing, oldest first.
 *
 * [selectedBranchId] selects the *tip*; ancestors are followed by parent links regardless of their
 * own branch id. A missing selection shows every row in insertion order, which is what the
 * conversation did before branching existed, so an untouched chat renders identically.
 */
fun resolveBranchPath(messages: List<MessageEntity>, selectedBranchId: String?): List<MessageEntity> {
    if (messages.isEmpty()) return emptyList()
    if (selectedBranchId == null) return messages.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id }))

    val tip = messages
        .filter { it.branchId == selectedBranchId }
        .maxWithOrNull(compareBy({ it.createdAtEpochMs }, { it.id }))
        ?: return messages.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id }))

    val byId = messages.associateBy { it.id }
    val path = ArrayList<MessageEntity>()
    val seen = HashSet<String>()
    var cursor: MessageEntity? = tip
    while (cursor != null && seen.add(cursor.id)) {
        path += cursor
        cursor = cursor.parentMessageId?.let(byId::get)
    }
    return path.asReversed()
}

/** Root-to-[leafId] chain, oldest first. Used by fork and by "branch from here" operations. */
fun prefixPath(messages: List<MessageEntity>, leafId: String): List<MessageEntity>? {
    val byId = messages.associateBy { it.id }
    val path = ArrayList<MessageEntity>()
    val seen = HashSet<String>()
    var cursor: MessageEntity? = byId[leafId] ?: return null
    while (cursor != null && seen.add(cursor.id)) {
        path += cursor
        cursor = cursor.parentMessageId?.let(byId::get)
    }
    return path.asReversed()
}

/** Newest row of a conversation, the one an edit or rewind is anchored on. */
fun isLatestUserMessage(messages: List<MessageEntity>, messageId: String): Boolean {
    val target = messages.firstOrNull { it.id == messageId } ?: return false
    if (!target.role.equals("USER", ignoreCase = true)) return false
    val latest = messages
        .filter { it.role.equals("USER", ignoreCase = true) }
        .maxWithOrNull(compareBy({ it.createdAtEpochMs }, { it.id }))
    return latest?.id == messageId
}

/** Direct children of [messageId]; the set a rewind removes. */
fun childIds(messages: List<MessageEntity>, messageId: String): List<String> =
    messages.filter { it.parentMessageId == messageId }.map { it.id }

/**
 * True when [candidate] is not an ancestor of [messageId], i.e. re-parenting would create a cycle or
 * a row that points at itself. Used before a plan is written so a corrupted store cannot get worse.
 */
fun wouldCycle(messages: List<MessageEntity>, messageId: String, candidateParentId: String?): Boolean {
    if (candidateParentId == null) return false
    if (candidateParentId == messageId) return true
    val byId = messages.associateBy { it.id }
    val seen = HashSet<String>()
    var cursor: String? = candidateParentId
    while (cursor != null && seen.add(cursor)) {
        if (cursor == messageId) return true
        cursor = byId[cursor]?.parentMessageId
    }
    return false
}

/** Deterministic suffix for a new branch id, so a store trace shows what created it. */
fun newBranchId(prefix: String, token: String): String = "branch-$prefix-$token"
