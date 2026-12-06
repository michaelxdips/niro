package com.niro.chat.data

import com.niro.core.tools.PermissionScope
import com.niro.core.tools.ToolGrant
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The three scopes a confirmation can be answered with, and what each one is allowed to outlive. */
class ToolPermissionScopeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(file: File = File(tmp.root, "perms.json")) = ToolPermissionStore(file)

    @Test
    fun `a once grant applies to a single call and is then spent`() {
        val subject = store()
        subject.grant("file_write", PermissionScope.ONCE)

        assertTrue(subject.isAllowed("file_write", "conv-1"))
        assertTrue(subject.takeOnce("file_write"))
        assertFalse("the second call must ask again", subject.isAllowed("file_write", "conv-1"))
        assertFalse(subject.takeOnce("file_write"))
    }

    @Test
    fun `a once grant does not survive a new instance`() {
        val file = File(tmp.root, "perms.json")
        store(file).grant("file_write", PermissionScope.ONCE)

        assertFalse(store(file).isAllowed("file_write", "conv-1"))
    }

    @Test
    fun `a conversation grant is bound to its conversation`() {
        val subject = store()
        subject.grant("pdf_create", PermissionScope.CONVERSATION, conversationId = "conv-a")

        assertTrue(subject.isAllowed("pdf_create", "conv-a"))
        assertFalse(subject.isAllowed("pdf_create", "conv-b"))
        assertEquals(
            listOf(ToolGrant("pdf_create", PermissionScope.CONVERSATION, "conv-a")),
            subject.grants(),
        )
    }

    @Test
    fun `an always grant survives the process`() {
        val file = File(tmp.root, "perms.json")
        store(file).grant("file_write", PermissionScope.ALWAYS)

        assertTrue(store(file).isAllowed("file_write"))
        assertTrue(store(file).isAllowed("file_write", "anything"))
    }

    @Test
    fun `revoking one scope leaves the same tool at another scope intact`() {
        val subject = store()
        subject.grant("file_write", PermissionScope.ALWAYS)
        subject.grant("file_write", PermissionScope.CONVERSATION, conversationId = "conv-a")
        subject.grant("pdf_create", PermissionScope.CONVERSATION, conversationId = "conv-a")

        subject.revoke(ToolGrant("file_write", PermissionScope.CONVERSATION, "conv-a"))

        assertEquals(
            "only the conversation grant is gone",
            listOf(ToolGrant("file_write", PermissionScope.ALWAYS)),
            subject.grants().filter { it.tool == "file_write" },
        )
        assertTrue("the ALWAYS grant is untouched", subject.isAllowed("file_write"))
        assertFalse(
            "the other tool's conversation grant is untouched too",
            subject.grants().none { it.tool == "pdf_create" },
        )
    }

    @Test
    fun `revoking a tool removes it from every scope`() {
        val subject = store()
        subject.grant("file_write", PermissionScope.ALWAYS)
        subject.grant("file_write", PermissionScope.ONCE)
        subject.grant("file_write", PermissionScope.CONVERSATION, conversationId = "conv-a")

        subject.revoke("file_write")

        assertTrue(subject.grants().isEmpty())
        assertFalse(subject.isAllowed("file_write", "conv-a"))
    }

    @Test
    fun `revoke all empties the file and the one shot set`() {
        val subject = store()
        subject.grant("a", PermissionScope.ALWAYS)
        subject.grant("b", PermissionScope.ONCE)

        subject.revokeAll()

        assertTrue(subject.allowed().isEmpty())
        assertTrue(subject.grants().isEmpty())
    }

    @Test
    fun `a version 1 file is read as always grants instead of being thrown away`() {
        val file = File(tmp.root, "perms.json").apply { writeText("""["file_write","pdf_create"]""") }

        val subject = store(file)

        assertTrue(subject.isAllowed("file_write"))
        assertEquals(
            listOf(
                ToolGrant("file_write", PermissionScope.ALWAYS),
                ToolGrant("pdf_create", PermissionScope.ALWAYS),
            ),
            subject.grants(),
        )
    }

    @Test
    fun `the stored document keeps its version marker and no one shot`() {
        val file = File(tmp.root, "perms.json")
        val subject = store(file)
        subject.grant("file_write", PermissionScope.ALWAYS)
        subject.grant("pdf_create", PermissionScope.ONCE)

        val raw = file.readText()

        assertTrue(raw.contains("\"version\": 2"))
        assertTrue(raw.contains("file_write"))
        assertFalse("a one-shot approval must never reach the disk", raw.contains("pdf_create"))
    }
}
