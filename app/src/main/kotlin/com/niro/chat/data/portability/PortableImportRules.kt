package com.niro.chat.data.portability

import com.niro.data.database.MessageStatus
import com.niro.data.database.RunStateSql

/**
 * Every way an import can be refused, as a value the caller can show.
 *
 * Two rules hold for all of them (directive §22): the text names *what* is wrong and *what the limit
 * is*, and it never repeats archive payload. Ids are app-generated identifiers, so they are safe to
 * name; message text, reasoning, titles and provider secrets are never interpolated, not into the
 * user-facing message, not into a log line, not into a thrown exception on the way out.
 */
sealed class ImportRejection {

    /** Actionable sentence for the UI. No payload, no paths, no credentials. */
    abstract val userMessage: String

    class ArchiveTooLarge(val byteCount: Long) : ImportRejection() {
        override val userMessage =
            "This archive is $byteCount bytes; the limit is ${PortableArchiveCodec.MAX_ARCHIVE_BYTES} bytes. " +
                "Split the export before importing."
    }

    class UnknownFormatVersion(val found: Int) : ImportRejection() {
        override val userMessage =
            "Archive format $found is not supported by this build (it reads format " +
                PortableArchiveCodec.FORMAT_VERSION + "). Update Niro, then import again."
    }

    /** [detail] is an exception class name, never the decoder's message: it can quote the input. */
    class MalformedArchive(val detail: String) : ImportRejection() {
        override val userMessage = "This file is not a Niro archive ($detail). Nothing was imported."
    }

    class TooManyMessages(val count: Int) : ImportRejection() {
        override val userMessage =
            "This archive holds $count messages; the limit is ${PortableArchiveCodec.MAX_MESSAGES}. " +
                "Nothing was imported."
    }

    class BlankId(val kind: String) : ImportRejection() {
        override val userMessage = "The archive contains a $kind with an empty id. Nothing was imported."
    }

    class DuplicateIdInArchive(val kind: String, val id: String) : ImportRejection() {
        override val userMessage =
            "The archive repeats the $kind id $id. An archive must name each row exactly once; nothing was imported."
    }

    class DanglingParent(val messageId: String, val parentMessageId: String) : ImportRejection() {
        override val userMessage =
            "Message $messageId points at parent $parentMessageId, which is not in the archive. " +
                "Nothing was imported."
    }

    class ParentOutsideConversation(val messageId: String, val parentMessageId: String) : ImportRejection() {
        override val userMessage =
            "Message $messageId points at a parent ($parentMessageId) from another conversation. " +
                "Nothing was imported."
    }

    class UnknownMessageStatus(val messageId: String, val status: String) : ImportRejection() {
        override val userMessage =
            "Message $messageId has an unknown status. Nothing was imported."
    }

    class NegativeTextVersion(val messageId: String, val textVersion: Int) : ImportRejection() {
        override val userMessage =
            "Message $messageId has a negative text version ($textVersion). Nothing was imported."
    }

    class NonTerminalRun(val runId: String, val state: String) : ImportRejection() {
        override val userMessage =
            "Run $runId is archived in the live state $state. Only finished turns can be imported, " +
                "otherwise a restored conversation would claim a generation is still running."
    }

    class MessageRunMissing(val messageId: String, val runId: String) : ImportRejection() {
        override val userMessage =
            "Message $messageId belongs to run $runId, which is not in the archive. Nothing was imported."
    }

    class RunMessageMissing(val runId: String, val messageId: String) : ImportRejection() {
        override val userMessage =
            "Run $runId points at message $messageId, which is not in the archive. Nothing was imported."
    }

    class SelectedBranchMissing(val conversationId: String, val branchId: String) : ImportRejection() {
        override val userMessage =
            "Conversation $conversationId has branch $branchId selected but no message in it. " +
                "Importing it would show an empty history; nothing was imported."
    }

    /** The id is already stored in this database and the caller did not ask to merge. */
    class StoredIdConflict(val kind: String, val id: String) : ImportRejection() {
        override val userMessage =
            "This database already contains $kind $id. Importing would overwrite live history; " +
                "choose merge to import only conversations that are new."
    }

    /** The database refused the write (constraint, disk, cancellation). [detail] is a class name. */
    class StorageRefused(val detail: String) : ImportRejection() {
        override val userMessage = "The import was rolled back by the database ($detail). Nothing was imported."
    }
}

/**
 * What to do when an id in the archive already exists.
 *
 * [REFUSE] is the default: an import never overwrites or silently skips a conversation the user
 * already has. [SKIP_EXISTING_CONVERSATIONS] is the *merge* option, it imports only conversations
 * whose id is absent and leaves the stored ones untouched. Both fail closed on every other collision:
 * message and Run ids are never rewritten, because a rewritten id would break the parent links the
 * archive is supposed to preserve.
 */
enum class DuplicatePolicy {
    REFUSE,
    SKIP_EXISTING_CONVERSATIONS,
}

/** Ids already stored, read once before deciding what may be written. */
data class StoredIds(
    val conversations: Set<String>,
    val messages: Set<String>,
    val runs: Set<String>,
) {
    companion object {
        val EMPTY = StoredIds(emptySet(), emptySet(), emptySet())
    }
}

