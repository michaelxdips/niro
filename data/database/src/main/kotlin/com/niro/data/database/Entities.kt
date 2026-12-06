package com.niro.data.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persisted lifecycle of one message row.
 *
 * The column exists so history can be filtered and rendered without re-deriving state from the Run
 * table: a row is [QUEUED] until the first chunk arrives, [STREAMING] while chunks are being written,
 * and lands on exactly one terminal value when its Run goes terminal ([COMPLETE], [FAILED] or
 * [CANCELLED]). The terminal value is a *consequence* of the Run's state, never an independent claim:
 * [ChatDao.updateRun] rewrites it in the same transaction that terminalizes the Run.
 */
object MessageStatus {
    const val QUEUED = "queued"
    const val STREAMING = "streaming"
    const val COMPLETE = "complete"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"

    /** A durable row: never rewritten by a late streaming callback again. */
    val TERMINAL: Set<String> = setOf(COMPLETE, FAILED, CANCELLED)

    fun isTerminal(status: String): Boolean = status in TERMINAL
}

@Entity(
    tableName = "conversations",
    // Filed-by-project lookup: the Projects screen lists a project's chats newest activity first.
    indices = [Index(value = ["projectId"])],
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    /**
     * Branch whose answer is shown for this conversation. `NULL` means "show every row"; the
     * history query [ChatDao.messagesInSelectedBranch] treats both cases in SQL so the UI cannot
     * disagree with the stored selection.
     */
    val selectedBranchId: String?,
    /**
     * The project this chat is filed under, or `NULL` for an unfiled chat.
     *
     * Nullable with no default value on purpose: `ALTER TABLE` cannot attach a foreign key in
     * SQLite without rebuilding the table, so the reference is cleared by
     * [ProjectDao.deleteProject] inside its transaction. A `defaultValue` here would force that
     * rebuild and make Room reject the migrated schema.
     */
    val projectId: String? = null,
)

/**
 * One message row.
 *
 * `finalizedAtEpochMs` remains the hard immutability fence (DECISIONS.md D-004); [status] and
 * [textVersion] are the queryable projection of that fence: `status` says what happened, and
 * `textVersion` counts how many times the text was rewritten, so a reader can tell that content moved
 * after it read a row without comparing the whole string.
 */
@Entity(
    tableName = "messages",
    primaryKeys = ["id"],
    indices = [
        // History for one branch, in display order: the filter the conversation screen needs.
        Index(value = ["conversationId", "branchId", "createdAtEpochMs"]),
        // "Every row of this Run", used by finalization, recovery and subtree deletion.
        Index(value = ["runId"]),
        // Keyset paging (MEGA_PLAN §9 N3): the exact column order the page query seeks on.
        Index(value = ["conversationId", "seq"]),
        // A cursor value may never repeat, or a page boundary could skip or replay a row.
        Index(value = ["seq"], unique = true),
    ],
)
data class MessageEntity(
    val id: String,
    val conversationId: String,
    val parentMessageId: String?,
    val branchId: String,
    val role: String,
    val content: String,
    val reasoning: String?,
    val finalizedAtEpochMs: Long?,
    val createdAtEpochMs: Long,
    val runId: String?,
    @ColumnInfo(defaultValue = MessageStatus.COMPLETE) val status: String = MessageStatus.COMPLETE,
    /** Machine-readable failure cause for this row, never user-visible prose. */
    val errorCode: String? = null,
    /** Monotonic content version: incremented by every accepted streaming write. */
    @ColumnInfo(defaultValue = "0") val textVersion: Int = 0,
    /**
     * Integer insert-order cursor for keyset paging (MEGA_PLAN §9 N3).
     *
     * Why a column and not SQLite's implicit `rowid`: a column *named* `rowid` shadows the implicit
     * one, so every pre-existing row would read its cursor as NULL, verified against the engine. A
     * separately named column keeps `rowid` intact, is indexable (the implicit one cannot be declared
     * to Room, and Room rejects an index it did not declare), and is backfilled from `rowid` by
     * [MIGRATION_4_5], so migrated history and fresh inserts share one strictly increasing order.
     *
     * Assigned by SQL, never by the caller: [ChatSql.INSERT_MESSAGE] and
     * [PortableSql.INSERT_MESSAGE_RESTORED] compute `MAX(seq) + 1` inside the insert, which is atomic
     * on SQLite's single writer. The value is a cursor, not an identity: gaps are allowed, repeats are
     * not (the unique index is the enforcement).
     */
    @ColumnInfo(defaultValue = "0") val seq: Long = 0,
)

