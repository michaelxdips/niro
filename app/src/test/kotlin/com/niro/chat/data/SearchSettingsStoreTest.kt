package com.niro.chat.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSettingsStoreTest {

    private class InMemoryPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }

        /** Exactly what a preferences file would hold, so a test can grep it for a secret. */
        fun persistedText(): String =
            state.value.asMap().entries.joinToString("\n") { (key, value) -> "${key.name}=$value" }
    }

    private class RecordingSink : SearchCredentialSink {
        val writes = mutableListOf<Pair<String, String>>()
        override fun put(credentialId: String, secret: String) {
            writes += credentialId to secret
        }
    }

    @Test
    fun `round trips mode provider endpoint and credential id`() = runTest {
        val store = SearchSettingsStore(InMemoryPreferences(), RecordingSink())

        store.update {
            it.copy(
                mode = SearchMode.API_KEY,
                provider = SearchProviderKind.TAVILY,
                credentialId = "search-alt",
                endpoint = "https://search.example/v1/web",
            )
        }
        val saved = store.settings.first()

        assertEquals(SearchMode.API_KEY, saved.mode)
        assertEquals(SearchProviderKind.TAVILY, saved.provider)
        assertEquals("search-alt", saved.credentialId)
        assertEquals("https://search.example/v1/web", saved.endpoint)
    }

    @Test
    fun `starts off with nothing configured`() = runTest {
        val store = SearchSettingsStore(InMemoryPreferences(), RecordingSink())

        assertEquals(SearchMode.OFF, store.settings.first().mode)
        assertEquals("", store.settings.first().endpoint)
    }

    @Test
    fun `api key reaches only the secure sink and never the preferences payload`() = runTest {
        val preferences = InMemoryPreferences()
        val sink = RecordingSink()
        val store = SearchSettingsStore(preferences, sink)

        assertTrue(store.saveApiKey("  sk-live-topsecret  "))

        assertEquals(listOf(SearchSettingsStore.DEFAULT_CREDENTIAL_ID to "sk-live-topsecret"), sink.writes)
        assertFalse(preferences.persistedText().contains("sk-live-topsecret"))
        assertFalse(preferences.persistedText().contains("sk-live"))
        assertEquals(SearchMode.OFF, store.settings.first().mode)
    }

    @Test
    fun `blank key is refused without touching the secure store`() = runTest {
        val sink = RecordingSink()
        val store = SearchSettingsStore(InMemoryPreferences(), sink)

        assertFalse(store.saveApiKey("   "))
        assertTrue(sink.writes.isEmpty())
    }

    @Test
    fun `provider labels and default endpoints stay honest about protocol support`() {
        assertEquals("Brave", SearchProviderKind.label(SearchProviderKind.BRAVE))
        assertEquals("Tavily", SearchProviderKind.label(SearchProviderKind.TAVILY))
        assertEquals("Exa", SearchProviderKind.label(SearchProviderKind.EXA))
        assertEquals(
            "https://api.search.brave.com/res/v1/web/search",
            SearchProviderKind.defaultEndpoint(SearchProviderKind.BRAVE),
        )
        assertEquals("", SearchProviderKind.defaultEndpoint(SearchProviderKind.TAVILY))
    }
}
