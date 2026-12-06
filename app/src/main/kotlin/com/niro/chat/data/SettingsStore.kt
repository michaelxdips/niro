package com.niro.chat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.niro.chat.localmodels.reconcileLocalModelSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Everything the app remembers outside the chat database. */
@Serializable
data class AppSettings(
    val themeMode: String = ThemeMode.SYSTEM,
    val amoled: Boolean = false,
    /**
     * Off by default. A wallpaper-derived palette is the fastest way to make Niro look like every
     * other app on the phone; the identity is the palette Theme Studio ships, so opting in is a choice
     * rather than the default.
     */
    val dynamicColor: Boolean = false,
    /** Honours the design system's reduce-motion contract; every infinite animation checks it. */
    val reduceMotion: Boolean = false,
    /** [com.niro.chat.ui.theme.ThemePreset] id. Resolved with a fallback, never indexed blindly. */
    val themePreset: String = "evergreen",
    /** [com.niro.chat.ui.theme.PaletteStyle] id. */
    val paletteStyle: String = "tonal",
    /** 0 = the palette exactly as designed, 1 = maximum text contrast. */
    val contrast: Float = 0f,
    /** ARGB of a user seed colour, or null to use the preset. Stored as Long: Compose is not serializable. */
    val customSeedArgb: Long? = null,
    /** [com.niro.chat.ui.theme.ShapeProfile] id. */
    val shapeProfile: String = "balanced",
    /** Absolute path of an imported .ttf/.otf inside the app's files dir, or null for the shipped font. */
    val customFontPath: String? = null,
    val customFontName: String? = null,
    /** [com.niro.core.tools.AutonomyMode] id. The deny floor is applied before this, always. */
    val autonomyMode: String = "ask",
    /** User deny globs. They are evaluated before any allow rule or stored approval. */
    val denyGlobs: List<String> = emptyList(),
    /** Opt-in for on-device GGUF inference. Off by default; disabling clears any active local selection. */
    val localModelsEnabled: Boolean = false,
    val activeProviderId: String? = null,
    val activeModelId: String? = null,
    val systemPrompt: String? = null,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val language: String = AppLanguage.SYSTEM,
) {
    object ThemeMode {
        const val SYSTEM = "system"
        const val LIGHT = "light"
        const val DARK = "dark"
        val all = listOf(SYSTEM, LIGHT, DARK)
    }
}

@Serializable
data class CustomProviderConfig(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val apiFormat: String = "openai",
) {
    object ApiFormat {
        const val OPENAI = "openai"
        const val OPENAI_RESPONSES = "openai_responses"
        const val ANTHROPIC = "anthropic"
        const val GEMINI = "gemini"
        val all = listOf(OPENAI, OPENAI_RESPONSES, ANTHROPIC, GEMINI)
    }
}

@Serializable
data class KnownModel(
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val contextWindowTokens: Int? = null,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "niro_settings")

/**
 * Preference storage. Values are plain (they are not secrets); API keys live only in
 * [com.niro.chat.security.SecureCredentialStore].
 */
class SettingsStore(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.settingsDataStore)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        val SETTINGS = stringPreferencesKey("app_settings")
        val CUSTOM_PROVIDERS = stringPreferencesKey("custom_providers")
        val KNOWN_MODELS = stringPreferencesKey("known_models")
        val ANSWER_SELECTION = stringPreferencesKey("answer_selection")
    }

    val settings: Flow<AppSettings> = dataStore.data.map { preferences ->
        decodeSettings(preferences)
    }

    /**
     * Which answer version the user chose to read, keyed `"<conversationId>|<parentMessageId>"` →
     * assistant message id. This is a *view preference*: it never mutates or deletes message rows,
     * so every regenerated answer stays durable while the transcript shows exactly one of them.
     */
    val answerSelection: Flow<Map<String, String>> = dataStore.data.map { preferences ->
        preferences[Keys.ANSWER_SELECTION]?.let { decode(it, emptyMap<String, String>()) } ?: emptyMap()
    }

    suspend fun selectAnswerVersion(conversationId: String, parentMessageId: String, messageId: String) {
        dataStore.edit { preferences ->
            val current = preferences[Keys.ANSWER_SELECTION]?.let { decode(it, emptyMap<String, String>()) } ?: emptyMap()
            val next = current + (answerSelectionKey(conversationId, parentMessageId) to messageId)
            preferences[Keys.ANSWER_SELECTION] = json.encodeToString(
                MapSerializer(String.serializer(), String.serializer()),
                next,
            )
        }
    }

    fun answerSelectionKey(conversationId: String, parentMessageId: String): String = "$conversationId|$parentMessageId"

    val customProviders: Flow<List<CustomProviderConfig>> = dataStore.data.map { preferences ->
        preferences[Keys.CUSTOM_PROVIDERS]?.let { decode(it, emptyList()) } ?: emptyList()
    }

    val knownModels: Flow<List<KnownModel>> = dataStore.data.map { preferences ->
        preferences[Keys.KNOWN_MODELS]?.let { decode(it, emptyList()) } ?: emptyList()
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            val rawUpdated = transform(decodeSettings(preferences))
            val updated = rawUpdated.copy(language = AppLanguage.normalize(rawUpdated.language))
                .reconcileLocalModelSelection()
            preferences[Keys.SETTINGS] = json.encodeToString(
                AppSettings.serializer(),
                updated,
            )
        }
    }

    suspend fun upsertCustomProvider(config: CustomProviderConfig) {
        dataStore.edit { preferences ->
            val current = preferences[Keys.CUSTOM_PROVIDERS]?.let { decode(it, emptyList<CustomProviderConfig>()) } ?: emptyList()
            val next = current.filterNot { it.id == config.id } + config
            preferences[Keys.CUSTOM_PROVIDERS] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(CustomProviderConfig.serializer()), next)
        }
    }

    suspend fun removeCustomProvider(id: String) {
        dataStore.edit { preferences ->
            val current = preferences[Keys.CUSTOM_PROVIDERS]?.let { decode(it, emptyList<CustomProviderConfig>()) } ?: emptyList()
            preferences[Keys.CUSTOM_PROVIDERS] = json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(CustomProviderConfig.serializer()),
                current.filterNot { it.id == id },
            )
        }
    }

    suspend fun replaceKnownModels(providerId: String, models: List<KnownModel>) {
        dataStore.edit { preferences ->
            val current = preferences[Keys.KNOWN_MODELS]?.let { decode(it, emptyList<KnownModel>()) } ?: emptyList()
            val next = current.filterNot { it.providerId == providerId } + models
            preferences[Keys.KNOWN_MODELS] = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(KnownModel.serializer()), next)
        }
    }

    private fun decodeSettings(preferences: Preferences): AppSettings {
        val settings = preferences[Keys.SETTINGS]?.let { decode(it, AppSettings()) } ?: AppSettings()
        return settings.copy(language = AppLanguage.normalize(settings.language))
            .reconcileLocalModelSelection()
    }

    private inline fun <reified T> decode(raw: String, fallback: T): T = runCatching { json.decodeFromString<T>(raw) }.getOrDefault(fallback)
}
