package com.niro.chat.remote

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Transport boundary to the user-managed desktop runner daemon. */
interface RunnerTransport {
    suspend fun handshake(runner: DesktopRunnerConfig, token: String): Result<AcpCapabilities>

    suspend fun startRun(
        runner: DesktopRunnerConfig,
        token: String,
        request: RunnerSessionStartRequest,
    ): Result<RunnerSessionStartResponse>

    suspend fun pollEvents(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
        afterSeq: Long,
    ): Result<RunnerEventBatch>

    suspend fun fetchSnapshot(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
    ): Result<RunnerRunSnapshot>

    suspend fun respondApproval(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
        request: ApprovalDecisionRequest,
    ): Result<Unit>

    suspend fun requestStop(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
    ): Result<Unit>

    suspend fun gitStatus(runner: DesktopRunnerConfig, token: String): Result<GitWorkspaceStatus>

    suspend fun gitDiff(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String? = null,
    ): Result<RunDiffSummary>

    suspend fun runTests(
        runner: DesktopRunnerConfig,
        token: String,
        request: RunTestsRequest,
    ): Result<TestRunSummary>
}

/**
 * HTTP/JSON client against a pinned runner daemon endpoint.
 *
 * Every response MUST present an `X-Niro-Host-Fingerprint` header matching
 * [DesktopRunnerConfig.pinnedFingerprint] in constant time before any response payload is parsed.
 */
class HttpRunnerTransport(
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) : RunnerTransport {

    override suspend fun handshake(runner: DesktopRunnerConfig, token: String): Result<AcpCapabilities> =
        executeJson<AcpCapabilities>(runner, token, "GET", "/v1/acp/capabilities").flatMapSuccess { caps ->
            AcpCapabilityNegotiator.negotiate(caps)
        }

    override suspend fun startRun(
        runner: DesktopRunnerConfig,
        token: String,
        request: RunnerSessionStartRequest,
    ): Result<RunnerSessionStartResponse> = executeJson(
        runner = runner,
        token = token,
        method = "POST",
        path = "/v1/runs",
        body = json.encodeToString(request),
    )

    override suspend fun pollEvents(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
        afterSeq: Long,
    ): Result<RunnerEventBatch> = executeJson(
        runner = runner,
        token = token,
        method = "GET",
        path = "/v1/runs/${encodeSegment(runId)}/events?after=$afterSeq",
        runIdForErrors = runId,
        cursorForErrors = afterSeq,
    )

    override suspend fun fetchSnapshot(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
    ): Result<RunnerRunSnapshot> = executeJson(
        runner = runner,
        token = token,
        method = "GET",
        path = "/v1/runs/${encodeSegment(runId)}/snapshot",
        runIdForErrors = runId,
    )

    override suspend fun respondApproval(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
        request: ApprovalDecisionRequest,
    ): Result<Unit> = executeUnit(
        runner = runner,
        token = token,
        method = "POST",
        path = "/v1/runs/${encodeSegment(runId)}/approval",
        body = json.encodeToString(request),
        runIdForErrors = runId,
    )

    override suspend fun requestStop(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String,
    ): Result<Unit> = executeUnit(
        runner = runner,
        token = token,
        method = "POST",
        path = "/v1/runs/${encodeSegment(runId)}/stop",
        body = "{}",
        runIdForErrors = runId,
    )

    override suspend fun gitStatus(runner: DesktopRunnerConfig, token: String): Result<GitWorkspaceStatus> =
        executeJson(runner, token, "GET", "/v1/workspace/git/status")

    override suspend fun gitDiff(
        runner: DesktopRunnerConfig,
        token: String,
        runId: String?,
    ): Result<RunDiffSummary> {
        val query = runId?.takeIf { it.isNotBlank() }?.let { "?runId=${encodeSegment(it)}" }.orEmpty()
        return executeJson(runner, token, "GET", "/v1/workspace/git/diff$query")
    }

    override suspend fun runTests(
        runner: DesktopRunnerConfig,
        token: String,
        request: RunTestsRequest,
    ): Result<TestRunSummary> = executeJson(
        runner = runner,
        token = token,
        method = "POST",
        path = "/v1/workspace/tests",
        body = json.encodeToString(request),
    )

    private suspend inline fun <reified T> executeJson(
        runner: DesktopRunnerConfig,
        token: String,
        method: String,
        path: String,
        body: String? = null,
        runIdForErrors: String? = null,
        cursorForErrors: Long = 0L,
    ): Result<T> = requestRaw(runner, token, method, path, body, runIdForErrors, cursorForErrors).mapCatching { text ->
        json.decodeFromString<T>(text)
    }

    private suspend fun executeUnit(
        runner: DesktopRunnerConfig,
        token: String,
        method: String,
        path: String,
        body: String? = null,
        runIdForErrors: String? = null,
    ): Result<Unit> = requestRaw(runner, token, method, path, body, runIdForErrors, 0L).map { }

    private suspend fun requestRaw(
        runner: DesktopRunnerConfig,
        token: String,
        method: String,
        path: String,
        body: String?,
        runIdForErrors: String?,
        cursorForErrors: Long,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            RunnerPairingPolicy.validate(runner)?.let { reason ->
                throw RunnerError.TransportFailure(reason)
            }
            if (runner.revoked) throw RunnerError.RunnerRevoked(runner.id)
            if (token.isBlank()) throw RunnerError.MissingCredential(runner.id)

            val base = runner.endpointUrl.trim().trimEnd('/')
            val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("X-Niro-Workspace-Id", runner.workspaceId)
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            try {
                if (body != null) {
                    conn.outputStream.use { out ->
                        out.write(body.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                val code = conn.responseCode
                val presentedFp = conn.getHeaderField(HEADER_FINGERPRINT)
                if (presentedFp.isNullOrBlank() ||
                    !RunnerPairingPolicy.constantTimeEquals(runner.pinnedFingerprint, presentedFp)
                ) {
                    throw RunnerError.FingerprintMismatch(runner.pinnedFingerprint, presentedFp)
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val payload = stream?.let { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
                if (code in 200..299) {
                    return@runCatching payload
                }
                val parsed = runCatching { json.decodeFromString<RunnerErrorPayload>(payload) }.getOrNull()
                when {
                    code == 410 && runIdForErrors != null ->
                        throw RunnerError.CursorExpired(runIdForErrors, cursorForErrors)
                    code == 403 && parsed?.code == CODE_WORKSPACE_REVOKED ->
                        throw RunnerError.WorkspaceRevoked(runner.workspaceId)
                    else -> throw RunnerError.TransportFailure(
                        parsed?.message?.takeIf { it.isNotBlank() } ?: "Runner returned HTTP $code",
                    )
                }
            } finally {
                conn.disconnect()
            }
        }.recoverCatching { failure ->
            if (failure is RunnerError) throw failure
            throw RunnerError.TransportFailure(failure.message ?: failure::class.java.simpleName)
        }
    }

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String = input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw RunnerError.TransportFailure("Runner response exceeded $maxBytes bytes.")
            }
            out.write(buf, 0, read)
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private inline fun <T, R> Result<T>.flatMapSuccess(transform: (T) -> Result<R>): Result<R> =
        fold(onSuccess = { transform(it) }, onFailure = { Result.failure(it) })

    companion object {
        const val HEADER_FINGERPRINT = "X-Niro-Host-Fingerprint"
        const val CODE_WORKSPACE_REVOKED = "WORKSPACE_REVOKED"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    }
}
