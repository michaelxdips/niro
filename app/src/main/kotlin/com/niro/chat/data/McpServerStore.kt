package com.niro.chat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Where a server's credential lives, by reference. The value the user typed is *not* here: only the
 * id of the [McpSecretStore] record that holds it, so exporting or syncing this record cannot leak a
 * token.
 */
@Serializable
data class McpAuthHeader(
    /** Wire header name, e.g. `Authorization`. */
    val name: String,
    /** Key into [McpSecretStore]; the secret itself lives in the Keystore-backed store. */
    val credentialId: String,
)

/** One configured MCP server, exactly what is persisted. */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val transport: String = McpTransportKind.STREAMABLE_HTTP,
    val authHeaders: List<McpAuthHeader> = emptyList(),
)

/**
 * Wire formats the shipped client speaks. Both are one POST per JSON-RPC message with a JSON or SSE
 * response body, so there is a single value today; the field exists so a stored config keeps meaning
 * if a second transport ever lands.
 */
object McpTransportKind {
    const val STREAMABLE_HTTP = "streamable_http"
    val all = listOf(STREAMABLE_HTTP)
}

/**
 * The half of credential storage an MCP server needs: opaque id in, secret out.
 *
 * Production binding is [KeystoreMcpSecretStore]; the port exists so the server store is testable on
 * the JVM without the Android Keystore, and so no caller can reach a secret through this store.
 */
interface McpSecretStore {
    fun put(credentialId: String, secret: String)
    fun contains(credentialId: String): Boolean
    fun read(credentialId: String): String?
    fun remove(credentialId: String)
}

/** Every token is AES-256-GCM sealed by the Keystore; this class only forwards. */
class KeystoreMcpSecretStore(private val credentials: SecureCredentialStore) : McpSecretStore {

    override fun put(credentialId: String, secret: String) = credentials.put(credentialId, secret)

    override fun contains(credentialId: String): Boolean = credentials.contains(credentialId)

    override fun read(credentialId: String): String? =
        (credentials.read(credentialId) as? CredentialRead.Readable)?.value

    override fun remove(credentialId: String) = credentials.remove(credentialId)
}

/** A URL a JSON-RPC POST can actually reach: absolute, http(s), with a host. */
fun isValidMcpServerUrl(value: String): Boolean = runCatching {
    val uri = URI(value.trim())
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

/**
 * Persisted list of MCP servers.
 *
 * Order is insertion order and is the order the settings screen shows. A config carries header
 * *references* only; [storeSecret] is the single path a token takes, into [McpSecretStore]. Removing
 * a server also drops the credentials no other server still references, so a deleted server cannot
 * leave a readable token behind.
 */
class McpServerStore(
    private val dataStore: DataStore<Preferences>,
    private val secrets: McpSecretStore,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {

    private val serversKey = stringPreferencesKey("mcp_servers")
    private val serializer = ListSerializer(McpServerConfig.serializer())

    /** Stored servers, in insertion order. */
    fun servers(): Flow<List<McpServerConfig>> = dataStore.data.map { it[serversKey].decode() }

    /** Appends a new server; an existing id is replaced in place, never duplicated. */
    suspend fun add(config: McpServerConfig) = mutate { current ->
        if (current.any { it.id == config.id }) {
            current.map { if (it.id == config.id) config else it }
        } else {
            current + config
        }
    }

    /** Replaces an existing server, keeping its position. Returns false when the id is unknown. */
    suspend fun update(config: McpServerConfig): Boolean {
        var found = false
        mutate { current ->
            if (current.none { it.id == config.id }) {
                current
            } else {
                found = true
                current.map { if (it.id == config.id) config else it }
            }
        }
        return found
    }

    /** Removes a server and any credential only it referenced. */
    suspend fun remove(id: String): Boolean {
        var removed: McpServerConfig? = null
        var remaining: List<McpServerConfig> = emptyList()
        mutate { current ->
            removed = current.firstOrNull { it.id == id }
            remaining = current.filterNot { it.id == id }
            remaining
        }
        val gone = removed ?: return false
        val stillUsed = remaining.flatMap { it.authHeaders }.map { it.credentialId }.toSet()
        gone.authHeaders.map { it.credentialId }.filterNot { it in stillUsed }.forEach(secrets::remove)
        return true
    }

    /** Flips one server's enabled flag. Returns false when the id is unknown. */
    suspend fun setEnabled(id: String, enabled: Boolean): Boolean {
        var found = false
        mutate { current ->
            current.map { config ->
                if (config.id == id) {
                    found = true
                    config.copy(enabled = enabled)
                } else {
                    config
                }
            }
        }
        return found
    }

    /**
     * Headers to send for [config], with the secret resolved at call time.
     *
     * A reference whose secret is absent or unreadable is skipped instead of becoming an empty
     * header: an unauthenticated request is a clearer failure than a malformed one, and this method
     * never returns the secret to a caller that is not about to make the request.
     */
    fun headers(config: McpServerConfig): Map<String, String> = config.authHeaders.mapNotNull { ref ->
        secrets.read(ref.credentialId)?.takeIf { it.isNotBlank() }?.let { ref.name to it }
    }.toMap()

    fun hasSecret(credentialId: String): Boolean = secrets.contains(credentialId)

    suspend fun storeSecret(credentialId: String, secret: String) = secrets.put(credentialId, secret)

    suspend fun forgetSecret(credentialId: String) = secrets.remove(credentialId)

    /** Stable credential id for a header on a server; callers never invent one ad hoc. */
    fun credentialIdFor(serverId: String, headerName: String): String =
        "mcp.${serverId}.${headerName.lowercase()}"

    private suspend fun mutate(transform: (List<McpServerConfig>) -> List<McpServerConfig>) {
        dataStore.edit { preferences ->
            preferences[serversKey] = json.encodeToString(
                serializer,
                transform(preferences[serversKey].decode()),
            )
        }
    }

    private fun String?.decode(): List<McpServerConfig> =
        this?.let { runCatching { json.decodeFromString(serializer, it) }.getOrDefault(emptyList()) }
            ?: emptyList()

    companion object {
        /** The one app-wide instance; the DataStore delegate already caches per file. */
        fun create(context: Context, secrets: McpSecretStore): McpServerStore =
            McpServerStore(context.applicationContext.mcpServerDataStore, secrets)
    }
}

private val Context.mcpServerDataStore by preferencesDataStore(name = "niro_mcp_servers")
