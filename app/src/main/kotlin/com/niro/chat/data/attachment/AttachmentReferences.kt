package com.niro.chat.data.attachment

import com.niro.data.database.AttachmentDao

/**
 * The attachment table half of the flow: called by the send path once a user message is admitted and
 * its id exists. Rows are inserted with `finalizedAtEpochMs = null` so a crashed or rejected turn can
 * be swept; finalising the message stamps them durable.
 *
 * Archives have no stored media file and therefore no row: they live in the tool sandbox only.
 */
class AttachmentReferences(private val dao: AttachmentDao) {

    suspend fun persist(messageId: String, staged: List<StagedAttachment>, nowEpochMs: Long): Int {
        var written = 0
        staged.forEach { attachment ->
            val storedName = attachment.storedName ?: return@forEach
            dao.insert(
                messageId = messageId,
                token = attachment.token,
                mimeType = attachment.mimeType,
                byteSize = attachment.byteSize,
                sha256 = attachment.sha256,
                storedName = storedName,
                createdAtEpochMs = nowEpochMs,
                finalizedAtEpochMs = null,
            )
            written++
        }
        return written
    }

    suspend fun forget(messageId: String): Int = dao.deleteForMessage(messageId)

    suspend fun finalize(messageId: String, nowEpochMs: Long): Int = dao.markFinalized(messageId, nowEpochMs)
}
