package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query

/**
 * Attachment reference SQL, as constants so the unit tests execute exactly the text Room compiles
 * (same convention as [ChatSql]: the DAO cannot be opened off-device, so the SQL is the contract).
 */
object AttachmentSql {

    const val INSERT = """
        INSERT OR IGNORE INTO attachments
            (messageId, token, mimeType, byteSize, sha256, storedName, createdAtEpochMs, finalizedAtEpochMs)
        VALUES (:messageId, :token, :mimeType, :byteSize, :sha256, :storedName, :createdAtEpochMs, :finalizedAtEpochMs)
    """

    const val FOR_MESSAGE = "SELECT * FROM attachments WHERE messageId = :messageId ORDER BY token"

    /** Every file name some row still points at; the sweeper's allow-list. */
    const val REFERENCED_STORED_NAMES = "SELECT DISTINCT storedName FROM attachments"

    /** Reference count for one stored file, 0 means nothing owns it any more. */
    const val REFERENCE_COUNT = "SELECT COUNT(*) FROM attachments WHERE storedName = :storedName"

    const val DELETE_FOR_MESSAGE = "DELETE FROM attachments WHERE messageId = :messageId"

    /** Marks the references of a message as durable once that message is finalized. */
    const val MARK_FINALIZED = """
        UPDATE attachments SET finalizedAtEpochMs = :finalizedAtEpochMs
        WHERE messageId = :messageId AND finalizedAtEpochMs IS NULL
    """
}

@Dao
interface AttachmentDao {

    @Query(AttachmentSql.INSERT)
    suspend fun insert(
        messageId: String,
        token: String,
        mimeType: String,
        byteSize: Long,
        sha256: String,
        storedName: String,
        createdAtEpochMs: Long,
        finalizedAtEpochMs: Long?,
    )

    @Query(AttachmentSql.FOR_MESSAGE)
    suspend fun forMessage(messageId: String): List<AttachmentEntity>

    @Query(AttachmentSql.REFERENCED_STORED_NAMES)
    suspend fun referencedStoredNames(): List<String>

    @Query(AttachmentSql.REFERENCE_COUNT)
    suspend fun referenceCount(storedName: String): Int

    @Query(AttachmentSql.DELETE_FOR_MESSAGE)
    suspend fun deleteForMessage(messageId: String): Int

    @Query(AttachmentSql.MARK_FINALIZED)
    suspend fun markFinalized(messageId: String, finalizedAtEpochMs: Long): Int
}
