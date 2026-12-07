package com.niro.chat.data.portability

import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException

/** Outcome of an import: either the rows that landed, or why none did. */
sealed interface PortableImportResult {
    data class Imported(
        val conversations: Int,
        val messages: Int,
        val runs: Int,
        val skippedExistingConversations: Int,
    ) : PortableImportResult

    data class Rejected(val rejection: ImportRejection) : PortableImportResult
}

/**
 * Export produced a file this build's own importer would refuse.
 *
 * Refusing the export is deliberate: writing an archive that cannot be restored is a backup that fails
 * silently at the worst possible moment. The ceiling is shared with the importer
 * ([PortableArchiveCodec.MAX_ARCHIVE_BYTES] / [MAX_MESSAGES]) so the pair can never disagree.
 */
class PortableExportRejected(message: String) : IllegalStateException(message)

/**
 * Export and import of conversations as one versioned JSON document (directive §19).
 *
 * Export reads only chat rows through [PortableChatStore.snapshot]. It has no access to
 * `SecureCredentialStore`, no access to settings, and the archive model has no credential-shaped field,
 * so "no API key in the archive" is a property of the wiring, not of a redaction step that could be
 * forgotten.
 *
 * Import is validate-then-write: the archive is decoded, every structural rule is checked, collisions
 * are resolved against [DuplicatePolicy], and only then is [PortableChatStore.write] called, once, in
 * one transaction. A refusal therefore cannot leave a half-imported conversation behind.
 */
class PortableTransfer(
    private val store: PortableChatStore,
    private val appVersionName: String,
    private val appVersionCode: Int,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {

    /** Current time is injected so an export is reproducible in tests. */
    suspend fun export(): String = export(PortableExportFormat.JSON)

    /**
     * Export in one of [PortableExportFormat]s.
     *
     * Redaction happens inside [PortableExportFormats], before any renderer sees a string, so the
     * JSON archive and the human formats cannot disagree about what was removed. The size ceiling is
     * applied to the rendered text, not only to JSON: an HTML export with the same rows is larger,
     * and the limit exists to keep a share target honest.
     */
    suspend fun export(format: PortableExportFormat): String {
        val archive = archiveWithinLimits()
        val text = PortableExportFormats.export(archive, format)
        val bytes = text.toByteArray(StandardCharsets.UTF_8).size.toLong()
        if (bytes > PortableArchiveCodec.MAX_ARCHIVE_BYTES) {
            throw PortableExportRejected(
                "This history is $bytes bytes as one ${format.label} export; the limit is " +
                    "${PortableArchiveCodec.MAX_ARCHIVE_BYTES}. Nothing was exported.",
            )
        }
        return text
    }

    private suspend fun archiveWithinLimits(): PortableArchive {
        val conversations = store.snapshot()
        val messageCount = conversations.sumOf { it.messages.size }
        if (messageCount > PortableArchiveCodec.MAX_MESSAGES) {
            throw PortableExportRejected(
                "This history holds $messageCount messages; one archive carries at most " +
                    "${PortableArchiveCodec.MAX_MESSAGES}. Nothing was exported.",
            )
        }
        val archive = PortableArchive(
            formatVersion = PortableArchiveCodec.FORMAT_VERSION,
            exportedAtEpochMs = nowEpochMs(),
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            conversations = conversations,
        )
        when (val planned = PortableImportRules.plan(archive, StoredIds.EMPTY, DuplicatePolicy.REFUSE)) {
            is ImportPlan.Write -> Unit
            is ImportPlan.Rejected -> throw PortableExportRejected(planned.rejection.userMessage)
        }
        return archive
    }

    suspend fun import(text: String, policy: DuplicatePolicy = DuplicatePolicy.REFUSE): PortableImportResult {
        val archive = when (val decoded = PortableArchiveCodec.decode(text)) {
            is PortableArchiveCodec.DecodeResult.Decoded -> decoded.archive
            is PortableArchiveCodec.DecodeResult.Rejected -> return PortableImportResult.Rejected(decoded.rejection)
        }
        val plan = when (val planned = PortableImportRules.plan(archive, store.storedIds(), policy)) {
            is ImportPlan.Write -> planned
            is ImportPlan.Rejected -> return PortableImportResult.Rejected(planned.rejection)
        }
        return try {
            store.write(plan.conversations)
            PortableImportResult.Imported(
                conversations = plan.conversations.size,
                messages = plan.conversations.sumOf { it.messages.size },
                runs = plan.conversations.sumOf { it.runs.size },
                skippedExistingConversations = plan.skippedExistingConversations,
            )
        } catch (cancelled: CancellationException) {
            // The transaction is rolled back by Room; the caller asked to stop, so propagate.
            throw cancelled
        } catch (failure: Exception) {
            // Only the type: a driver message may quote row values, and a row value can be anything the
            // user typed. The store already rolled the transaction back.
            PortableImportResult.Rejected(ImportRejection.StorageRefused(failure.javaClass.simpleName))
        }
    }
}
