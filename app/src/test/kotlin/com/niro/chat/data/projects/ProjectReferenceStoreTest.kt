package com.niro.chat.data.projects

import com.niro.chat.data.artifact.ArtifactSandbox
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Project reference files: they live inside the tool sandbox, names are reduced to a single safe
 * segment, a duplicate name does not overwrite, and deleting a project removes only its own folder.
 */
class ProjectReferenceStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val projectId = "project-1"

    private fun store(): ProjectReferenceStore = ProjectReferenceStore(ArtifactSandbox(temporary.root))

    private fun folder(): File = File(File(temporary.root, ProjectReferenceStore.DIRECTORY), projectId)

    @Test
    fun `an imported file lands in the project folder and is listed`() {
        val store = store()

        val result = store.import(projectId, "notes.txt", "hello".toByteArray())

        assertEquals(ReferenceImport.Saved("notes.txt"), result)
        assertEquals("hello", File(folder(), "notes.txt").readText())
        val listed = store.list(projectId)
        assertEquals(listOf("notes.txt"), listed.map { it.name })
        assertEquals(listOf(5L), listed.map { it.sizeBytes })
    }

    @Test
    fun `a provider name is reduced to its last segment`() {
        val store = store()

        val result = store.import(projectId, "../../etc/passwd", "x".toByteArray())

        assertEquals(ReferenceImport.Saved("passwd"), result)
        assertTrue(File(folder(), "passwd").isFile)
        assertFalse("nothing may be written above the project folder", File(temporary.root.parentFile, "etc").exists())
    }

    @Test
    fun `a traversal token or a blank name is rejected`() {
        val store = store()

        assertTrue(store.import(projectId, "..", "x".toByteArray()) is ReferenceImport.Rejected)
        assertTrue(store.import(projectId, "   ", "x".toByteArray()) is ReferenceImport.Rejected)
        assertTrue("an id that is not ours must not address a folder", store.import("../other", "x.txt", "x".toByteArray()) is ReferenceImport.Rejected)
    }

    @Test
    fun `a duplicate name is suffixed instead of overwritten`() {
        val store = store()
        store.import(projectId, "notes.txt", "first".toByteArray())

        val second = store.import(projectId, "notes.txt", "second".toByteArray())

        assertEquals(ReferenceImport.Saved("notes (2).txt"), second)
        assertEquals("first", File(folder(), "notes.txt").readText())
        assertEquals("second", File(folder(), "notes (2).txt").readText())
    }

    @Test
    fun `an oversize file is rejected before anything is written`() {
        val store = store()

        val result = store.import(projectId, "big.bin", ByteArray(ProjectReferenceStore.MAX_BYTES + 1))

        assertTrue(result is ReferenceImport.Rejected)
        assertFalse(folder().exists())
    }

    @Test
    fun `removing one file and deleting the project leave the rest alone`() {
        val store = store()
        store.import(projectId, "a.txt", "a".toByteArray())
        store.import(projectId, "b.txt", "b".toByteArray())

        assertTrue(store.remove(projectId, "a.txt"))
        assertEquals(listOf("b.txt"), store.list(projectId).map { it.name })
        assertFalse(store.remove(projectId, "../b.txt"))

        store.deleteAll(projectId)
        assertFalse(folder().exists())
        assertTrue(store.list(projectId).isEmpty())
    }
}
