package com.niro.chat.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolPermissionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(file: File = File(tmp.root, "perms.json")) = ToolPermissionStore(file)

    @Test
    fun `nothing is allowed before the user answers`() {
        assertTrue(store().allowed().isEmpty())
    }

    @Test
    fun `an approval survives a new instance`() {
        val file = File(tmp.root, "perms.json")
        store(file).allow("file_write")

        assertTrue("permissions must outlive the process", store(file).isAllowed("file_write"))
    }

    @Test
    fun `revoking removes only that tool`() {
        val subject = store()
        subject.allow("file_write")
        subject.allow("pdf_create")

        subject.revoke("file_write")

        assertEquals(setOf("pdf_create"), subject.allowed())
    }

    @Test
    fun `an unknown tool is never inherited`() {
        val subject = store()
        subject.allow("file_write")

        assertFalse(subject.isAllowed("archive_unzip"))
    }

    @Test
    fun `a corrupt file reads as empty instead of crashing the chat`() {
        val file = File(tmp.root, "perms.json").apply { writeText("not json") }

        assertTrue(store(file).allowed().isEmpty())
    }

    @Test
    fun `clear empties the list`() {
        val subject = store()
        subject.allow("a")
        subject.allow("b")

        subject.clear()

        assertTrue(subject.allowed().isEmpty())
    }

    @Test
    fun `no part file is left behind`() {
        val file = File(tmp.root, "perms.json")
        store(file).allow("a")

        assertFalse(File(tmp.root, "perms.json.part").exists())
        assertTrue(file.exists())
    }
}
