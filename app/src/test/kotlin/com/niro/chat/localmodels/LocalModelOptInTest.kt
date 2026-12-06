package com.niro.chat.localmodels

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.niro.chat.data.SettingsStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelOptInTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `disabling commits consent and both selection fields in one persisted update`() = runTest {
        val preferences = localOptInTestPreferences(folder.root, backgroundScope)
        val store = SettingsStore(preferences)
        assertFalse(store.settings.first().localModelsEnabled)
        store.setLocalModelsEnabled(true)
        store.updateSettings { it.copy(activeProviderId = LocalModelsAccess.PROVIDER_ID, activeModelId = "gguf-id") }
        assertEquals("gguf-id", store.settings.first().activeModelId)

        store.setLocalModelsEnabled(false)

        val saved = Json.parseToJsonElement(requireNotNull(preferences.data.first()[settingsKey])).jsonObject
        assertFalse(saved.getValue("localModelsEnabled").jsonPrimitive.boolean)
        assertEquals("null", saved.getValue("activeProviderId").toString())
        assertEquals("null", saved.getValue("activeModelId").toString())
        store.setLocalModelsEnabled(true)
        assertNull(store.settings.first().activeProviderId)
        assertNull(store.settings.first().activeModelId)
    }

    @Test fun `disabled settings hide legacy local selection and reject a late local selection write`() = runTest {
        val preferences = localOptInTestPreferences(folder.root, backgroundScope)
        val store = SettingsStore(preferences)
        preferences.edit {
            it[settingsKey] = """{"activeProviderId":"local-gguf","activeModelId":"old-gguf"}"""
        }
        assertNull(store.settings.first().activeProviderId)
        assertNull(store.settings.first().activeModelId)
        store.updateSettings { it.copy(activeProviderId = LocalModelsAccess.PROVIDER_ID, activeModelId = "late-gguf") }
        store.setLocalModelsEnabled(true)
        assertNull(store.settings.first().activeModelId)
    }

    @Test fun `disabling local models leaves an active cloud selection alone`() = runTest {
        val store = localOptInTestStore(folder.root, backgroundScope)
        store.setLocalModelsEnabled(true)
        store.updateSettings { it.copy(activeProviderId = "cloud", activeModelId = "remote") }
        store.setLocalModelsEnabled(false)
        assertFalse(store.settings.first().localModelsEnabled)
        assertEquals("cloud", store.settings.first().activeProviderId)
        assertEquals("remote", store.settings.first().activeModelId)
    }

    private companion object {
        val settingsKey = stringPreferencesKey("app_settings")
    }
}

internal fun localOptInTestStore(root: File, scope: CoroutineScope): SettingsStore =
    SettingsStore(localOptInTestPreferences(root, scope))

private fun localOptInTestPreferences(root: File, scope: CoroutineScope) =
    PreferenceDataStoreFactory.create(scope = scope) { File(root, "opt-in.preferences_pb") }
