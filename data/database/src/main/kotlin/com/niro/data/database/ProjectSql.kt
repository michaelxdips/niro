package com.niro.data.database

/**
 * Project persistence SQL, as constants, for the same reason [ChatSql] and [ToolCallSql] are
 * constants: the text the DAO compiles and the text the migration runs must be one string, and the
 * JVM test that executes this text against a real SQLite engine is then testing what ships.
 *
 * [CREATE_TABLE], [CREATE_INDEX_UPDATED_AT], [ADD_PROJECT_ID_TO_CONVERSATIONS] and
 * [CREATE_INDEX_CONVERSATIONS_PROJECT_ID] are the statements `Migration5To6` must contain, in that
 * order. Column names, affinity, nullability and index names below are exactly what Room expects
 * from [ProjectEntity] and from a nullable `projectId` on `conversations`, so a mismatch fails Room's
 * schema validation at open time instead of running with a wrong table.
 */
object ProjectSql {

    /**
     * `projects` has no foreign keys: a project is referenced *by* conversations, never the other
     * way, so there is no parent to cascade from.
     */
    const val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS `projects` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `systemInstructions` TEXT NOT NULL,
            `createdAtEpochMs` INTEGER NOT NULL,
            `updatedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
    """

    const val CREATE_INDEX_UPDATED_AT =
        "CREATE INDEX IF NOT EXISTS `index_projects_updatedAtEpochMs` ON `projects` (`updatedAtEpochMs`)"

    /**
     * Nullable and with no default: a conversation that predates this column simply belongs to no
     * project. `ALTER TABLE` cannot attach a foreign key in SQLite without rebuilding the table, so
     * the reference is cleared by [CLEAR_CONVERSATION_REFERENCES] inside the delete transaction
     * instead of by `ON DELETE SET NULL`. The DAO is where that rule is enforced, and
     * [conversationCount] is how the UI can state it before the delete is confirmed.
     */
    const val ADD_PROJECT_ID_TO_CONVERSATIONS = "ALTER TABLE `conversations` ADD COLUMN `projectId` TEXT"

    const val CREATE_INDEX_CONVERSATIONS_PROJECT_ID =
        "CREATE INDEX IF NOT EXISTS `index_conversations_projectId` ON `conversations` (`projectId`)"

    // ------------------------------------------------------------------- projects

    const val INSERT = """
        INSERT INTO projects (id, name, systemInstructions, createdAtEpochMs, updatedAtEpochMs)
        VALUES (:id, :name, :systemInstructions, :createdAtEpochMs, :updatedAtEpochMs)
    """

    /** Most recently edited first; the name breaks a tie so the order is never arbitrary. */
    const val ALL = "SELECT * FROM projects ORDER BY updatedAtEpochMs DESC, name ASC"

    const val BY_ID = "SELECT * FROM projects WHERE id = :projectId LIMIT 1"

    const val RENAME = "UPDATE projects SET name = :name, updatedAtEpochMs = :nowEpochMs WHERE id = :projectId"

    const val SET_SYSTEM_INSTRUCTIONS = """
        UPDATE projects SET systemInstructions = :systemInstructions, updatedAtEpochMs = :nowEpochMs
        WHERE id = :projectId
    """

    const val DELETE = "DELETE FROM projects WHERE id = :projectId"

    // -------------------------------------------------------------- conversations

    /** Delete step one: no conversation may keep a reference to a project that no longer exists. */
    const val CLEAR_CONVERSATION_REFERENCES = "UPDATE conversations SET projectId = NULL WHERE projectId = :projectId"

    /**
     * Chats filed under one project, newest activity first. `updatedAtEpochMs` is deliberately left
     * alone by [ASSIGN_CONVERSATION]: filing a chat is not activity, and moving it to the top of the
     * drawer would be a side effect the user did not ask for.
     */
    const val CONVERSATIONS_IN_PROJECT = """
        SELECT * FROM conversations WHERE projectId = :projectId ORDER BY updatedAtEpochMs DESC
    """

    const val CONVERSATION_COUNT = "SELECT COUNT(*) FROM conversations WHERE projectId = :projectId"

    /** `NULL` detaches a chat from its project; the same statement serves both directions. */
    const val ASSIGN_CONVERSATION = "UPDATE conversations SET projectId = :projectId WHERE id = :conversationId"

    const val PROJECT_FOR_CONVERSATION = """
        SELECT projects.* FROM projects
        INNER JOIN conversations ON conversations.projectId = projects.id
        WHERE conversations.id = :conversationId
        LIMIT 1
    """

    /**
     * The project's instructions for one chat, or no row when the chat belongs to no project. Null
     * and empty are different answers on purpose: the caller prepends only a non-empty instruction.
     */
    const val SYSTEM_INSTRUCTIONS_FOR_CONVERSATION = """
        SELECT projects.systemInstructions FROM projects
        INNER JOIN conversations ON conversations.projectId = projects.id
        WHERE conversations.id = :conversationId
        LIMIT 1
    """
}
