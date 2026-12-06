package com.niro.data.database

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * Test harness for the database module: a real SQLite engine over JDBC, a v1 database rebuilt from
 * the committed Room schema (so the migration test starts from the schema users actually have), and a
 * named-parameter binder for the production SQL in [ChatSql].
 *
 * Room itself cannot be opened off-device here: `androidx.sqlite` only ships an Android driver and
 * Robolectric is not on this classpath. Executing the same SQL text the DAO compiles is the closest
 * honest proof available, and it is what the assertions below claim.
 */
internal object SqliteTestSupport {

    fun open(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    /** Connection carrying the committed v1 schema, v1 user_version and Room's identity row. */
    fun openV1(): Connection {
        val connection = open()
        val schema = SchemaJson.load(1)
        connection.createStatement().use { statement ->
            schema.tableNames.forEach { table ->
                statement.execute(schema.createSql(table))
            }
            statement.execute("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            statement.execute("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '${schema.identityHash}')")
            statement.execute("PRAGMA user_version = 1")
        }
        return connection
    }

    /** Applies the production migration statements and records the version Room would record. */
    fun migrateToV2(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration1To2.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA user_version = 2")
        }
    }

    fun openV2(): Connection = openV1().also(::migrateToV2)

    /** Applies the 2 → 3 attachment migration and records the version Room would record. */
    fun migrateToV3(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration2To3.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA user_version = 3")
        }
    }

    fun openV3(): Connection = openV2().also(::migrateToV3)

    /** Applies the 3 → 4 tool-call migration and records the version Room would record. */
    fun migrateToV4(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration3To4.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA user_version = 4")
        }
    }

    fun openV4(): Connection = openV3().also(::migrateToV4)

    /** Applies the 4 → 5 keyset-cursor migration and records the version Room would record. */
    fun migrateToV5(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration4To5.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA user_version = 5")
        }
    }

    fun openV5(): Connection = openV4().also(::migrateToV5)

    /** Applies the 5 -> 6 projects, project reference and run-event migration. */
    fun migrateToV6(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration5To6.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA user_version = 6")
        }
    }

    fun openV6(): Connection = openV5().also(::migrateToV6)

    /** Applies the 6 -> 7 scheduled task migration. */
    fun migrateToV7(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration6To7.STATEMENTS.forEach { statement.execute(it) }
            // Room turns foreign-key enforcement on for a database that declares one, so a test
            // without it would prove a cascade that never runs on a device.
            statement.execute("PRAGMA foreign_keys = ON")
            statement.execute("PRAGMA user_version = 7")
        }
    }

    fun openV7(): Connection = openV6().also(::migrateToV7)

    /** Applies the 7 -> 8 embedding index migration. */
    fun migrateToV8(connection: Connection) {
        connection.createStatement().use { statement ->
            Migration7To8.STATEMENTS.forEach { statement.execute(it) }
            statement.execute("PRAGMA foreign_keys = ON")
            statement.execute("PRAGMA user_version = 8")
        }
    }

    fun openV8(): Connection = openV7().also(::migrateToV8)

    /** Column set of one real table, as Room's schema JSON describes it. */
    fun tableFields(connection: Connection, table: String): Set<SchemaField> =
        query(connection, "PRAGMA table_info(`$table`)") { row ->
            SchemaField(
                columnName = row.getString("name"),
                affinity = row.getString("type"),
                notNull = row.getInt("notnull") == 1,
                defaultValue = row.getString("dflt_value"),
            )
        }.toSet()

    /** Index set of one real table, so a hand-written migration is compared to Room's declaration. */
    fun tableIndices(connection: Connection, table: String): Set<SchemaIndex> =
        query(connection, "PRAGMA index_list(`$table`)") { row -> row.getString("name") to row.getInt("unique") }
            .filterNot { (name, _) -> name.startsWith("sqlite_autoindex") }
            .map { (name, unique) ->
                SchemaIndex(
                    name = name,
                    unique = unique == 1,
                    columns = query(connection, "PRAGMA index_info(`$name`)") { it.getString("name") },
                )
            }
            .toSet()

    fun seedAttachment(
        connection: Connection,
        messageId: String,
        token: String = "att-1",
        mimeType: String = "image/png",
        byteSize: Long = 8L,
        sha256: String = "0".repeat(64),
        storedName: String = "$sha256.png",
        createdAtEpochMs: Long = 1_000L,
        finalizedAtEpochMs: Long? = null,
    ) {
        exec(
            connection,
            AttachmentSql.INSERT,
            "messageId" to messageId,
            "token" to token,
            "mimeType" to mimeType,
            "byteSize" to byteSize,
            "sha256" to sha256,
            "storedName" to storedName,
            "createdAtEpochMs" to createdAtEpochMs,
            "finalizedAtEpochMs" to finalizedAtEpochMs,
        )
    }

    // ------------------------------------------------------------- SQL execution

    private val PARAMETER = Regex(":([A-Za-z_][A-Za-z0-9_]*)")

    /**
     * Binds `:name` parameters by name (repeats share one value), then returns the prepared statement.
     * Using named binding keeps the tests readable and fails loudly on a typo instead of silently
     * binding null.
     */
    fun bind(connection: Connection, sql: String, values: Map<String, Any?>): PreparedStatement {
        val order = mutableListOf<String>()
        val positional = PARAMETER.replace(sql) { match ->
            order += match.groupValues[1]
            "?"
        }
        val statement = connection.prepareStatement(positional)
        order.forEachIndexed { index, name ->
            check(values.containsKey(name)) { "missing SQL parameter :$name" }
            val value = values[name]
            if (value == null) statement.setNull(index + 1, Types.NULL) else statement.setObject(index + 1, value)
        }
        return statement
    }

    fun exec(connection: Connection, sql: String, vararg values: Pair<String, Any?>): Int =
        bind(connection, sql, values.toMap()).use { it.executeUpdate() }

    fun <T> query(connection: Connection, sql: String, vararg values: Pair<String, Any?>, read: (ResultSet) -> T): List<T> =
        bind(connection, sql, values.toMap()).use { statement ->
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(read(rows)) }
            }
        }

    fun scalar(connection: Connection, sql: String, vararg values: Pair<String, Any?>): Any? =
        query(connection, sql, *values) { it.getObject(1) }.singleOrNull()

    fun change(connection: Connection, sql: String, vararg values: Pair<String, Any?>): Long =
        (scalar(connection, sql, *values) as Number).toLong()

    // ------------------------------------------------------------------ fixtures

    fun seedConversation(
        connection: Connection,
        conversationId: String = "c1",
        selectedBranchId: String? = "main",
    ) {
        exec(
            connection,
            "INSERT INTO conversations (id, title, createdAtEpochMs, updatedAtEpochMs, selectedBranchId) " +
                "VALUES (:id, :title, :createdAtEpochMs, :updatedAtEpochMs, :selectedBranchId)",
            "id" to conversationId,
            "title" to "conversation $conversationId",
            "createdAtEpochMs" to 1_000L,
            "updatedAtEpochMs" to 1_000L,
            "selectedBranchId" to selectedBranchId,
        )
    }

    fun seedMessage(
        connection: Connection,
        id: String,
        conversationId: String = "c1",
        parentMessageId: String? = null,
        branchId: String = "main",
        role: String = "ASSISTANT",
        content: String = "",
        reasoning: String? = null,
        finalizedAtEpochMs: Long? = null,
        createdAtEpochMs: Long = 1_000L,
        runId: String? = null,
    ) {
        exec(
            connection,
            if (hasSeqCursor(connection)) ChatSql.INSERT_MESSAGE else INSERT_MESSAGE_BEFORE_V5,
            "id" to id,
            "conversationId" to conversationId,
            "parentMessageId" to parentMessageId,
            "branchId" to branchId,
            "role" to role,
            "content" to content,
            "reasoning" to reasoning,
            "finalizedAtEpochMs" to finalizedAtEpochMs,
            "createdAtEpochMs" to createdAtEpochMs,
            "runId" to runId,
        )
    }

    /**
     * The production insert, except without the v5 cursor column, for fixtures that intentionally run
     * against an older schema (migration tests). Retyped here on purpose: it is the *historical*
     * statement, and it must not follow the production one when that one gains columns.
     */
    private const val INSERT_MESSAGE_BEFORE_V5 = """
        INSERT INTO messages (id, conversationId, parentMessageId, branchId, role, content, reasoning,
                              finalizedAtEpochMs, createdAtEpochMs, runId, status, errorCode, textVersion)
        VALUES (:id, :conversationId, :parentMessageId, :branchId, :role, :content, :reasoning,
                :finalizedAtEpochMs, :createdAtEpochMs, :runId,
                CASE WHEN :role = 'ASSISTANT' AND :finalizedAtEpochMs IS NULL THEN 'queued' ELSE 'complete' END,
                NULL, 0)
    """

    /** Cached per connection: the paging fixture seeds thousands of rows through one handle. */
    private val seqCursorByConnection = java.util.Collections.synchronizedMap(
        java.util.IdentityHashMap<Connection, Boolean>(),
    )

    private fun hasSeqCursor(connection: Connection): Boolean =
        seqCursorByConnection.getOrPut(connection) {
            query(connection, "PRAGMA table_info(`messages`)") { it.getString("name") }.contains("seq")
        }

    fun seedRun(
        connection: Connection,
        id: String,
        conversationId: String = "c1",
        userMessageId: String = "u1",
        assistantMessageId: String = "a1",
        state: String = "PENDING",
        startedAtEpochMs: Long = 1_000L,
        endedAtEpochMs: Long? = null,
        errorCode: String? = null,
    ) {
        exec(
            connection,
            ChatSql.INSERT_RUN,
            "id" to id,
            "conversationId" to conversationId,
            "userMessageId" to userMessageId,
            "assistantMessageId" to assistantMessageId,
            "providerId" to "openai",
            "modelId" to "gpt-test",
            "state" to state,
            "startedAtEpochMs" to startedAtEpochMs,
            "endedAtEpochMs" to endedAtEpochMs,
            "errorCode" to errorCode,
        )
    }

    fun seedToolCall(
        connection: Connection,
        runId: String,
        callId: String,
        messageId: String = "a1",
        toolName: String = "file_read",
        arguments: String = """{"path":"a.txt"}""",
        output: String = "hello",
        isError: Boolean = false,
        startedAtEpochMs: Long = 1_000L,
        endedAtEpochMs: Long = 1_100L,
    ): Boolean = exec(
        connection,
        ToolCallSql.INSERT,
        "runId" to runId,
        "messageId" to messageId,
        "callId" to callId,
        "toolName" to toolName,
        "arguments" to arguments,
        "output" to output,
        "isError" to if (isError) 1 else 0,
        "startedAtEpochMs" to startedAtEpochMs,
        "endedAtEpochMs" to endedAtEpochMs,
    ) > 0

    fun message(connection: Connection, id: String): Map<String, Any?> =
        query(connection, ChatSql.MESSAGE_BY_ID, "messageId" to id) { row ->
            mapOf(
                "id" to row.getString("id"),
                "content" to row.getString("content"),
                "reasoning" to row.getString("reasoning"),
                "finalizedAtEpochMs" to row.getObject("finalizedAtEpochMs"),
                "status" to row.getString("status"),
                "textVersion" to row.getInt("textVersion"),
                "runId" to row.getString("runId"),
            )
        }.single()

    fun run(connection: Connection, id: String): Map<String, Any?> =
        runOrNull(connection, id) ?: error("run $id does not exist")

    fun runOrNull(connection: Connection, id: String): Map<String, Any?>? =
        query(connection, ChatSql.RUN_ROW, "runId" to id) { row ->
            mapOf(
                "id" to row.getString("id"),
                "state" to row.getString("state"),
                "endedAtEpochMs" to row.getObject("endedAtEpochMs"),
                "errorCode" to row.getString("errorCode"),
                "activeSlot" to row.getObject("activeSlot"),
            )
        }.singleOrNull()
}

