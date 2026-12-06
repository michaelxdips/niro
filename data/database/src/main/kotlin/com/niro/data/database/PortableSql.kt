package com.niro.data.database

/**
 * SQL for the portable archive (directive §19): read every row out, put every row back exactly.
 *
 * Restoring must not reuse [ChatSql.INSERT_MESSAGE] / [ChatSql.INSERT_RUN]. Those statements exist for
 * a *live* turn and deliberately override what the caller passes: they derive `status` from the role,
 * write `errorCode = NULL`, reset `textVersion` to 0 and derive `activeSlot` from the state. That is
 * correct while a turn runs and wrong for a restored row, where `status`, `errorCode`, `textVersion`
 * and `finalizedAtEpochMs` are history that has to survive byte-for-byte. The restored statements
 * therefore bind every column; the database, not the importer, stays the authority for "what a row is".
 */
object PortableSql {

    // ------------------------------------------------------------------ export

    /** Every conversation; [ChatDao.allConversations] groups messages and Runs under these. */
    const val ALL_CONVERSATIONS = "SELECT * FROM conversations ORDER BY id ASC"

    /** Deterministic order so the same database always produces the same archive bytes. */
    const val ALL_MESSAGES =
        "SELECT * FROM messages ORDER BY conversationId ASC, createdAtEpochMs ASC, id ASC"

    const val ALL_RUNS = "SELECT * FROM runs ORDER BY conversationId ASC, startedAtEpochMs ASC, id ASC"

    // ------------------------------------------------------- duplicate detection

    /** Ids already stored, so an import can refuse a collision before it writes anything. */
    const val CONVERSATION_IDS = "SELECT id FROM conversations"

    const val MESSAGE_IDS = "SELECT id FROM messages"

    const val RUN_IDS = "SELECT id FROM runs"

    // ------------------------------------------------------------------ import

    /**
     * Restores one message with **every** column bound explicitly. `@Insert(onConflict = ABORT)` /
     * this plain INSERT also means a colliding id throws instead of being silently ignored: a duplicate
     * the validator missed must fail the transaction, not disappear.
     */
    const val INSERT_MESSAGE_RESTORED = """
        INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning,
                              finalizedAtEpochMs, createdAtEpochMs, runId, status, errorCode, textVersion, seq)
        VALUES (:id, :conversationId, :parentMessageId, :branchId, :role, :content, :reasoning,
                :finalizedAtEpochMs, :createdAtEpochMs, :runId, :status, :errorCode, :textVersion,
                (SELECT IFNULL(MAX(seq), 0) + 1 FROM messages))
    """

    const val INSERT_RUN_RESTORED = """
        INSERT INTO runs (id, conversationId, userMessageId, assistantMessageId, providerId, modelId,
                          state, startedAtEpochMs, endedAtEpochMs, errorCode, activeSlot)
        VALUES (:id, :conversationId, :userMessageId, :assistantMessageId, :providerId, :modelId,
                :state, :startedAtEpochMs, :endedAtEpochMs, :errorCode, :activeSlot)
    """

    // ------------------------------------------------------------------- wipe

    /** Ordered children-first; used by the round-trip test and by a "replace everything" import. */
    const val DELETE_ALL_RUNS = "DELETE FROM runs"

    const val DELETE_ALL_MESSAGES = "DELETE FROM messages"

    const val DELETE_ALL_CONVERSATIONS = "DELETE FROM conversations"

    // --------------------------------------------------------------- read back

    /** Row-count checks for tests and for the pre-import "did it land" assertion. */
    const val COUNT_CONVERSATIONS = "SELECT COUNT(*) FROM conversations"

    const val COUNT_MESSAGES = "SELECT COUNT(*) FROM messages"

    const val COUNT_RUNS = "SELECT COUNT(*) FROM runs"
}
