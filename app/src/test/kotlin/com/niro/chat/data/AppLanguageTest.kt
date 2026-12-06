package com.niro.chat.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class AppLanguageTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private class InMemoryPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            return transform(state.value).also { state.value = it }
        }
    }

    @Test
    fun `old settings without a language follow the system`() {
        val settings = json.decodeFromString(AppSettings.serializer(), """{"themeMode":"dark"}""")

        assertEquals("dark", settings.themeMode)
        assertEquals("system", settings.language)
    }

    @Test
    fun `language survives settings serialization`() {
        for (language in listOf("system", "en", "in")) {
            val original = AppSettings(language = language, themeMode = "dark")
            val restored = json.decodeFromString(
                AppSettings.serializer(),
                json.encodeToString(AppSettings.serializer(), original),
            )

            assertEquals(language, restored.language)
            assertEquals("dark", restored.themeMode)
        }
    }

    @Test
    fun `language persists when a new settings store reads the same preferences`() = runTest {
        val preferences = InMemoryPreferences()
        SettingsStore(preferences).updateSettings { it.copy(language = "in", themeMode = "dark") }

        val restored = SettingsStore(preferences).settings.first()
        assertEquals("in", restored.language)
        assertEquals("dark", restored.themeMode)
    }

    @Test
    fun `unknown stored language falls back to system without losing other settings`() = runTest {
        val preferences = InMemoryPreferences()
        preferences.updateData { current ->
            current.toMutablePreferences().apply {
                this[stringPreferencesKey("app_settings")] = """{"language":"fr","themeMode":"dark"}"""
            }
        }

        val restored = SettingsStore(preferences).settings.first()
        assertEquals("system", restored.language)
        assertEquals("dark", restored.themeMode)
    }

    @Test
    fun `writes normalize legacy and unrecognized values`() = runTest {
        val store = SettingsStore(InMemoryPreferences())

        store.updateSettings { it.copy(language = "id") }
        assertEquals("in", store.settings.first().language)
        store.updateSettings { it.copy(language = "unsupported") }
        assertEquals("system", store.settings.first().language)
    }

    @Test
    fun `android language tags are canonical and system has no override`() {
        assertEquals("en", AppLanguage.languageTag("en"))
        assertEquals("id", AppLanguage.languageTag("in"))
        assertEquals("id", AppLanguage.languageTag("id"))
        assertNull(AppLanguage.languageTag("system"))
        assertNull(AppLanguage.languageTag(""))
        assertNull(AppLanguage.languageTag("unsupported"))
        assertNull(AppLanguage.languageTag(null))
    }

    @Test
    fun `system resolution uses the current system locale including rtl locales`() {
        val arabic = Locale.forLanguageTag("ar-EG")
        val indonesian = Locale.forLanguageTag("id-ID")

        assertEquals(arabic, AppLanguage.resolve("system", arabic))
        assertEquals(indonesian, AppLanguage.resolve("unrecognized", indonesian))
        assertEquals("en", AppLanguage.resolve("en", arabic).toLanguageTag())
        assertEquals("id", AppLanguage.resolve("in", arabic).toLanguageTag())
    }
}
