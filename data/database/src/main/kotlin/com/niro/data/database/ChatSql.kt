package com.niro.data.database

/**
 * The production SQL, kept as named constants so the exact statements that Room executes on device
 * are also the statements the unit tests execute against a real SQLite engine. A test that retyped
 * the SQL would prove nothing; these constants make the tested text and the shipped text identical by
 * construction (Room accepts `const val` inside `@Query`).
 *
 * Every refusal rule is expressed in a `WHERE` clause (DECISIONS.md D-004): correctness must survive
 * a process death, so it cannot live only in a Kotlin boolean.
 */
object ChatSql {

    // ---------------------------------------------------------------- messages

    /**
     * Insert with the status derived from the row's role: an assistant row that is not yet finalized is
     * queued for streaming, every other row is complete on write. The caller cannot claim a status.
     */
    const val INSERT_MESSAGE = """
        INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning,
                              finalizedAtEpochMs, createdAtEpochMs, runId, status, errorCode, textVersion, seq)
        VALUES (:id, :conversationId, :parentMessageId, :branchId, :role, :content, :reasoning,
                :finalizedAtEpochMs, :createdAtEpochMs, :runId,
                CASE WHEN :role = 'ASSISTANT' AND :finalizedAtEpochMs IS NULL THEN 'queued' ELSE 'complete' END,
                NULL, 0, (SELECT IFNULL(MAX(seq), 0) + 1 FROM messages))
    """

    /**
     * The newest page, in cursor order (newest first). Callers reverse it for display; keeping the
     * database order makes "is this the first page" a matter of position, not of re-sorting in Kotlin.
     */
    const val MESSAGES_NEWEST_PAGE = """
        SELECT * FROM messages
        WHERE conversationId = :conversationId
        ORDER BY seq DESC
        LIMIT :limit
    """

    /**
     * Keyset page strictly older than [beforeRowId]. `seq < ?` (not `OFFSET`) is what makes the page
     * boundary independent of rows inserted, deleted or rewritten since the previous page was read:
     * the cursor is a value, so a new row can only ever appear on the newer side of it.
     * `(conversationId, seq)` serves the seek and the ordering without a sort.
     */
    const val MESSAGES_PAGE_BEFORE = """
        SELECT * FROM messages
        WHERE conversationId = :conversationId AND seq < :beforeRowId
        ORDER BY seq DESC
        LIMIT :limit
    """

    /**
     * The loaded window, oldest first, as a reactive range. Paging down only lowers [fromRowId] to the
     * oldest loaded cursor, so the history is always one contiguous range ending at the newest row ,
     * a streaming write anywhere inside it re-emits, and a row inserted above it is included without
     * moving the floor.
     */
    const val MESSAGES_FROM_ROW = """
        SELECT * FROM messages
        WHERE conversationId = :conversationId AND seq >= :fromRowId
        ORDER BY seq ASC
    """

    /** "Is there anything older than the loaded window", so `hasMore` is a fact, not a page-length guess. */
    const val MESSAGES_EXIST_BEFORE = """
        SELECT EXISTS(
            SELECT 1 FROM messages WHERE conversationId = :conversationId AND seq < :beforeRowId
        )
    """

    /**
     * Streaming write. Refused (0 rows) once the row is finalized or its Run is terminal, so a late
     * callback for a stopped or superseded Run cannot corrupt durable history. Accepted writes bump
     * [MessageEntity.textVersion] and flip the row to `streaming`.
     */
    const val WRITE_STREAMING_CHUNK = """
        UPDATE messages
        SET content = :content, reasoning = :reasoning, status = 'streaming', textVersion = textVersion + 1
        WHERE id = :messageId
          AND finalizedAtEpochMs IS NULL
          AND runId = :runId
          AND EXISTS (SELECT 1 FROM runs WHERE runs.id = :runId AND runs.state IN (${RunStateSql.NON_TERMINAL_LIST}))
    """

    /** First finalization wins; a second one affects 0 rows and is refused by the caller. */
    const val FINALIZE_MESSAGE = """
        UPDATE messages SET content = :content, reasoning = :reasoning, finalizedAtEpochMs = :finalizedAtEpochMs
        WHERE id = :messageId AND finalizedAtEpochMs IS NULL AND runId = :runId
    """

    /** Stop/failure: keep whatever text streamed and only mark the row immutable. */
    const val FINALIZE_MESSAGE_PRESERVING_CONTENT = """
        UPDATE messages SET finalizedAtEpochMs = :finalizedAtEpochMs
        WHERE id = :messageId AND finalizedAtEpochMs IS NULL AND runId = :runId
    """

    /**
     * Message status follows its Run. Called by [ChatDao.updateRun] in the same transaction as the
     * Run's terminal transition, so "message is terminal" and "Run is terminal" cannot disagree.
     */
    const val SYNC_MESSAGE_STATUS = """
        UPDATE messages
        SET status = CASE WHEN :state = 'COMPLETED' THEN 'complete'
                          WHEN :state = 'FAILED' THEN 'failed'
                          ELSE 'cancelled' END
        WHERE runId = :runId
    """

    /** Single-row lookup used by `RunStore.findMessage` and by subtree deletion's root check. */
    const val MESSAGE_BY_ID = "SELECT * FROM messages WHERE id = :messageId LIMIT 1"

