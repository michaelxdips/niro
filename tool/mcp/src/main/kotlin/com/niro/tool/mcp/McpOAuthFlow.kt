package com.niro.tool.mcp

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** RFC 7636 PKCE verifier + S256 challenge pair. */
data class PkceChallenge(
    val verifier: String,
    val challenge: String,
    val method: String = "S256",
) {
    companion object {
        private val random = SecureRandom()

        fun generate(): PkceChallenge {
            val raw = ByteArray(48)
            random.nextBytes(raw)
            val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
            return challengeFor(verifier)
        }

        fun challengeFor(verifier: String): PkceChallenge {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
            return PkceChallenge(verifier = verifier, challenge = challenge, method = "S256")
        }
    }
}

enum class McpClientRegistrationMethod {
    PRE_REGISTERED,
    CIMD,
    DCR,
    NONE,
}

data class McpProtectedResourceMetadata(
    val resource: String,
    val authorizationServers: List<String>,
    val scopesSupported: List<String>,
)

data class McpAuthServerMetadata(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    val registrationEndpoint: String?,
    val clientIdMetadataDocumentSupported: Boolean,
    val codeChallengeMethodsSupported: List<String>,
)

data class McpOAuthTokenResponse(
    val accessToken: String,
    val tokenType: String,
    val expiresInSeconds: Long?,
    val refreshToken: String?,
    val scope: String?,
)

object McpOAuthDiscovery {

    fun parseProtectedResourceMetadata(jsonText: String): Result<McpProtectedResourceMetadata> = runCatching {
        val obj = Json.parseToJsonElement(jsonText).jsonObject
        val resource = obj["resource"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: error("protected resource metadata missing resource")
        val servers = (obj["authorization_servers"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
        val scopes = (obj["scopes_supported"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
        McpProtectedResourceMetadata(
            resource = resource,
            authorizationServers = servers,
            scopesSupported = scopes,
        )
    }

    fun parseAuthServerMetadata(jsonText: String): Result<McpAuthServerMetadata> = runCatching {
        val obj = Json.parseToJsonElement(jsonText).jsonObject
        val issuer = obj["issuer"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: error("authorization server metadata missing issuer")
        val authEndpoint = obj["authorization_endpoint"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: error("authorization server metadata missing authorization_endpoint")
        val tokenEndpoint = obj["token_endpoint"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: error("authorization server metadata missing token_endpoint")
        val methods = (obj["code_challenge_methods_supported"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
        McpAuthServerMetadata(
            issuer = issuer,
            authorizationEndpoint = authEndpoint,
            tokenEndpoint = tokenEndpoint,
            revocationEndpoint = obj["revocation_endpoint"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
            registrationEndpoint = obj["registration_endpoint"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
            clientIdMetadataDocumentSupported = (obj["client_id_metadata_document_supported"] as? JsonPrimitive)?.booleanOrNull == true,
            codeChallengeMethodsSupported = methods,
        )
    }

    fun chooseRegistrationMethod(
        hasPreRegisteredClientId: Boolean,
        metadata: McpAuthServerMetadata,
    ): McpClientRegistrationMethod = when {
        hasPreRegisteredClientId -> McpClientRegistrationMethod.PRE_REGISTERED
        metadata.clientIdMetadataDocumentSupported -> McpClientRegistrationMethod.CIMD
        !metadata.registrationEndpoint.isNullOrBlank() -> McpClientRegistrationMethod.DCR
        else -> McpClientRegistrationMethod.NONE
    }
}

fun interface McpOAuthHttpClient {
    suspend fun postForm(url: String, form: Map<String, String>): McpHttpResponse
}

/** OAuth 2.1 + PKCE authorization, RFC 8707 resource binding, refresh, and revocation flow. */
class McpOAuthFlow(
    private val http: McpOAuthHttpClient,
) {

    fun buildAuthorizationUrl(
        metadata: McpAuthServerMetadata,
        clientId: String,
        redirectUri: String,
        scopes: List<String>,
        state: String,
        pkce: PkceChallenge,
        resource: String? = null,
    ): String {
        val params = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "state" to state,
            "code_challenge" to pkce.challenge,
            "code_challenge_method" to pkce.method,
        )
        val joinedScopes = scopes.filter { it.isNotBlank() }.joinToString(" ")
        if (joinedScopes.isNotEmpty()) {
            params["scope"] = joinedScopes
        }
        if (!resource.isNullOrBlank()) {
            params["resource"] = resource
        }
        val sep = if ('?' in metadata.authorizationEndpoint) "&" else "?"
        val query = params.entries.joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
        return "${metadata.authorizationEndpoint}$sep$query"
    }

    suspend fun exchangeCode(
        metadata: McpAuthServerMetadata,
        clientId: String,
        redirectUri: String,
        code: String,
        codeVerifier: String,
        resource: String? = null,
    ): Result<McpOAuthTokenResponse> {
        val form = linkedMapOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "code" to code,
            "code_verifier" to codeVerifier,
        )
        if (!resource.isNullOrBlank()) form["resource"] = resource
        return postTokenRequest(metadata.tokenEndpoint, form)
    }

    suspend fun refreshToken(
        metadata: McpAuthServerMetadata,
        clientId: String,
        refreshToken: String,
        resource: String? = null,
    ): Result<McpOAuthTokenResponse> {
        val form = linkedMapOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to refreshToken,
        )
        if (!resource.isNullOrBlank()) form["resource"] = resource
        return postTokenRequest(metadata.tokenEndpoint, form)
    }

    suspend fun revokeToken(
        metadata: McpAuthServerMetadata,
        clientId: String,
        token: String,
    ): Result<Unit> {
        val endpoint = metadata.revocationEndpoint
            ?: return Result.failure(IllegalStateException("Authorization server advertises no revocation endpoint."))
        val response = http.postForm(
            endpoint,
            linkedMapOf("client_id" to clientId, "token" to token),
        )
        return if (response.status in 200..299) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("Token revocation failed with HTTP ${response.status}."))
        }
    }

    private suspend fun postTokenRequest(
        endpoint: String,
        form: Map<String, String>,
    ): Result<McpOAuthTokenResponse> = runCatching {
        val response = http.postForm(endpoint, form)
        val obj = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        if (response.status !in 200..299 || obj == null) {
            val errCode = obj?.get("error")?.jsonPrimitive?.content
            error("OAuth token endpoint rejected request (HTTP ${response.status}${errCode?.let { ": $it" }.orEmpty()})")
        }
        val accessToken = obj["access_token"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: error("OAuth token response missing access_token")
        val tokenType = obj["token_type"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "Bearer"
        McpOAuthTokenResponse(
            accessToken = accessToken,
            tokenType = tokenType,
            expiresInSeconds = (obj["expires_in"] as? JsonPrimitive)?.longOrNull,
            refreshToken = obj["refresh_token"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
            scope = obj["scope"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
        )
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}