/** The validated outcome of an archive: either rows safe to write, or the reason none are. */
sealed interface ImportPlan {
    data class Write(val conversations: List<PortableConversation>, val skippedExistingConversations: Int) : ImportPlan

    data class Rejected(val rejection: ImportRejection) : ImportPlan
}

/**
 * Pure validation of an archive, before any row is written (directive §19).
 *
 * Order matters only for the message the user sees; every rule runs before [ImportPlan.Write] can be
 * produced, which is what makes a failed import leave the database exactly as it was. The rules are
 * deliberately structural: "the parent link resolves", "the Run is terminal", "the ids are unique",
 * "the selected branch exists". They do not judge content, so an archive of a conversation the user
 * regrets is still importable.
 */
object PortableImportRules {

    private val STATUSES: Set<String> = MessageStatus.TERMINAL + MessageStatus.QUEUED + MessageStatus.STREAMING

    fun plan(archive: PortableArchive, stored: StoredIds, policy: DuplicatePolicy): ImportPlan {
        if (archive.formatVersion !in PortableArchiveCodec.KNOWN_FORMAT_VERSIONS) {
            return ImportPlan.Rejected(ImportRejection.UnknownFormatVersion(archive.formatVersion))
        }
        val messageCount = archive.conversations.sumOf { it.messages.size }
        if (messageCount > PortableArchiveCodec.MAX_MESSAGES) {
            return ImportPlan.Rejected(ImportRejection.TooManyMessages(messageCount))
        }
        structural(archive)?.let { return ImportPlan.Rejected(it) }

        val kept = when (policy) {
            DuplicatePolicy.REFUSE -> archive.conversations
            DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS ->
                archive.conversations.filterNot { it.id in stored.conversations }
        }
        storedConflict(kept, stored)?.let { return ImportPlan.Rejected(it) }
        return ImportPlan.Write(kept, skippedExistingConversations = archive.conversations.size - kept.size)
    }

    /** Ids, links and states, with no knowledge of the database it is going into. */
    private fun structural(archive: PortableArchive): ImportRejection? {
        val conversationIds = HashSet<String>()
        val messageIds = HashSet<String>()
        val runIds = HashSet<String>()

        archive.conversations.forEach { conversation ->
            if (conversation.id.isBlank()) return ImportRejection.BlankId("conversation")
            if (!conversationIds.add(conversation.id)) {
                return ImportRejection.DuplicateIdInArchive("conversation", conversation.id)
            }
            conversation.messages.forEach { message ->
                if (message.id.isBlank()) return ImportRejection.BlankId("message")
                if (!messageIds.add(message.id)) return ImportRejection.DuplicateIdInArchive("message", message.id)
                if (message.status !in STATUSES) return ImportRejection.UnknownMessageStatus(message.id, message.status)
                if (message.textVersion < 0) return ImportRejection.NegativeTextVersion(message.id, message.textVersion)
            }
            conversation.runs.forEach { run ->
                if (run.id.isBlank()) return ImportRejection.BlankId("run")
                if (!runIds.add(run.id)) return ImportRejection.DuplicateIdInArchive("run", run.id)
                if (run.state !in RunStateSql.TERMINAL_STATES) return ImportRejection.NonTerminalRun(run.id, run.state)
            }
            val selected = conversation.selectedBranchId
            if (selected != null && conversation.messages.none { it.branchId == selected }) {
                return ImportRejection.SelectedBranchMissing(conversation.id, selected)
            }
        }

        archive.conversations.forEach { conversation ->
            val here = conversation.messages.mapTo(HashSet()) { it.id }
            val runsHere = conversation.runs.mapTo(HashSet()) { it.id }
            conversation.messages.forEach { message ->
                val parent = message.parentMessageId
                if (parent != null) {
                    // Two separate messages: "missing everywhere" and "belongs to another conversation"
                    // are different repairs for the user, and the second is a corruption signal.
                    if (parent !in messageIds) return ImportRejection.DanglingParent(message.id, parent)
                    if (parent !in here) return ImportRejection.ParentOutsideConversation(message.id, parent)
                }
                val runId = message.runId
                if (runId != null && runId !in runsHere) return ImportRejection.MessageRunMissing(message.id, runId)
            }
            conversation.runs.forEach { run ->
                if (run.userMessageId !in here) return ImportRejection.RunMessageMissing(run.id, run.userMessageId)
                if (run.assistantMessageId !in here) {
                    return ImportRejection.RunMessageMissing(run.id, run.assistantMessageId)
                }
            }
        }
        return null
    }

    /** Collisions against rows already stored. Checked after the merge filter, so a skipped conversation cannot block. */
    private fun storedConflict(kept: List<PortableConversation>, stored: StoredIds): ImportRejection? {
        kept.forEach { conversation ->
            if (conversation.id in stored.conversations) {
                return ImportRejection.StoredIdConflict("conversation", conversation.id)
            }
            conversation.messages.forEach { message ->
                if (message.id in stored.messages) return ImportRejection.StoredIdConflict("message", message.id)
            }
            conversation.runs.forEach { run ->
                if (run.id in stored.runs) return ImportRejection.StoredIdConflict("run", run.id)
            }
        }
        return null
    }
}
