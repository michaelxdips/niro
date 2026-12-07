package com.niro.chat.remote

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class RunnerRunRecord(
    val runId: String,
    val submissionId: String,
    val runnerId: String,
    val workspaceId: String,
    val adapterKind: RunnerAdapterKind,
    val prompt: String,
    val lastSeq: Long = 0L,
    val planSteps: List<String> = emptyList(),
    val pendingApproval: RunnerPendingApproval? = null,
    val diff: RunDiffSummary? = null,
    val testResult: TestRunSummary? = null,
    val stopping: Boolean = false,
    val terminalStatus: RunnerTerminalStatus? = null,
    val exitCode: Int? = null,
    val terminalMessage: String? = null,
    val outputLog: String = "",
    val worktreeBranch: String? = null,
) {
    val isTerminal: Boolean get() = terminalStatus != null
}

/** Atomic non-secret persistence of remote run state and cursors across app restarts. */
class RunnerSessionStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()

    fun load(): List<RunnerRunRecord> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        runCatching { json.decodeFromString(ListSerializer(RunnerRunRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    fun save(records: List<RunnerRunRecord>) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(RunnerRunRecord.serializer()), records))
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }
}

/**
 * Orchestrates opt-in desktop runner handshakes, X-03 reattach lifecycles, approvals, honest
 * termination, git/diff inspection, and test execution.
 */