/**
 * One accepted generation attempt.
 *
 * [activeSlot] is the SQL-expressible form of "at most one non-terminal Run per conversation": a
 * live Run owns `1`, a terminal Run owns `NULL`, and the unique index
 * `(conversationId, activeSlot)` lets SQLite enforce it (NULLs do not collide, so terminal Runs are
 * unconstrained). The value is never trusted from the caller: [ChatDao.insertRun] and
 * [ChatDao.updateRun] derive it from [state], so an in-memory mistake cannot persist two live Runs.
 */
@Entity(
    tableName = "runs",
    indices = [Index(value = ["conversationId", "activeSlot"], unique = true)],
)
data class RunEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val userMessageId: String,
    val assistantMessageId: String,
    val providerId: String,
    val modelId: String,
    val state: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val errorCode: String?,
    val activeSlot: Int? = null,
)

/** Run states that free the conversation's active slot. Mirrors `RunState.isTerminal`. */
object RunStateSql {
    const val TERMINAL_LIST = "'COMPLETED','FAILED','CANCELLED'"
    const val NON_TERMINAL_LIST = "'PENDING','STREAMING','WAITING_FOR_TOOL','AWAITING_CONTINUE'"

    /** Kotlin-side twin of [TERMINAL_LIST]; [ChatDao.updateRun] uses it to pick the message status. */
    val TERMINAL_STATES: Set<String> = setOf("COMPLETED", "FAILED", "CANCELLED")
}

/**
 * One attachment referenced by one message.
 *
 * The row is the *reference*, not the bytes: media lives in app storage under [storedName], and this
 * table answers the only two questions the lifecycle needs, "what does this message carry" and "is
 * this file still referenced by anything". [sha256] identifies the content so identical uploads can
 * share one stored file.
 *
 * `messageId` is a cascading foreign key on purpose: deleting a message (or a whole subtree, which is
 * plain SQL in [ChatSql]) must drop its references in the same statement, otherwise the orphan sweeper
 * would forever see a file as referenced by a row whose message no longer exists. SQLite enforces this
 * because Room enables `foreign_keys` on every connection.
 */
/**
 * One executed tool call of one Run.
 *
 * The row is the audit trail the transcript needs: [arguments] and [output] are the exact strings the
 * provider saw, so a round can be replayed and explained without re-running anything. [runId] cascades
 * from [RunEntity] because a tool call has no meaning outside the Run that produced it; deleting the
 * Run must not leave an orphan row behind.
 *
 * `(runId, callId)` is unique so a re-emitted tool round, the engine republishes its overlay on every
 * transition, cannot be persisted twice. The insert uses `INSERT OR IGNORE`; the index is the
 * enforcement, not an in-memory check.
 */
@Entity(
    tableName = "tool_calls",
    indices = [
        Index(value = ["runId"]),
        Index(value = ["messageId"]),
        Index(value = ["runId", "callId"], unique = true),
    ],
    foreignKeys = [
        ForeignKey(
            entity = RunEntity::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ToolCallEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: String,
    /** Assistant message the call was produced for; indexed so a transcript can load its cards. */
    val messageId: String,
    val callId: String,
    val toolName: String,
    val arguments: String,
    val output: String,
    val isError: Boolean,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
)

@Entity(
    tableName = "attachments",
    primaryKeys = ["messageId", "token"],
    indices = [
        Index(value = ["sha256"]),
        Index(value = ["storedName"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class AttachmentEntity(
    /** Owning message row; the composite primary key starts with it, so FK lookups are indexed. */
    val messageId: String,
    /** Reference token as the provider request will carry it (stable per message). */
    val token: String,
    /** Validated MIME type, e.g. `image/png`; never sniffed from a caller-supplied string. */
    val mimeType: String,
    val byteSize: Long,
    /** Content digest, hex lowercase; the storage layer names files by it. */
    val sha256: String,
    /** File name inside the app's attachment directory; never an absolute path. */
    val storedName: String,
    val createdAtEpochMs: Long,
    /** Set when the owning message is finalized, so an in-flight send stays identifiable. */
    val finalizedAtEpochMs: Long? = null,
)
