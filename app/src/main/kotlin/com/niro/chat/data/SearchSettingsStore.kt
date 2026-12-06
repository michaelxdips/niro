package com.niro.chat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.niro.chat.security.SecureCredentialStore
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How the app may reach a search backend. */
object SearchMode {
    const val OFF = "off"
    const val API_KEY = "api_key"
    const val CUSTOM_HTML_ENDPOINT = "custom_html_endpoint"
    val all = listOf(OFF, API_KEY, CUSTOM_HTML_ENDPOINT)
}

/**
 * Which keyed search product the credential belongs to. Only the Brave-compatible JSON GET shape is
 * implemented by `ApiKeySearchProvider`; Tavily and Exa speak different request/response shapes, so
 * they need an endpoint that presents the Brave shape. Recorded here so the gap is visible, not hidden.
 */
object SearchProviderKind {
    const val BRAVE = "brave"
    const val TAVILY = "tavily"
    const val EXA = "exa"
    val all = listOf(BRAVE, TAVILY, EXA)

    fun label(provider: String): String = when (provider) {
        TAVILY -> "Tavily"
        EXA -> "Exa"
        else -> "Brave"
    }

    fun defaultEndpoint(provider: String): String = when (provider) {
        BRAVE -> "https://api.search.brave.com/res/v1/web/search"
        else -> ""
    }
}

/** Everything the search screen remembers. Deliberately has no key field. */
@Serializable
data class SearchSettings(
    val mode: String = SearchMode.OFF,
    val provider: String = SearchProviderKind.BRAVE,
    val credentialId: String = SearchSettingsStore.DEFAULT_CREDENTIAL_ID,
    val endpoint: String = "",
)

enum class SearchTargetProblem { OFF, MISSING_API_KEY, MISSING_ENDPOINT, INVALID_ENDPOINT }

sealed interface ResolvedSearchTarget {
    data class ApiKey(val endpoint: String) : ResolvedSearchTarget
    data class CustomHtml(val endpoint: String) : ResolvedSearchTarget
    data class Unavailable(val reason: SearchTargetProblem) : ResolvedSearchTarget
}

/** Single endpoint and readiness resolver shared by [com.niro.chat.tools.SearchToolSync] and the settings UI. */
object SearchEndpointResolver {
    fun resolve(settings: SearchSettings, apiKey: String?): ResolvedSearchTarget = when (settings.mode) {
        SearchMode.API_KEY -> {
            if (apiKey.isNullOrBlank()) {
                ResolvedSearchTarget.Unavailable(SearchTargetProblem.MISSING_API_KEY)
            } else {
                val candidate = settings.endpoint.trim().ifBlank { SearchProviderKind.defaultEndpoint(settings.provider) }
                when {
                    candidate.isBlank() -> ResolvedSearchTarget.Unavailable(SearchTargetProblem.MISSING_ENDPOINT)
                    !isValidHttpUrl(candidate) -> ResolvedSearchTarget.Unavailable(SearchTargetProblem.INVALID_ENDPOINT)
                    else -> ResolvedSearchTarget.ApiKey(candidate)
                }
            }
        }
        SearchMode.CUSTOM_HTML_ENDPOINT -> {
            val candidate = settings.endpoint.trim()
            when {
                candidate.isBlank() -> ResolvedSearchTarget.Unavailable(SearchTargetProblem.MISSING_ENDPOINT)
                !isValidHttpUrl(candidate) -> ResolvedSearchTarget.Unavailable(SearchTargetProblem.INVALID_ENDPOINT)
                else -> ResolvedSearchTarget.CustomHtml(candidate)
            }
        }
        else -> ResolvedSearchTarget.Unavailable(SearchTargetProblem.OFF)
    }

    private fun isValidHttpUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
}

/** Write side of the credential store, so the key path is one call and is testable off-device. */
fun interface SearchCredentialSink {
    fun put(credentialId: String, secret: String)
}

private val Context.searchSettingsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "niro_search_settings")

/**
 * Search configuration. Plain values only: the API key is handed to [SearchCredentialSink], which
 * the app binds to [SecureCredentialStore] (Keystore AES-256-GCM). Nothing in this file can persist
 * a secret, which is what makes the "no plaintext key" guarantee structural rather than a rule.
 */
class SearchSettingsStore internal constructor(
    private val data: DataStore<Preferences>,
    private val credentials: SearchCredentialSink,
) {

    constructor(context: Context) : this(
        context.searchSettingsDataStore,
        SearchCredentialSink { credentialId, secret -> SecureCredentialStore(context).put(credentialId, secret) },
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val settings: Flow<SearchSettings> = data.data.map { preferences ->
        preferences[KEY]?.let { raw -> runCatching { json.decodeFromString<SearchSettings>(raw) }.getOrNull() }
            ?: SearchSettings()
    }

    suspend fun update(transform: (SearchSettings) -> SearchSettings) {
        data.edit { preferences ->
            val current = preferences[KEY]?.let { raw ->
                runCatching { json.decodeFromString<SearchSettings>(raw) }.getOrNull()
            } ?: SearchSettings()
            preferences[KEY] = json.encodeToString(SearchSettings.serializer(), transform(current))
        }
    }

    /** Stores the key in the secure store only. Returns false for a blank key so the UI can say so. */
    suspend fun saveApiKey(secret: String): Boolean {
        val clean = secret.trim()
        if (clean.isEmpty()) return false
        val credentialId = settings.first().credentialId
        credentials.put(credentialId, clean)
        // Persist the id, never the secret; keeps a future credential rotation discoverable.
        update { it.copy(credentialId = credentialId) }
        return true
    }

    companion object {
        const val DEFAULT_CREDENTIAL_ID = "web_search"

        private val KEY = stringPreferencesKey("search_settings")
    }
}
