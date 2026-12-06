package com.niro.chat.data.rag

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Embedder settings: the file round trips, invalid input never reaches the disk, and no secret can be
 * written because the document has no field to hold one.
 */
class RagSettingsStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun store(): Pair<RagSettingsStore, File> {
        val file = File(temporary.root, "rag/settings.json")
        return RagSettingsStore(file) to file
    }

    @Test
    fun `an unwritten store reports not configured`() {
        val (store, _) = store()

        val settings = store.load()

        assertFalse(settings.enabled)
        assertFalse(settings.isConfigured)
        assertEquals(RagSettings.DEFAULT_MODEL, settings.model)
    }

    @Test
    fun `a saved configuration round trips`() {
        val (store, _) = store()
        val saved = RagSettings(
            enabled = true,
            endpoint = "https://embed.example.test/v1/embeddings",
            model = "embed-large",
            credentialId = "embeddings-alt",
        )

        assertTrue(store.save(saved))
        assertEquals(saved, store.load())
        assertTrue(store.load().isConfigured)
    }

    @Test
    fun `the file holds no secret because the type has no secret field`() {
        val (store, file) = store()

        assertTrue(store.save(RagSettings(enabled = true)))

        val text = file.readText()
        assertFalse(text.contains("sk-"))
        assertFalse(text.contains("Bearer"))
        assertTrue(text.contains(RagSettings.DEFAULT_CREDENTIAL_ID))
    }

    @Test
    fun `an invalid endpoint is refused without touching the saved file`() {
        val (store, file) = store()
        assertTrue(store.save(RagSettings(enabled = true)))
        val before = file.readText()

        assertFalse(store.save(RagSettings(enabled = true, endpoint = "ftp://embed.example.test")))
        assertFalse(store.save(RagSettings(enabled = true, endpoint = "https://")))
        assertFalse(store.save(RagSettings(enabled = true, model = " ")))
        assertFalse(store.save(RagSettings(enabled = true, credentialId = " ")))

        assertEquals(before, file.readText())
    }

    @Test
    fun `plain http is refused for a remote host and allowed for loopback`() {
        assertNotNull(validationError(RagSettings(enabled = true, endpoint = "http://embed.example.test/v1")))
        assertNull(validationError(RagSettings(enabled = true, endpoint = "http://127.0.0.1:8080/v1")))
        assertNull(validationError(RagSettings(enabled = true, endpoint = "http://localhost:8080/v1")))
        assertNull(validationError(RagSettings(enabled = true, endpoint = "https://embed.example.test/v1")))
    }

    @Test
    fun `a corrupt file loads the defaults instead of throwing`() {
        val (store, file) = store()
        file.parentFile.mkdirs()
        file.writeText("{ this is not json")

        val settings = store.load()

        assertFalse(settings.enabled)
        assertFalse(settings.isConfigured)
    }

    @Test
    fun `clear removes the file and returns to defaults`() {
        val (store, file) = store()
        assertTrue(store.save(RagSettings(enabled = true)))

        assertTrue(store.clear())

        assertFalse(file.exists())
        assertFalse(store.load().isConfigured)
    }
}
