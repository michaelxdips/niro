package com.niro.chat.remote

import com.niro.chat.tools.DesktopRunnerToolBridge
import com.niro.chat.tools.RemoteToolSync
import com.niro.core.tools.AutonomyMode
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolGrant
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave3X03ReattachAndReviewTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun runnerConfig(
        id: String = "runner-1",
        adapterKind: RunnerAdapterKind = RunnerAdapterKind.OPENCODE_ACP,
        revoked: Boolean = false,
    ) = DesktopRunnerConfig(
        id = id,
        displayName = "Dev Workstation",
        endpointUrl = "http://100.64.0.10:8787",
        pinnedFingerprint = "SHA256:hostpin123",
        credentialId = "cred-$id",
        workspaceId = "ws-niro",
        workspaceRoot = "/workspace/niro",
        adapterKind = adapterKind,
        revoked = revoked,
    )

    @Test
    fun fullX03LifecycleSubmissionIdempotencyReconnectAcrossRestartAndTerminalReview() = runTest {
        val transport = FakeRunnerTransport()
        val sessionFile = File(folder.root, "runner-sessions.json")
        var settings = Layer2Settings(enabled = true, runners = listOf(runnerConfig()))
        val tokens = mutableMapOf("cred-runner-1" to "pair-token-1")

        val manager1 = DesktopRunnerManager(
            currentSettings = { settings },
            readToken = { tokens[it] },
            deleteToken = { tokens.remove(it) },
            transport = transport,
            sessionFile = sessionFile,
        )

        // Step 1: Start run and verify idempotency on repeated submissionId.
        val started = manager1.startRun("runner-1", "sub-1", "Fix failing parser and run tests").getOrThrow()
        val duplicateSubmit = manager1.startRun("runner-1", "sub-1", "Fix failing parser and run tests").getOrThrow()
        assertEquals(started.runId, duplicateSubmit.runId)
        assertEquals(1, transport.startCalls.get())
        assertEquals(listOf("Inspect failing parser", "Patch edge case", "Run unit tests"), duplicateSubmit.planSteps)
        assertEquals("ap-1", duplicateSubmit.pendingApproval?.approvalId)

        // Disconnect #1 before approval: simulate fresh process loading persisted runner-sessions.json.
        val manager2 = DesktopRunnerManager(
            currentSettings = { settings },
            readToken = { tokens[it] },
            deleteToken = { tokens.remove(it) },
            transport = transport,
            sessionFile = sessionFile,
        )
        val reloaded = manager2.sessions.value.first { it.runId == started.runId }
        assertEquals("ap-1", reloaded.pendingApproval?.approvalId)

        // Emit additional output chunk before approval and reattach via cursor replay.
        transport.pushEvent(
            started.runId,
            RunnerEvent.OutputChunk(seq = 3L, runId = started.runId, text = "Applying patch...\n"),
        )
        val afterCursorReplay = manager2.reattach(started.runId).getOrThrow()
        assertEquals(3L, afterCursorReplay.lastSeq)
        assertEquals("Applying patch...\n", afterCursorReplay.outputLog)
        // Reattaching again with no new events does NOT duplicate outputLog.
        val afterNoOpReplay = manager2.reattach(started.runId).getOrThrow()
        assertEquals("Applying patch...\n", afterNoOpReplay.outputLog)

        // Approve on mobile -> daemon emits diff, test summary, and terminal completion.
        transport.onApprove = { runId ->
            transport.pushEvent(
                runId,
                RunnerEvent.DiffUpdated(
                    seq = 4L,
                    runId = runId,
                    diff = RunDiffSummary(
                        branch = "niro/fix-parser",
                        baseRef = "main",
                        files = listOf(DiffFileChange("Parser.kt", "modified", additions = 12, deletions = 3, hunkPreview = "@@ -10,3 +10,12 @@")),
                    ),
                ),
            )
            transport.pushEvent(
                runId,
                RunnerEvent.TestResultUpdated(
                    seq = 5L,
                    runId = runId,
                    summary = TestRunSummary(
                        command = "./gradlew test",
                        exitCode = 0,
                        passed = 42,
                        failed = 0,
                        skipped = 0,
                        durationMs = 1850L,
                    ),
                ),
            )
            transport.pushEvent(
                runId,
                RunnerEvent.Terminal(seq = 6L, runId = runId, status = RunnerTerminalStatus.COMPLETED, exitCode = 0),
            )
        }
        val completed = manager2.respondApproval(started.runId, "ap-1", approved = true).getOrThrow()
        assertNull(completed.pendingApproval)
        assertEquals(RunnerTerminalStatus.COMPLETED, completed.terminalStatus)
        assertEquals(0, completed.exitCode)
        assertEquals("niro/fix-parser", completed.diff?.branch)
        assertEquals(42, completed.testResult?.passed)

        // Disconnect #2: Simulate expired cursor -> snapshot fallback preserves diff & tests cleanly.
        transport.expireCursorOnNextPoll = true
        val afterSnapshot = manager2.reattach(started.runId).getOrThrow()
        assertEquals(RunnerTerminalStatus.COMPLETED, afterSnapshot.terminalStatus)
        assertEquals(42, afterSnapshot.testResult?.passed)
        assertEquals("Parser.kt", afterSnapshot.diff?.files?.single()?.path)
    }

    @Test
    fun stopRemainsInProgressUntilDaemonConfirmsTerminalAndHonorsRevocationAndCapabilities() = runTest {
        val transport = FakeRunnerTransport().apply {
            capabilities = AcpCapabilities(
                adapterId = "minimax-acp",
                adapterVersion = "0.9.1",
                protocolVersion = "1.0",
                supportsPlan = true,
                supportsDiff = true,
                supportsTests = false,
                supportsWorktree = false,
                supportsStop = true,
                supportsCursorReplay = true,
            )
        }
        val sessionFile = File(folder.root, "runner-sessions.json")
        var settings = Layer2Settings(
            enabled = true,
            runners = listOf(runnerConfig(adapterKind = RunnerAdapterKind.MINIMAX_ACP)),
        )
        val tokens = mutableMapOf("cred-runner-1" to "pair-token-1")
        val revokedIds = mutableListOf<String>()

        val manager = DesktopRunnerManager(
            currentSettings = { settings },
            readToken = { tokens[it] },
            deleteToken = { tokens.remove(it) },
            transport = transport,
            sessionFile = sessionFile,
            revokeInStore = { id ->
                revokedIds += id
                settings = settings.copy(runners = settings.runners.map { if (it.id == id) it.copy(revoked = true) else it })
            },
        )

        // Partial capability refusal for MiniMax ACP (no tests / no worktree).
        val unsupportedTests = manager.runTests("runner-1", "./gradlew test").exceptionOrNull()
        assertTrue(unsupportedTests is RunnerError.UnsupportedCapability)
        val unsupportedWorktree = manager.startRun("runner-1", "sub-wt", "Work in branch", worktreeBranch = "feat/x").exceptionOrNull()
        assertTrue(unsupportedWorktree is RunnerError.UnsupportedCapability)

        // Start a normal run and verify honest Stop state machine.
        val active = manager.startRun("runner-1", "sub-stop", "Long task").getOrThrow()
        val afterStopReq = manager.requestStop(active.runId).getOrThrow()
        assertTrue("Stop must stay stopping while daemon has not reached terminal", afterStopReq.stopping)
        assertNull("Client must not fabricate CANCELLED before daemon confirms", afterStopReq.terminalStatus)

        transport.pushEvent(
            active.runId,
            RunnerEvent.Terminal(seq = 4L, runId = active.runId, status = RunnerTerminalStatus.CANCELLED, exitCode = 130),
        )
        val afterDaemonCancel = manager.reattach(active.runId).getOrThrow()
        assertFalse(afterDaemonCancel.stopping)
        assertEquals(RunnerTerminalStatus.CANCELLED, afterDaemonCancel.terminalStatus)

        // Revoking runner wipes token and refuses further operations.
        manager.revokeRunner("runner-1")
        assertTrue("runner-1" in revokedIds)
        assertFalse(tokens.containsKey("cred-runner-1"))
        val afterRevoke = manager.startRun("runner-1", "sub-after", "Should fail").exceptionOrNull()
        assertTrue(afterRevoke is RunnerError.RunnerRevoked || afterRevoke is RunnerError.MissingCredential)
    }

    @Test
    fun remoteToolSyncRegistersRunnerToolsOnlyWhenEnabledAndAlwaysConfirmsMutations() {
        val registry = ToolRegistry()
        val sync = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = false,
            termuxInstalled = { false },
            runner = { _, _, _ -> Result.success("ok") },
            runnerBridge = object : DesktopRunnerToolBridge {
                override suspend fun status(runnerId: String?): Result<String> = Result.success("clean")
                override suspend fun diff(runnerId: String?, runId: String?): Result<String> = Result.success("diff")
                override suspend fun startSession(runnerId: String?, prompt: String, worktreeBranch: String?): Result<String> =
                    Result.success("run-1")
                override suspend fun runTests(runnerId: String?, command: String): Result<String> = Result.success("ok")
            },
        )

        // Layer 2 OFF -> zero runner tools registered.
        sync.apply(Layer2Settings(enabled = false, runners = listOf(runnerConfig())))
        assertFalse(registry.names().contains("runner_status"))
        assertFalse(registry.names().contains("runner_start_session"))

        // Layer 2 ON with active pinned runner -> registers all 4 runner tools.
        sync.apply(Layer2Settings(enabled = true, runners = listOf(runnerConfig())))
        assertTrue(registry.names().contains("runner_status"))
        assertTrue(registry.names().contains("runner_diff"))
        assertTrue(registry.names().contains("runner_start_session"))
        assertTrue(registry.names().contains("runner_run_tests"))

        // Always-confirm tools remain ToolTier.CONFIRM even under TRUST_WORKSPACE or grant!
        val auth = DenyFirstAuthorization(
            mode = { AutonomyMode.TRUST_WORKSPACE },
            grants = {
                listOf(
                    ToolGrant("runner_start_session", PermissionScope.ALWAYS),
                    ToolGrant("runner_run_tests", PermissionScope.ALWAYS),
                )
            },
        )
        assertEquals(ToolTier.CONFIRM, auth.decide("runner_start_session", """{"prompt":"edit code"}"""))
        assertEquals(ToolTier.CONFIRM, auth.decide("runner_run_tests", """{"command":"./gradlew test"}"""))

        // Revoked runner removes runner tools cleanly.
        sync.apply(Layer2Settings(enabled = true, runners = listOf(runnerConfig(revoked = true))))
        assertFalse(registry.names().contains("runner_status"))
        assertFalse(registry.names().contains("runner_run_tests"))
    }

    private class FakeRunnerTransport : RunnerTransport {
        val startCalls = AtomicInteger(0)
        var expireCursorOnNextPoll = false
        var capabilities = AcpCapabilities(
            adapterId = "opencode-acp",
            adapterVersion = "1.2.0",
            protocolVersion = "1.0",
            supportsPlan = true,
            supportsDiff = true,
            supportsTests = true,
            supportsWorktree = true,
            supportsStop = true,
            supportsCursorReplay = true,
        )
        var onApprove: ((String) -> Unit)? = null

        private val bySubmission = linkedMapOf<String, String>()
        private val eventsByRun = linkedMapOf<String, MutableList<RunnerEvent>>()

        fun pushEvent(runId: String, event: RunnerEvent) {
            eventsByRun.getOrPut(runId) { mutableListOf() }.add(event)
        }

        override suspend fun handshake(runner: DesktopRunnerConfig, token: String): Result<AcpCapabilities> =
            Result.success(capabilities)

        override suspend fun startRun(
            runner: DesktopRunnerConfig,
            token: String,
            request: RunnerSessionStartRequest,
        ): Result<RunnerSessionStartResponse> {
            startCalls.incrementAndGet()
            val runId = bySubmission.getOrPut(request.submissionId) { "run-${bySubmission.size + 1}" }
            eventsByRun.getOrPut(runId) {
                mutableListOf(
                    RunnerEvent.PlanUpdated(seq = 1L, runId = runId, steps = listOf("Inspect failing parser", "Patch edge case", "Run unit tests")),
                    RunnerEvent.ApprovalRequested(
                        seq = 2L,
                        runId = runId,
                        approval = RunnerPendingApproval("ap-1", "Apply patch to Parser.kt and run tests", "git apply && ./gradlew test"),
                    ),
                )
            }
            return Result.success(RunnerSessionStartResponse(runId = runId, submissionId = request.submissionId, seq = 2L))
        }

        override suspend fun pollEvents(
            runner: DesktopRunnerConfig,
            token: String,
            runId: String,
            afterSeq: Long,
        ): Result<RunnerEventBatch> {
            if (expireCursorOnNextPoll) {
                expireCursorOnNextPoll = false
                return Result.failure(RunnerError.CursorExpired(runId, afterSeq))
            }
            val list = eventsByRun[runId].orEmpty().filter { it.seq > afterSeq }
            val next = list.maxOfOrNull { it.seq } ?: afterSeq
            return Result.success(RunnerEventBatch(events = list, nextCursor = next))
        }

        override suspend fun fetchSnapshot(
            runner: DesktopRunnerConfig,
            token: String,
            runId: String,
        ): Result<RunnerRunSnapshot> {
            val all = eventsByRun[runId].orEmpty()
            val diff = all.filterIsInstance<RunnerEvent.DiffUpdated>().lastOrNull()?.diff
            val tests = all.filterIsInstance<RunnerEvent.TestResultUpdated>().lastOrNull()?.summary
            val term = all.filterIsInstance<RunnerEvent.Terminal>().lastOrNull()
            return Result.success(
                RunnerRunSnapshot(
                    runId = runId,
                    submissionId = bySubmission.entries.first { it.value == runId }.key,
                    workspaceId = runner.workspaceId,
                    lastSeq = all.maxOfOrNull { it.seq } ?: 0L,
                    planSteps = all.filterIsInstance<RunnerEvent.PlanUpdated>().lastOrNull()?.steps.orEmpty(),
                    pendingApproval = null,
                    diff = diff,
                    testResult = tests,
                    terminalStatus = term?.status,
                    exitCode = term?.exitCode,
                    outputTail = all.filterIsInstance<RunnerEvent.OutputChunk>().joinToString("") { it.text },
                ),
            )
        }

        override suspend fun respondApproval(
            runner: DesktopRunnerConfig,
            token: String,
            runId: String,
            request: ApprovalDecisionRequest,
        ): Result<Unit> {
            if (request.approved) onApprove?.invoke(runId)
            return Result.success(Unit)
        }

        override suspend fun requestStop(runner: DesktopRunnerConfig, token: String, runId: String): Result<Unit> {
            val nextSeq = (eventsByRun[runId].orEmpty().maxOfOrNull { it.seq } ?: 0L) + 1L
            pushEvent(runId, RunnerEvent.StopRequested(seq = nextSeq, runId = runId))
            return Result.success(Unit)
        }

        override suspend fun gitStatus(runner: DesktopRunnerConfig, token: String): Result<GitWorkspaceStatus> =
            Result.success(GitWorkspaceStatus("main", runner.workspaceRoot, emptyList()))

        override suspend fun gitDiff(runner: DesktopRunnerConfig, token: String, runId: String?): Result<RunDiffSummary> =
            Result.success(RunDiffSummary("main", "HEAD", emptyList()))

        override suspend fun runTests(runner: DesktopRunnerConfig, token: String, request: RunTestsRequest): Result<TestRunSummary> =
            Result.success(TestRunSummary(request.command, exitCode = 0, passed = 1, failed = 0, skipped = 0, durationMs = 100L))
    }
}
