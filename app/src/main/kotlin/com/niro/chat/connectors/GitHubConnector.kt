package com.niro.chat.connectors

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class GitHubDeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int,
)

sealed interface GitHubPollOutcome {
    data object Pending : GitHubPollOutcome
    data class SlowDown(val nextIntervalSeconds: Int) : GitHubPollOutcome
    data class Authorized(val accessToken: String) : GitHubPollOutcome
    data class Denied(val reason: String) : GitHubPollOutcome
}

data class GitHubDraftProposal(
    val repo: String,
    val title: String,
    val body: String,
    val requiresUserConfirmation: Boolean = true,
)

interface GitHubHttpPort {
    suspend fun requestDeviceCode(clientId: String, scope: String): Result<GitHubDeviceCodeResponse>
    suspend fun pollDeviceToken(clientId: String, deviceCode: String): Result<GitHubPollOutcome>
    suspend fun getRepoFile(token: String, repo: String, path: String): Result<String>
}

class HttpGitHubPort : GitHubHttpPort {

    override suspend fun requestDeviceCode(clientId: String, scope: String): Result<GitHubDeviceCodeResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = "client_id=${enc(clientId)}&scope=${enc(scope)}"
                val text = postForm("https://github.com/login/device/code", payload)
                val obj = Json.parseToJsonElement(text).jsonObject
                GitHubDeviceCodeResponse(
                    deviceCode = obj["device_code"]?.jsonPrimitive?.content ?: error("missing device_code"),
                    userCode = obj["user_code"]?.jsonPrimitive?.content ?: error("missing user_code"),
                    verificationUri = obj["verification_uri"]?.jsonPrimitive?.content ?: "https://github.com/login/device",
                    expiresInSeconds = (obj["expires_in"] as? JsonPrimitive)?.intOrNull ?: 900,
                    intervalSeconds = (obj["interval"] as? JsonPrimitive)?.intOrNull ?: 5,
                )
            }
        }

    override suspend fun pollDeviceToken(clientId: String, deviceCode: String): Result<GitHubPollOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = "client_id=${enc(clientId)}&device_code=${enc(deviceCode)}&grant_type=${enc("urn:ietf:params:oauth:grant-type:device_code")}"
                val text = postForm("https://github.com/login/oauth/access_token", payload)
                val obj = Json.parseToJsonElement(text).jsonObject
                val token = obj["access_token"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                if (token != null) return@runCatching GitHubPollOutcome.Authorized(token)
                val err = obj["error"]?.jsonPrimitive?.content.orEmpty()
                when (err) {
                    "authorization_pending" -> GitHubPollOutcome.Pending
                    "slow_down" -> GitHubPollOutcome.SlowDown((obj["interval"] as? JsonPrimitive)?.intOrNull ?: 10)
                    else -> GitHubPollOutcome.Denied(err.ifBlank { "authorization_failed" })
                }
            }
        }

    override suspend fun getRepoFile(token: String, repo: String, path: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanRepo = repo.trim().trim('/')
                val cleanPath = path.trim().trimStart('/')
                val conn = (URL("https://api.github.com/repos/$cleanRepo/contents/$cleanPath").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                try {
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        throw ConnectorError.TransportFailure("GitHub API returned HTTP $code")
                    }
                    val obj = Json.parseToJsonElement(body).jsonObject
                    val encoded = obj["content"]?.jsonPrimitive?.content?.replace("\n", "").orEmpty()
                    if (encoded.isNotBlank() && obj["encoding"]?.jsonPrimitive?.content == "base64") {
                        String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
                    } else {
                        body
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }

    private fun postForm(url: String, body: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw ConnectorError.TransportFailure("GitHub auth returned HTTP $code")
            }
            text
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

/**
 * GitHub App / Device Flow connector scoped to explicit user-selected `owner/repo` entries.
 * Tokens live strictly in [saveToken]/[readToken] (Keystore), never in [ConnectorCatalogStore].
 */
class GitHubDeviceFlowConnector(
    private val clientId: String,
    private val catalog: ConnectorCatalogStore,
    private val readToken: (credentialId: String) -> String?,
    private val saveToken: (credentialId: String, token: String) -> Unit,
    private val deleteToken: (credentialId: String) -> Unit,
    private val http: GitHubHttpPort = HttpGitHubPort(),
) {

    fun isConnected(): Boolean {
        val state = catalog.read()
        return !state.githubRevoked && state.githubAllowedRepos.isNotEmpty() && !readToken(CREDENTIAL_ID).isNullOrBlank()
    }

    suspend fun startDeviceFlow(
        allowedRepos: Set<String>,
        scope: String = "repo read:user",
    ): Result<GitHubDeviceCodeResponse> {
        val cleanRepos = allowedRepos.map { it.trim() }.filter { it.contains('/') }
        if (cleanRepos.isEmpty()) {
            return Result.failure(ConnectorError.InvalidInput("Select at least one owner/repo target."))
        }
        if (clientId.isBlank()) {
            return Result.failure(ConnectorError.InvalidInput("GitHub client id is required."))
        }
        catalog.update { current ->
            current.copy(githubAllowedRepos = cleanRepos, githubRevoked = false)
        }
        return http.requestDeviceCode(clientId, scope)
    }

    suspend fun pollOnce(deviceCode: String): Result<GitHubPollOutcome> {
        val outcome = http.pollDeviceToken(clientId, deviceCode).getOrElse { return Result.failure(it) }
        if (outcome is GitHubPollOutcome.Authorized) {
            saveToken(CREDENTIAL_ID, outcome.accessToken)
            catalog.recordAudit(CONNECTOR_ID, "authorize", "github", allowed = true)
        } else if (outcome is GitHubPollOutcome.Denied) {
            catalog.recordAudit(CONNECTOR_ID, "authorize", "github", allowed = false, detail = outcome.reason)
        }
        return Result.success(outcome)
    }

    suspend fun readRepoFile(repo: String, path: String): Result<String> {
        val state = catalog.read()
        if (state.githubRevoked) {
            catalog.recordAudit(CONNECTOR_ID, "read_file", "$repo/$path", allowed = false, detail = "revoked")
            return Result.failure(ConnectorError.Revoked(CONNECTOR_ID))
        }
        val cleanRepo = repo.trim()
        if (cleanRepo !in state.githubAllowedRepos) {
            catalog.recordAudit(CONNECTOR_ID, "read_file", "$repo/$path", allowed = false, detail = "repo outside allowlist")
            return Result.failure(ConnectorError.OutOfScope(CONNECTOR_ID, cleanRepo))
        }
        val token = readToken(CREDENTIAL_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(ConnectorError.NotAuthorized(CONNECTOR_ID))
        return http.getRepoFile(token, cleanRepo, path).also { res ->
            catalog.recordAudit(
                connectorId = CONNECTOR_ID,
                action = "read_file",
                target = "$cleanRepo/$path",
                allowed = res.isSuccess,
                detail = res.exceptionOrNull()?.message.orEmpty(),
            )
        }
    }

    fun proposeIssueDraft(repo: String, title: String, body: String): Result<GitHubDraftProposal> {
        val state = catalog.read()
        if (state.githubRevoked) return Result.failure(ConnectorError.Revoked(CONNECTOR_ID))
        val cleanRepo = repo.trim()
        if (cleanRepo !in state.githubAllowedRepos) {
            return Result.failure(ConnectorError.OutOfScope(CONNECTOR_ID, cleanRepo))
        }
        if (title.isBlank()) return Result.failure(ConnectorError.InvalidInput("Draft issue title is blank."))
        return Result.success(GitHubDraftProposal(repo = cleanRepo, title = title.trim(), body = body, requiresUserConfirmation = true))
    }

    fun revoke() {
        deleteToken(CREDENTIAL_ID)
        catalog.update { current ->
            current.copy(githubAllowedRepos = emptyList(), githubRevoked = true)
        }
        catalog.recordAudit(CONNECTOR_ID, "revoke", "github", allowed = true)
    }

    companion object {
        const val CONNECTOR_ID = "github"
        const val CREDENTIAL_ID = "connector_github_token"
    }
}