/** Reader for the committed Room schema JSON; the source of truth for "what v1/v2 actually is". */
internal class SchemaJson private constructor(private val json: String) {

    val tableNames: List<String> = Regex("\"tableName\":\\s*\"([^\"]+)\"").findAll(json)
        .map { it.groupValues[1] }
        .toList()

    val identityHash: String = Regex("\"identityHash\":\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
        ?: error("schema has no identityHash")

    val version: Int = Regex("\"version\":\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toInt()
        ?: error("schema has no version")

    fun createSql(tableName: String): String {
        val tableAnchor = json.indexOf("\"tableName\": \"$tableName\"")
        require(tableAnchor >= 0) { "table $tableName missing from schema" }
        val key = "\"createSql\": \""
        val begin = json.indexOf(key, tableAnchor).also { require(it >= 0) } + key.length
        val end = json.indexOf('"', begin)
        return json.substring(begin, end).replace("\${TABLE_NAME}", tableName)
    }

    fun fields(tableName: String): List<SchemaField> = FIELD.findAll(slice(tableName)).map { match ->
        SchemaField(
            columnName = match.groupValues[2],
            affinity = match.groupValues[3],
            notNull = match.groupValues[4] == "true",
            defaultValue = match.groupValues[5].ifEmpty { null },
        )
    }.toList()

    fun indices(tableName: String): List<SchemaIndex> = INDEX.findAll(slice(tableName)).map { match ->
        SchemaIndex(
            name = match.groupValues[1],
            unique = match.groupValues[2] == "true",
            columns = Regex("\"([^\"]+)\"").findAll(match.groupValues[3]).map { it.groupValues[1] }.toList(),
        )
    }.toList()

    private fun slice(tableName: String): String {
        val anchor = json.indexOf("\"tableName\": \"$tableName\"")
        require(anchor >= 0) { "table $tableName missing from schema" }
        val next = json.indexOf("\"tableName\":", anchor + 1)
        return if (next < 0) json.substring(anchor) else json.substring(anchor, next)
    }

    companion object {
        private val FIELD = Regex(
            "\"fieldPath\":\\s*\"([^\"]+)\",\\s*\"columnName\":\\s*\"([^\"]+)\",\\s*\"affinity\":\\s*\"([^\"]+)\"" +
                "(?:,\\s*\"notNull\":\\s*(true))?(?:,\\s*\"defaultValue\":\\s*\"([^\"]*)\")?",
        )
        private val INDEX = Regex(
            "\"name\":\\s*\"(index_[^\"]+)\",\\s*\"unique\":\\s*(true|false),\\s*\"columnNames\":\\s*\\[([^\\]]*)\\]",
        )

        fun load(version: Int): SchemaJson = SchemaJson(schemaFile(version).readText())

        private fun schemaFile(version: Int): File {
            val workingDirectory = System.getProperty("user.dir") ?: "."
            var directory: File? = File(workingDirectory)
            repeat(8) {
                val current = directory ?: error("schema v$version not found from $workingDirectory")
                listOf(
                    File(current, "schemas/com.niro.data.database.ChatDatabase/$version.json"),
                    File(current, "data/database/schemas/com.niro.data.database.ChatDatabase/$version.json"),
                ).firstOrNull(File::isFile)?.let { return it }
                directory = current.parentFile
            }
            error("schema v$version not found from $workingDirectory")
        }
    }
}

internal data class SchemaField(
    val columnName: String,
    val affinity: String,
    val notNull: Boolean,
    val defaultValue: String?,
)

internal data class SchemaIndex(
    val name: String,
    val unique: Boolean,
    val columns: List<String>,
)
