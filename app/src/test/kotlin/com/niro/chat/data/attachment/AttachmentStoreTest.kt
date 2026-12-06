package com.niro.chat.data.attachment

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Content-addressed attachment storage: the file name is the digest, duplicates share one file, bad
 * input is rejected with a reason, and nothing outside the store's own naming can be read or deleted.
 */
class AttachmentStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun store(maxBytes: Long = AttachmentStore.DEFAULT_MAX_BYTES) =
        AttachmentStore(temporary.root, maxBytes = maxBytes)

    private fun rejected(result: Result<*>): String {
        val error = result.exceptionOrNull()
        assertNotNull("expected a rejection", error)
        assertTrue("expected AttachmentStore.Rejected, got $error", error is AttachmentStore.Rejected)
        return error!!.message.orEmpty()
    }

    @Test
    fun `stored file is named by its sha256 and lands under the root`() {
        val result = store().store("hello".toByteArray(), "text/plain").getOrThrow()

        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", result.sha256)
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824.txt", result.storedName)
        assertEquals(5L, result.byteSize)
        assertEquals("text/plain", result.mimeType)
        assertEquals("hello", File(temporary.root, result.storedName).readText())
    }

    @Test
    fun `identical content is stored once`() {
        val first = store().store("same bytes".toByteArray(), "image/png").getOrThrow()
        val second = store().store("same bytes".toByteArray(), "image/png").getOrThrow()

        assertEquals(first.storedName, second.storedName)
        assertEquals(listOf(first.storedName), store().storedNames())
    }

    @Test
    fun `mime parameters are normalised away and the extension follows the type`() {
        val stored = store().store("{}".toByteArray(), "Application/JSON; charset=utf-8").getOrThrow()

        assertEquals("application/json", stored.mimeType)
        assertTrue(stored.storedName.endsWith(".json"))
    }

    @Test
    fun `unsupported type, empty payload and oversize payload are rejected with a reason`() {
        assertTrue(rejected(store().store("x".toByteArray(), "application/zip")).contains("unsupported"))
        assertTrue(rejected(store().store(ByteArray(0), "image/png")).contains("empty"))

        val tiny = store(maxBytes = 4)
        assertTrue(rejected(tiny.store("12345".toByteArray(), "text/plain")).contains("larger than 4"))
        assertEquals(emptyList<String>(), tiny.storedNames())
    }

    @Test
    fun `read round-trips and refuses names the store would not write`() {
        val stored = store().store("payload".toByteArray(), "image/jpeg").getOrThrow()

        assertEquals("payload", String(store().read(stored.storedName).getOrThrow()))
        assertTrue(rejected(store().read("../escape.png")).contains("not a stored"))
        assertTrue(rejected(store().read("abc.png")).contains("not a stored"))
        assertTrue(rejected(store().read("${"0".repeat(64)}.png")).contains("missing"))
    }

    @Test
    fun `delete removes the file and a second delete reports nothing changed`() {
        val stored = store().store("gone soon".toByteArray(), "text/markdown").getOrThrow()

        assertTrue(store().delete(stored.storedName))
        assertFalse(store().delete(stored.storedName))
        assertTrue(rejected(store().read(stored.storedName)).contains("missing"))
    }

    @Test
    fun `partial files and foreign names are never reported as stored`() {
        File(temporary.root, "${"a".repeat(64)}.png.part").writeText("half")
        File(temporary.root, "notes.txt").writeText("user file")

        assertEquals(emptyList<String>(), store().storedNames())
    }
}
