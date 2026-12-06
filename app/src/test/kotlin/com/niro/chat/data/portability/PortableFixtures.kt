package com.niro.chat.data.portability

/**
 * Fixture and fake store for the portability tests.
 *
 * The fake keeps the same obligations as the Room store (`snapshot`/`storedIds`/atomic `write`) without
 * a database, so the archive format, the validation rules and the export→wipe→import flow are provable
 * on the JVM. The SQL side of the same round trip is proven separately against real SQLite by
 * `data/database`'s `PortableSqlRoundTripTest`.
 */
internal object PortableFixtures {

    const val APP_VERSION_NAME = "0.2.0"
    const val APP_VERSION_CODE = 2
    const val EXPORTED_AT = 1_700_000_000_000L

    /** Stands in for a provider key held by the credential store. No archive may contain it. */
    const val STORED_API_KEY = "sk-live-51H8notarealkey"

    fun conversations(): List<PortableConversation> = listOf(
        PortableConversation(
            id = "c1",
            title = "first conversation",
            createdAtEpochMs = 1_000,
            updatedAtEpochMs = 4_000,
            selectedBranchId = "main",
            messages = listOf(
                message("m1", parent = null, branch = "main", role = "USER", content = "hello", createdAt = 1_000),
                message(
                    "m2",
                    parent = "m1",
                    branch = "main",
                    role = "ASSISTANT",
                    content = "hi there",
                    createdAt = 1_500,
                    runId = "r1",
                    finalizedAtEpochMs = 2_000,
                    textVersion = 3,
                ),
                message("m3", parent = "m2", branch = "alt", role = "USER", content = "again", createdAt = 3_000),
                message(
                    "m4",
                    parent = "m3",
                    branch = "alt",
                    role = "ASSISTANT",
                    content = "half an answer",
                    createdAt = 3_500,
                    runId = "r2",
                    finalizedAtEpochMs = 4_000,
                    status = "failed",
                    errorCode = "http_500",
                    textVersion = 1,
                ),
            ),
            runs = listOf(
                run("r1", userMessageId = "m1", assistantMessageId = "m2", state = "COMPLETED", started = 1_000, ended = 2_000),
                run("r2", userMessageId = "m3", assistantMessageId = "m4", state = "FAILED", started = 3_000, ended = 4_000, errorCode = "http_500"),
            ),
        ),
        PortableConversation(
            id = "c2",
            title = null,
            createdAtEpochMs = 5_000,
            updatedAtEpochMs = 6_000,
            selectedBranchId = null,
            messages = listOf(
                message("m5", parent = null, branch = "main", role = "USER", content = "stop me", createdAt = 5_000),
                message(
                    "m6",
                    parent = "m5",
                    branch = "main",
                    role = "ASSISTANT",
                    content = "",
                    createdAt = 5_100,
                    runId = "r3",
                    finalizedAtEpochMs = 6_000,
                    status = "cancelled",
                ),
            ),
            runs = listOf(
                run("r3", userMessageId = "m5", assistantMessageId = "m6", state = "CANCELLED", started = 5_000, ended = 6_000, errorCode = "user_stop"),
            ),
        ),
    )

    fun message(
        id: String,
        parent: String? = null,
        branch: String = "main",
        role: String = "ASSISTANT",
        content: String = "",
        reasoning: String? = null,
        createdAt: Long = 1_000,
        finalizedAtEpochMs: Long? = null,
        runId: String? = null,
        status: String = "complete",
        errorCode: String? = null,
        textVersion: Int = 0,
    ): PortableMessage = PortableMessage(
        id = id,
        parentMessageId = parent,
        branchId = branch,
        role = role,
        content = content,
        reasoning = reasoning,
        finalizedAtEpochMs = finalizedAtEpochMs,
        createdAtEpochMs = createdAt,
        runId = runId,
        status = status,
        errorCode = errorCode,
        textVersion = textVersion,
    )

    fun run(
        id: String,
        userMessageId: String,
        assistantMessageId: String,
        state: String,
        started: Long,
        ended: Long?,
        errorCode: String? = null,
    ): PortableRun = PortableRun(
        id = id,
        userMessageId = userMessageId,
        assistantMessageId = assistantMessageId,
        providerId = "openai",
        modelId = "gpt-test",
        state = state,
        startedAtEpochMs = started,
        endedAtEpochMs = ended,
        errorCode = errorCode,
    )

    fun conversation(
        id: String,
        messages: List<PortableMessage>,
        runs: List<PortableRun> = emptyList(),
        selectedBranchId: String? = null,
    ): PortableConversation = PortableConversation(
        id = id,
        title = "conversation $id",
        createdAtEpochMs = 1_000,
        updatedAtEpochMs = 1_000,
        selectedBranchId = selectedBranchId,
        messages = messages,
        runs = runs,
    )
}

/**
 * In-memory [PortableChatStore]. [write] appends nothing when [refuseWrite] is set, which models the
 * rolled-back transaction: a caller that failed must observe the previous state, not a partial import.
 */
internal class FakePortableStore(seed: List<PortableConversation> = emptyList()) : PortableChatStore {

    val conversations: MutableList<PortableConversation> = seed.toMutableList()

    var writes: Int = 0
        private set

    var refuseWrite: Boolean = false

    override suspend fun snapshot(): List<PortableConversation> = conversations.toList()

    override suspend fun storedIds(): StoredIds = StoredIds(
        conversations = conversations.map { it.id }.toSet(),
        messages = conversations.flatMap { conversation -> conversation.messages.map { it.id } }.toSet(),
        runs = conversations.flatMap { conversation -> conversation.runs.map { it.id } }.toSet(),
    )

    override suspend fun write(conversations: List<PortableConversation>) {
        writes++
        if (refuseWrite) throw IllegalStateException("the database refused the write")
        this.conversations += conversations
    }
}
