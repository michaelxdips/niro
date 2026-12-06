package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.ToolTier
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The set is registered with the tiers it promises, so the app does not have to remember them. */
class BuiltinToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `register exposes every builtin tool with a schema`() {
        val registry = ToolRegistry()

        BuiltinTools.register(registry, tmp.root)

        assertEquals(BuiltinTools.tiers.keys.sorted(), registry.names().sorted())
        assertEquals(32, registry.names().size)
        assertTrue(registry.schemas().values.none { it.isBlank() })
    }

    @Test
    fun `anything that destroys or replaces data asks first`() {
        val authorization = BuiltinTools.authorization()

        for (tool in listOf(
            BuiltinTools.READ_FILE, BuiltinTools.LIST_FILES, BuiltinTools.GLOB_FILES,
            BuiltinTools.GREP_FILES, BuiltinTools.FILE_INFO, BuiltinTools.WEB_FETCH, BuiltinTools.CSV_READ,
            BuiltinTools.PDF_EXTRACT, BuiltinTools.DOCX_READ, BuiltinTools.MEMORY_SEARCH, BuiltinTools.TODO_LIST, BuiltinTools.XLSX_READ,
            BuiltinTools.WEB_SEARCH, BuiltinTools.CLARIFY, BuiltinTools.DEVICE_INFO,
            BuiltinTools.SESSION_SEARCH, BuiltinTools.CONTEXT_COMPACT, BuiltinTools.DELEGATE_TASK,
        )) {
            assertEquals("$tool should run unattended", ToolTier.READ_ONLY, authorization.tierFor(tool))
        }
        for (tool in listOf(
            BuiltinTools.WRITE_FILE, BuiltinTools.EDIT_FILE, BuiltinTools.MULTI_EDIT_FILE,
            BuiltinTools.FILE_SNAPSHOT, BuiltinTools.DELETE_FILE, BuiltinTools.MOVE_FILE,
            BuiltinTools.ZIP, BuiltinTools.UNZIP, BuiltinTools.PDF_CREATE,
            BuiltinTools.MEMORY_WRITE, BuiltinTools.TODO_UPDATE, BuiltinTools.FILE_COPY,
        )) {
            assertEquals("$tool must ask", ToolTier.CONFIRM, authorization.tierFor(tool))
        }
    }

    @Test
    fun `the sandbox is created under the given base`() {
        val sandbox = BuiltinTools.register(ToolRegistry(), tmp.root)

        assertTrue(sandbox.root.isDirectory)
        assertEquals("tool-sandbox", sandbox.root.name)
    }

    @Test
    fun `registered file_edit shares the read journal with file_read`() = runBlocking {
        val registry = ToolRegistry()
        val sandbox = BuiltinTools.register(registry, tmp.root)
        File(sandbox.root, "notes.txt").writeText("alpha")
        val edit = registry.get(BuiltinTools.EDIT_FILE)!!
        val args = """{"path":"notes.txt","old_string":"alpha","new_string":"beta"}"""

        val refused = edit.execute(args)
        assertTrue("edit before read must be refused", refused is ToolResult.Failure)

        assertTrue(registry.get(BuiltinTools.READ_FILE)!!.execute("""{"path":"notes.txt"}""") is ToolResult.Success)
        assertTrue(edit.execute(args) is ToolResult.Success)
        assertEquals("beta", File(sandbox.root, "notes.txt").readText())
    }
}
