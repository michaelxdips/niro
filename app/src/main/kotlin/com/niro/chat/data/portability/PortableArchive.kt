package com.niro.chat.data.portability

import kotlinx.serialization.Serializable

/**
 * The portable archive: one JSON document that carries every conversation, message and Run out of the
 * app and back in (directive §19).
 *
 * Rules the format keeps on purpose:
 * - **No credentials.** There is no field here that could hold an API key, and the export path reads
 *   only chat rows. Provider/model *ids* are names ("openai", "gpt-4o"), not secrets.
 * - **No device paths.** Nothing in the archive is a file name, a `content://` URI or an absolute path,
 *   so an archive restored on another phone does not point at storage that does not exist there.
 * - **Self-describing version.** [formatVersion] is written on every export and checked before any
 *   import writes a row; a future archive is refused instead of being read as if it were this one.
 * - **Everything the row is.** Message status, error code, text version and finalization timestamp
 *   travel with the row; a restored failed answer stays failed instead of becoming a fresh queued one.
 *
 * Runs are nested under their conversation (their `conversationId` is the parent's), so an archive
 * cannot describe a Run that belongs to no conversation.
 */
@Serializable
data class PortableArchive(
    val formatVersion: Int,
    /** Wall clock of the export, epoch milliseconds. Informational; never trust it for ordering rows. */
    val exportedAtEpochMs: Long,
    /** `versionName`/`versionCode` of the build that wrote the archive, for support and diagnostics. */
    val appVersionName: String,
    val appVersionCode: Int,
    val conversations: List<PortableConversation>,
)

@Serializable
data class PortableConversation(
    val id: String,
    val title: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    /** Branch whose answer is shown; `null` means "every row is history". */
    val selectedBranchId: String?,
    /** Ordered by `createdAtEpochMs`, then id, the order the database returns them in. */
    val messages: List<PortableMessage>,
    /** Ordered by `startedAtEpochMs`, then id. */
    val runs: List<PortableRun>,
)

@Serializable
data class PortableMessage(
    val id: String,
    val parentMessageId: String?,
    val branchId: String,
    val role: String,
    val content: String,
    val reasoning: String?,
    val finalizedAtEpochMs: Long?,
    val createdAtEpochMs: Long,
    val runId: String?,
    val status: String,
    val errorCode: String?,
    val textVersion: Int,
)

@Serializable
data class PortableRun(
    val id: String,
    val userMessageId: String,
    val assistantMessageId: String,
    val providerId: String,
    val modelId: String,
    val state: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val errorCode: String?,
)