    /**
     * Deletes a message and every descendant answer in one statement. `UNION` (not `UNION ALL`) makes
     * the recursion cycle-safe: a corrupted parent chain terminates instead of looping forever.
     */
    const val DELETE_MESSAGE_SUBTREE = """
        WITH RECURSIVE subtree(id) AS (
            SELECT :rootId
            UNION
            SELECT messages.id FROM messages INNER JOIN subtree ON messages.parentMessageId = subtree.id
        )
        DELETE FROM messages WHERE id IN (SELECT id FROM subtree)
    """

    const val DELETE_MESSAGE = "DELETE FROM messages WHERE id = :messageId"

    const val MESSAGE_COUNT = "SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId"

    const val MESSAGES_FOR_CONVERSATION =
        "SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAtEpochMs ASC, id ASC"

    /**
     * History for the branch the conversation has selected. `selectedBranchId IS NULL` means the
     * conversation has no branch decision yet, and then every row is history, the selection is
     * resolved in SQL, so a UI cannot show a branch the database does not consider selected.
     */
    const val MESSAGES_IN_SELECTED_BRANCH = """
        SELECT messages.* FROM messages
        INNER JOIN conversations ON conversations.id = messages.conversationId
        WHERE messages.conversationId = :conversationId
          AND (conversations.selectedBranchId IS NULL OR messages.branchId = conversations.selectedBranchId)
        ORDER BY messages.createdAtEpochMs ASC, messages.id ASC
    """

    /** Crash recovery: an unfinalized row whose Run was cancelled by recovery becomes terminal. */
    const val FINALIZE_RECOVERED_MESSAGES = """
        UPDATE messages
        SET finalizedAtEpochMs = :nowEpochMs, status = 'cancelled'
        WHERE finalizedAtEpochMs IS NULL
          AND runId IN (SELECT id FROM runs WHERE errorCode = 'process_died')
    """

    // -------------------------------------------------------------------- runs

    /**
     * Insert with the active slot derived from the state, never from the caller: a non-terminal Run
     * takes slot 1, a terminal Run takes NULL. The unique index then makes a second live Run in the
     * same conversation a constraint violation instead of a silent corruption.
     */
    const val INSERT_RUN = """
        INSERT INTO runs (id, conversationId, userMessageId, assistantMessageId, providerId, modelId,
                          state, startedAtEpochMs, endedAtEpochMs, errorCode, activeSlot)
        VALUES (:id, :conversationId, :userMessageId, :assistantMessageId, :providerId, :modelId,
                :state, :startedAtEpochMs, :endedAtEpochMs, :errorCode,
                CASE WHEN :state IN (${RunStateSql.TERMINAL_LIST}) THEN NULL ELSE 1 END)
    """

    /** State change with the slot derived from the new state; a terminal transition always frees it. */
    const val UPDATE_RUN_STATE = """
        UPDATE runs
        SET state = :state, endedAtEpochMs = :endedAtEpochMs, errorCode = :errorCode,
            activeSlot = CASE WHEN :state IN (${RunStateSql.TERMINAL_LIST}) THEN NULL ELSE activeSlot END
        WHERE id = :runId
    """

    const val RUN_ROW = "SELECT * FROM runs WHERE id = :runId"

    const val ACTIVE_RUNS =
        "SELECT * FROM runs WHERE conversationId = :conversationId AND state IN (${RunStateSql.NON_TERMINAL_LIST})"

    const val RUNS_FOR_CONVERSATION =
        "SELECT * FROM runs WHERE conversationId = :conversationId ORDER BY startedAtEpochMs DESC"

    const val DELETE_RUNS_FOR_CONVERSATION = "DELETE FROM runs WHERE conversationId = :conversationId"

    /**
     * Subtree deletion must not leave Runs behind that no longer own any message: an orphan Run would
     * keep an active slot taken and block the next generation forever.
     */
    const val DELETE_RUNS_WITHOUT_MESSAGES = """
        DELETE FROM runs
        WHERE conversationId = :conversationId
          AND id NOT IN (SELECT runId FROM messages WHERE conversationId = :conversationId AND runId IS NOT NULL)
    """

    /** Crash recovery: no Run may survive a process death as active, and the freed slot must be freed. */
    const val CANCEL_INTERRUPTED_RUNS = """
        UPDATE runs
        SET state = 'CANCELLED', endedAtEpochMs = :nowEpochMs, errorCode = 'process_died', activeSlot = NULL
        WHERE state IN (${RunStateSql.NON_TERMINAL_LIST})
    """

    // ----------------------------------------------------------- conversations

    const val DELETE_MESSAGES_FOR_CONVERSATION = "DELETE FROM messages WHERE conversationId = :conversationId"

    const val DELETE_CONVERSATION_ROW = "DELETE FROM conversations WHERE id = :conversationId"
}

/**
 * Transcript paging policy (MEGA_PLAN §9 N3): one page fits a screen, and a window bounds how much
 * history the screen may hold. Lives beside the SQL so the queries, the repository and the tests
 * cannot disagree about what "one page" means.
 */
object MessagePaging {
    const val PAGE_SIZE = 50

    /** Rows the screen keeps loaded; [PAGE_SIZE] × [WINDOW_PAGES] by construction. */
    const val WINDOW = 600

    const val WINDOW_PAGES = WINDOW / PAGE_SIZE
}
