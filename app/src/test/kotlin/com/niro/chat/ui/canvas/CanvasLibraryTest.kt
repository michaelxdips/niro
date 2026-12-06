package com.niro.chat.ui.canvas

import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.canvas.CanvasStore
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CanvasLibraryTest {
    private lateinit var base: File
    private lateinit var store: CanvasStore

    @Before
    fun setUp() {
        base = Files.createTempDirectory("canvas-library").toFile()
        store = CanvasStore(ArtifactSandbox(base))
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    @Test
    fun `create writes the first version and makes it available in the library`() {
        assertEquals(emptyList<String>(), store.documentIds())
        assertEquals(CanvasCreateResult.Created("notes"), createCanvasDocument(store, " notes "))
        assertEquals(listOf("notes"), store.documentIds())
        assertEquals("", store.document("notes")?.latest?.text)
        assertEquals(1, store.document("notes")?.latestVersion)
    }

    @Test
    fun `a duplicate cannot append an empty version to an existing document`() {
        store.save("notes", "existing")
        assertTrue(createCanvasDocument(store, "notes") is CanvasCreateResult.Refused)
        assertEquals(listOf(1), store.versions("notes"))
        assertEquals("existing", store.document("notes")?.latest?.text)
    }

    @Test
    fun `invalid and blank names are refused without creating a document`() {
        listOf("", "  ", "../escape", "Mixed Case", "a".repeat(64)).forEach { id ->
            assertTrue(id, createCanvasDocument(store, id) is CanvasCreateResult.Refused)
        }
        assertEquals(emptyList<String>(), store.documentIds())
    }

    @Test
    fun `a storage failure is refused and does not create a canvas`() {
        File(base, "canvas").writeText("not a directory")
        assertTrue(createCanvasDocument(store, "notes") is CanvasCreateResult.Refused)
        assertEquals(emptyList<String>(), store.documentIds())
        assertEquals(null, store.document("notes"))
    }

    @Test
    fun `blank route opens the library and an id opens its editor`() {
        assertEquals("canvas", NiroCanvasRoutes.canvas(""))
        assertEquals("canvas", NiroCanvasRoutes.canvas("  "))
        assertEquals("canvas/notes", NiroCanvasRoutes.canvas("notes"))
    }
}
