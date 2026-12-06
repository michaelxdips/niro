package com.niro.provider.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Import path: grant before read, stream under the cap, reject non-GGUF, never leave a partial. */
class ModelImporterTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val uri = "content://downloads/document/42"

    private val validBytes = ggufHeader(
        tensorCount = 1,
        metadata = listOf(
            "general.architecture" to GgufMeta.Text("llama"),
            "llama.context_length" to GgufMeta.UInt32(2048),
        ),
    )

    @Test
    fun `imports a GGUF file under the cap and reports its header`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource(validBytes)

        val imported = ModelImporter.import(source, uri, target)

        assertTrue(target.isFile)
        assertEquals(validBytes.size.toLong(), imported.sizeBytes)
        assertEquals(target, imported.file)
        assertEquals("llama", imported.header.architecture)
        assertEquals(2048, imported.header.contextLength)
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun `takes the persistable grant before opening the stream`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource(validBytes)

        ModelImporter.import(source, uri, target)

        assertEquals(listOf("grant:$uri", "open:$uri"), source.events)
    }

    @Test
    fun `rejects a file above the cap and deletes the partial copy`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource(validBytes)

        val error = assertThrows(ModelImportException::class.java) {
            ModelImporter.import(source, uri, target, maxBytes = 32)
        }

        assertEquals("model file exceeds the import cap of 32 bytes", error.message)
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun `rejects bytes that are not GGUF with a specific message`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource("this is a text file, not a model".toByteArray())

        val error = assertThrows(ModelImportException::class.java) {
            ModelImporter.import(source, uri, target)
        }

        assertTrue(error.message!!.startsWith("not a GGUF model: expected magic GGUF, found 0x"))
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun `rejects a file shorter than the magic`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource(byteArrayOf(0x47, 0x47))

        val error = assertThrows(ModelImportException::class.java) {
            ModelImporter.import(source, uri, target)
        }

        assertEquals("not a GGUF model: file is shorter than the 4 byte magic", error.message)
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun `rejects a copied header that GGUF parsing cannot read`() {
        val target = File(folder.newFolder("models"), "model.gguf")
        val source = FakeModelSource(validBytes.copyOf(validBytes.size - 3))

        val error = assertThrows(ModelImportException::class.java) {
            ModelImporter.import(source, uri, target)
        }

        assertTrue(error.message!!.startsWith("truncated GGUF header: needed "))
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }
}
