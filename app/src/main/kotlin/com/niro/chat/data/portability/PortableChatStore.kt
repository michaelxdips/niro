package com.niro.chat.data.portability

/**
 * The database side of export/import, as narrow as it can be.
 *
 * The archive format and its validation rules live in this package and are tested on the JVM against
 * this interface; the Room implementation ([RoomPortableChatStore]) only maps rows. That split is what
 * lets "validate before writing" be a property of the format rather than of a DAO call order.
 *
 * [write] **must** be one transaction. Its contract: either every conversation is stored, or the
 * database is exactly as it was (the importer has already refused anything it can predict; this covers
 * what it cannot, e.g. a row created between validation and write).
 */
interface PortableChatStore {

    /** Every conversation with its messages and Runs, in the archive's order. */
    suspend fun snapshot(): List<PortableConversation>

    /** Ids already stored, so a collision can be refused before anything is written. */
    suspend fun storedIds(): StoredIds

    /** Stores the given conversations atomically. Throws if the database refuses any row. */
    suspend fun write(conversations: List<PortableConversation>)
}
