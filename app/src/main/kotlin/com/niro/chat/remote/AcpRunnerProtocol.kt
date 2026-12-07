package com.niro.chat.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Effective capability subset advertised by a daemon ACP adapter at handshake time. */
@Serializable
data class AcpCapabilities(
    val adapterId: String,
    val adapterVersion: String,
    val protocolVersion: String,
    val supportsPlan: Boolean = true,
    val supportsDiff: Boolean = true,
    val supportsTests: Boolean = true,
    val supportsWorktree: Boolean = false,
    val supportsStop: Boolean = true,
    val supportsCursorReplay: Boolean = true,
)

/** Explicit typed failure hierarchy for desktop runner pairing, protocol, and transport. */
sealed class RunnerError(message: String) : IllegalStateException(message) {
    class Layer2Disabled : RunnerError("Desktop runner execution is disabled in Settings.")
    class RunnerNotFound(runnerId: String) : RunnerError("Desktop runner '$runnerId' was not found.")
    class RunnerRevoked(runnerId: String) : RunnerError("Desktop runner '$runnerId' has been revoked.")
    class WorkspaceRevoked(workspaceId: String) : RunnerError("Workspace '$workspaceId' access was revoked by the runner.")
    class FingerprintMismatch(expected: String, actual: String?) :
        RunnerError("Runner host fingerprint mismatch (expected=$expected, actual=${actual ?: "missing"}). Refusing connection.")
    class IncompatibleAdapterVersion(foundVersion: String) :
        RunnerError("Incompatible ACP protocol version '$foundVersion'; this client supports v${AcpCapabilityNegotiator.SUPPORTED_MAJOR}.")
    class CursorExpired(runId: String, cursor: Long) :
        RunnerError("Event cursor $cursor expired for run '$runId'; falling back to snapshot.")
    class UnsupportedCapability(capability: String, adapterId: String) :
        RunnerError("Adapter '$adapterId' does not support '$capability'.")
    class MissingCredential(runnerId: String) :
        RunnerError("No pairing token is stored for runner '$runnerId'.")
    class TransportFailure(reason: String) : RunnerError(reason)
}

object AcpCapabilityNegotiator {

    const val SUPPORTED_MAJOR: Int = 1

    fun negotiate(caps: AcpCapabilities): Result<AcpCapabilities> {
        if (caps.adapterId.isBlank()) {
            return Result.failure(RunnerError.IncompatibleAdapterVersion("blank adapterId"))
        }
        val major = caps.protocolVersion.trim().substringBefore('.').toIntOrNull()
        if (major != SUPPORTED_MAJOR) {
            return Result.failure(RunnerError.IncompatibleAdapterVersion(caps.protocolVersion))
        }
        return Result.success(caps)
    }
}

@Serializable
enum class RunnerTerminalStatus {
    COMPLETED,
    FAILED,
    CANCELLED,
    WORKSPACE_REVOKED,
}

@Serializable
data class DiffFileChange(
    val path: String,
    val status: String,
    val additions: Int,
    val deletions: Int,
    val hunkPreview: String = "",
)

@Serializable
data class RunDiffSummary(
    val branch: String,
    val baseRef: String,
    val files: List<DiffFileChange>,
    val truncated: Boolean = false,
)

@Serializable
data class TestCaseDiagnostic(
    val name: String,
    val file: String,
    val line: Int? = null,
    val message: String,
)

@Serializable
data class TestRunSummary(
    val command: String,
    val exitCode: Int,
    val passed: Int,
    val failed: Int,
    val skipped: Int,
    val durationMs: Long,
    val diagnostics: List<TestCaseDiagnostic> = emptyList(),
)

@Serializable
data class GitWorkspaceStatus(
    val branch: String,
    val worktreePath: String,
    val dirtyFiles: List<String>,
    val ahead: Int = 0,
    val behind: Int = 0,
)

@Serializable
data class RunnerPendingApproval(
    val approvalId: String,
    val summary: String,
    val command: String,
    val effect: String = "EXTERNAL",
)

@Serializable
data class RunnerSessionStartRequest(
    val submissionId: String,
    val workspaceId: String,
    val prompt: String,
    val adapterKind: RunnerAdapterKind,
    val worktreeBranch: String? = null,
)

@Serializable
data class RunnerSessionStartResponse(
    val runId: String,
    val submissionId: String,
    val seq: Long = 0L,
)

@Serializable
data class ApprovalDecisionRequest(
    val approvalId: String,
    val approved: Boolean,
)

@Serializable
data class RunTestsRequest(
    val command: String,
    val workspaceId: String,
)

@Serializable
data class RunnerErrorPayload(
    val code: String = "",
    val message: String = "",
)

@Serializable
sealed class RunnerEvent {
    abstract val seq: Long
    abstract val runId: String

    @Serializable
    @SerialName("plan_updated")
    data class PlanUpdated(
        override val seq: Long,
        override val runId: String,
        val steps: List<String>,
    ) : RunnerEvent()

    @Serializable
    @SerialName("approval_requested")
    data class ApprovalRequested(
        override val seq: Long,
        override val runId: String,
        val approval: RunnerPendingApproval,
    ) : RunnerEvent()

    @Serializable
    @SerialName("diff_updated")
    data class DiffUpdated(
        override val seq: Long,
        override val runId: String,
        val diff: RunDiffSummary,
    ) : RunnerEvent()

    @Serializable
    @SerialName("test_result_updated")
    data class TestResultUpdated(
        override val seq: Long,
        override val runId: String,
        val summary: TestRunSummary,
    ) : RunnerEvent()

    @Serializable
    @SerialName("output_chunk")
    data class OutputChunk(
        override val seq: Long,
        override val runId: String,
        val text: String,
    ) : RunnerEvent()

    @Serializable
    @SerialName("stop_requested")
    data class StopRequested(
        override val seq: Long,
        override val runId: String,
    ) : RunnerEvent()

    @Serializable
    @SerialName("terminal")
    data class Terminal(
        override val seq: Long,
        override val runId: String,
        val status: RunnerTerminalStatus,
        val exitCode: Int? = null,
        val message: String? = null,
    ) : RunnerEvent()
}

@Serializable
data class RunnerEventBatch(
    val events: List<RunnerEvent>,
    val nextCursor: Long,
    val cursorExpired: Boolean = false,
)

@Serializable
data class RunnerRunSnapshot(
    val runId: String,
    val submissionId: String,
    val workspaceId: String,
    val lastSeq: Long,
    val planSteps: List<String> = emptyList(),
    val pendingApproval: RunnerPendingApproval? = null,
    val diff: RunDiffSummary? = null,
    val testResult: TestRunSummary? = null,
    val terminalStatus: RunnerTerminalStatus? = null,
    val exitCode: Int? = null,
    val outputTail: String = "",
)