class DesktopRunnerManager(
    private val currentSettings: suspend () -> Layer2Settings,
    private val readToken: (credentialId: String) -> String?,
    private val deleteToken: (credentialId: String) -> Unit,
    private val transport: RunnerTransport,
    sessionFile: File,
    private val revokeInStore: suspend (runnerId: String) -> Unit = {},
) {

    private val store = RunnerSessionStore(sessionFile)
    private val stateMutex = Mutex()
    private val _sessions = MutableStateFlow(store.load())
    val sessions: StateFlow<List<RunnerRunRecord>> = _sessions.asStateFlow()

    private val _capabilitiesByRunner = MutableStateFlow<Map<String, AcpCapabilities>>(emptyMap())
    val capabilitiesByRunner: StateFlow<Map<String, AcpCapabilities>> = _capabilitiesByRunner.asStateFlow()

    suspend fun connect(runnerId: String): Result<AcpCapabilities> {
        val (runner, token) = resolveActiveRunner(runnerId).getOrElse { return Result.failure(it) }
        return ensureCapabilities(runner, token)
    }

    suspend fun startRun(
        runnerId: String,
        submissionId: String,
        prompt: String,
        worktreeBranch: String? = null,
    ): Result<RunnerRunRecord> {
        val (runner, token) = resolveActiveRunner(runnerId).getOrElse { return Result.failure(it) }
        val existing = _sessions.value.firstOrNull {
            it.runnerId == runner.id && it.submissionId == submissionId
        }
        if (existing != null) {
            return Result.success(existing)
        }
        val caps = ensureCapabilities(runner, token).getOrElse { return Result.failure(it) }
        if (worktreeBranch != null && !caps.supportsWorktree) {
            return Result.failure(RunnerError.UnsupportedCapability("worktree", caps.adapterId))
        }
        val response = transport.startRun(
            runner = runner,
            token = token,
            request = RunnerSessionStartRequest(
                submissionId = submissionId,
                workspaceId = runner.workspaceId,
                prompt = prompt,
                adapterKind = runner.adapterKind,
                worktreeBranch = worktreeBranch,
            ),
        ).getOrElse { return Result.failure(it) }

        val initial = RunnerRunRecord(
            runId = response.runId,
            submissionId = submissionId,
            runnerId = runner.id,
            workspaceId = runner.workspaceId,
            adapterKind = runner.adapterKind,
            prompt = prompt,
            worktreeBranch = worktreeBranch,
        )
        upsertRecord(initial)
        return reattach(initial.runId)
    }

    suspend fun reattach(runId: String): Result<RunnerRunRecord> {
        val record = _sessions.value.firstOrNull { it.runId == runId }
            ?: return Result.failure(RunnerError.TransportFailure("Unknown runner run '$runId'."))
        val (runner, token) = resolveActiveRunner(record.runnerId).getOrElse { return Result.failure(it) }
        val poll = transport.pollEvents(runner, token, runId, record.lastSeq)
        val batch = poll.getOrNull()
        val updated = when {
            batch != null && !batch.cursorExpired -> applyBatch(record, batch)
            poll.exceptionOrNull() is RunnerError.CursorExpired || batch?.cursorExpired == true -> {
                val snapshot = transport.fetchSnapshot(runner, token, runId).getOrElse { return Result.failure(it) }
                applySnapshot(record, snapshot)
            }
            else -> return Result.failure(poll.exceptionOrNull() ?: RunnerError.TransportFailure("Poll failed."))
        }
        upsertRecord(updated)
        return Result.success(updated)
    }

    suspend fun respondApproval(
        runId: String,
        approvalId: String,
        approved: Boolean,
    ): Result<RunnerRunRecord> {
        val record = _sessions.value.firstOrNull { it.runId == runId }
            ?: return Result.failure(RunnerError.TransportFailure("Unknown runner run '$runId'."))
        if (record.isTerminal) {
            return Result.failure(RunnerError.TransportFailure("Run '$runId' has already finished."))
        }
        val (runner, token) = resolveActiveRunner(record.runnerId).getOrElse { return Result.failure(it) }
        transport.respondApproval(
            runner = runner,
            token = token,
            runId = runId,
            request = ApprovalDecisionRequest(approvalId = approvalId, approved = approved),
        ).getOrElse { return Result.failure(it) }
        upsertRecord(record.copy(pendingApproval = null))
        return reattach(runId)
    }

    suspend fun requestStop(runId: String): Result<RunnerRunRecord> {
        val record = _sessions.value.firstOrNull { it.runId == runId }
            ?: return Result.failure(RunnerError.TransportFailure("Unknown runner run '$runId'."))
        if (record.isTerminal) return Result.success(record)
        val (runner, token) = resolveActiveRunner(record.runnerId).getOrElse { return Result.failure(it) }
        transport.requestStop(runner, token, runId).getOrElse { return Result.failure(it) }
        upsertRecord(record.copy(stopping = true))
        return reattach(runId)
    }

    suspend fun gitStatus(runnerId: String): Result<GitWorkspaceStatus> {
        val (runner, token) = resolveActiveRunner(runnerId).getOrElse { return Result.failure(it) }
        return transport.gitStatus(runner, token)
    }

    suspend fun gitDiff(runnerId: String, runId: String? = null): Result<RunDiffSummary> {
        val (runner, token) = resolveActiveRunner(runnerId).getOrElse { return Result.failure(it) }
        val caps = ensureCapabilities(runner, token).getOrElse { return Result.failure(it) }
        if (!caps.supportsDiff) {
            return Result.failure(RunnerError.UnsupportedCapability("diff", caps.adapterId))
        }
        return transport.gitDiff(runner, token, runId)
    }

    suspend fun runTests(runnerId: String, command: String): Result<TestRunSummary> {
        val (runner, token) = resolveActiveRunner(runnerId).getOrElse { return Result.failure(it) }
        val caps = ensureCapabilities(runner, token).getOrElse { return Result.failure(it) }
        if (!caps.supportsTests) {
            return Result.failure(RunnerError.UnsupportedCapability("tests", caps.adapterId))
        }
        return transport.runTests(runner, token, RunTestsRequest(command = command, workspaceId = runner.workspaceId))
    }

    suspend fun revokeRunner(runnerId: String) {
        val runner = currentSettings().runners.firstOrNull { it.id == runnerId }
        if (runner != null && runner.credentialId.isNotBlank()) {
            deleteToken(runner.credentialId)
        }
        revokeInStore(runnerId)
        _capabilitiesByRunner.value = _capabilitiesByRunner.value - runnerId
    }

    private suspend fun resolveActiveRunner(runnerId: String): Result<Pair<DesktopRunnerConfig, String>> {
        val settings = currentSettings()
        if (!settings.enabled) return Result.failure(RunnerError.Layer2Disabled())
        val runner = settings.runners.firstOrNull { it.id == runnerId }
            ?: return Result.failure(RunnerError.RunnerNotFound(runnerId))
        if (runner.revoked) return Result.failure(RunnerError.RunnerRevoked(runner.id))
        val token = readToken(runner.credentialId)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(RunnerError.MissingCredential(runner.id))
        return Result.success(runner to token)
    }

    private suspend fun ensureCapabilities(
        runner: DesktopRunnerConfig,
        token: String,
    ): Result<AcpCapabilities> {
        _capabilitiesByRunner.value[runner.id]?.let { return Result.success(it) }
        val negotiated = transport.handshake(runner, token).fold(
            onSuccess = { AcpCapabilityNegotiator.negotiate(it) },
            onFailure = { Result.failure(it) },
        )
        negotiated.onSuccess { caps ->
            _capabilitiesByRunner.value = _capabilitiesByRunner.value + (runner.id to caps)
        }
        return negotiated
    }

    private suspend fun upsertRecord(record: RunnerRunRecord) {
        stateMutex.withLock {
            val next = (_sessions.value.filterNot { it.runId == record.runId } + record)
                .takeLast(MAX_PERSISTED_SESSIONS)
            _sessions.value = next
            store.save(next)
        }
    }

    private fun applyBatch(current: RunnerRunRecord, batch: RunnerEventBatch): RunnerRunRecord {
        var next = current
        val output = StringBuilder(current.outputLog)
        batch.events
            .filter { it.seq > current.lastSeq }
            .sortedBy { it.seq }
            .forEach { event ->
                next = when (event) {
                    is RunnerEvent.PlanUpdated -> next.copy(planSteps = event.steps)
                    is RunnerEvent.ApprovalRequested -> next.copy(pendingApproval = event.approval)
                    is RunnerEvent.DiffUpdated -> next.copy(diff = event.diff)
                    is RunnerEvent.TestResultUpdated -> next.copy(testResult = event.summary)
                    is RunnerEvent.OutputChunk -> {
                        output.append(event.text)
                        next.copy(outputLog = clampOutput(output.toString()))
                    }
                    is RunnerEvent.StopRequested -> next.copy(stopping = true)
                    is RunnerEvent.Terminal -> next.copy(
                        stopping = false,
                        pendingApproval = null,
                        terminalStatus = event.status,
                        exitCode = event.exitCode,
                        terminalMessage = event.message,
                    )
                }
            }
        val maxCursor = maxOf(current.lastSeq, batch.nextCursor, batch.events.maxOfOrNull { it.seq } ?: 0L)
        return next.copy(lastSeq = maxCursor)
    }

    private fun applySnapshot(current: RunnerRunRecord, snapshot: RunnerRunSnapshot): RunnerRunRecord =
        current.copy(
            lastSeq = maxOf(current.lastSeq, snapshot.lastSeq),
            planSteps = snapshot.planSteps.ifEmpty { current.planSteps },
            pendingApproval = snapshot.pendingApproval,
            diff = snapshot.diff ?: current.diff,
            testResult = snapshot.testResult ?: current.testResult,
            stopping = if (snapshot.terminalStatus != null) false else current.stopping,
            terminalStatus = snapshot.terminalStatus ?: current.terminalStatus,
            exitCode = snapshot.exitCode ?: current.exitCode,
            outputLog = if (snapshot.outputTail.isNotBlank()) clampOutput(snapshot.outputTail) else current.outputLog,
        )

    private fun clampOutput(text: String): String =
        if (text.length <= MAX_OUTPUT_CHARS) text else text.takeLast(MAX_OUTPUT_CHARS)

    private companion object {
        const val MAX_PERSISTED_SESSIONS = 40
        const val MAX_OUTPUT_CHARS = 32 * 1024
    }
}
