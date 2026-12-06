package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileEditToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Fixture(val sandbox: Sandbox, val journal: FileReadJournal, val snapshots: FileSnapshotStore)

    private fun fixture(): Fixture {
        val sandbox = Sandbox.under(tmp.root)
        val journal = FileReadJournal()
        val snapshots = FileSnapshotStore(File(tmp.root, "snapshots"))
        return Fixture(sandbox, journal, snapshots)
    }

    private suspend fun read(fixture: Fixture, path: String): ToolResult =
        FileReadTool(fixture.sandbox, journal = fixture.journal).execute("""{"path":"$path"}""")

    @Test
    fun `edit refuses a file that was not read in this run`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "notes.txt").apply { writeText("alpha") }

        val result = FileEditTool(fixture.sandbox, fixture.journal).execute(
            """{"path":"notes.txt","old_string":"alpha","new_string":"beta"}""",
        )

        assertTrue((result as ToolResult.Failure).message.contains("read it with file_read first"))
        assertEquals("alpha", file.readText())
    }

    @Test
    fun `edit applies after a read and records the new digest`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "notes.txt").apply { writeText("alpha beta") }
        assertTrue(read(fixture, "notes.txt") is ToolResult.Success)

        val result = FileEditTool(fixture.sandbox, fixture.journal)
            .execute("""{"path":"notes.txt","old_string":"beta","new_string":"gamma"}""")

        assertTrue(result is ToolResult.Success)
        assertEquals("alpha gamma", file.readText())
        assertEquals(sha256Hex(file.readBytes()), fixture.journal.digestOf(file))
        assertTrue((result as ToolResult.Success).content.contains("sha256"))
    }

    @Test
    fun `edit rejects an expected sha that no longer matches the disk`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "notes.txt").apply { writeText("alpha") }
        read(fixture, "notes.txt")
        val stale = sha256Hex("alpha".toByteArray())
        file.writeText("something else")

        val result = FileEditTool(fixture.sandbox, fixture.journal).execute(
            """{"path":"notes.txt","old_string":"alpha","new_string":"beta","expected_sha256":"$stale"}""",
        )

        assertTrue((result as ToolResult.Failure).message.contains("changed since it was read"))
        assertEquals("something else", file.readText())
    }

    @Test
    fun `edit rejects a stale expected sha even after a fresh read`() = runBlocking {
        val fixture = fixture()
        File(fixture.sandbox.root, "notes.txt").writeText("alpha")
        read(fixture, "notes.txt")

        val result = FileEditTool(fixture.sandbox, fixture.journal).execute(
            """{"path":"notes.txt","old_string":"alpha","new_string":"beta","expected_sha256":"${"0".repeat(64)}"}""",
        )

        assertTrue((result as ToolResult.Failure).message.contains("concurrent change was rejected"))
        assertEquals("alpha", File(fixture.sandbox.root, "notes.txt").readText())
    }

    @Test
    fun `edit refuses an ambiguous match instead of guessing`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "dup.txt").apply { writeText("a\na\n") }
        read(fixture, "dup.txt")

        val result = FileEditTool(fixture.sandbox, fixture.journal)
            .execute("""{"path":"dup.txt","old_string":"a","new_string":"b"}""")

        assertTrue((result as ToolResult.Failure).message.contains("appears 2 times"))
        assertEquals("a\na\n", file.readText())
    }

    @Test
    fun `edit refuses a path outside the sandbox`() = runBlocking {
        val fixture = fixture()

        val result = FileEditTool(fixture.sandbox, fixture.journal)
            .execute("""{"path":"../escape.txt","old_string":"a","new_string":"b"}""")

        assertTrue((result as ToolResult.Failure).message.contains("traversal"))
    }

    @Test
    fun `multi edit applies every patch in one write`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "multi.txt").apply { writeText("one two three") }
        read(fixture, "multi.txt")

        val result = FileMultiEditTool(fixture.sandbox, fixture.journal, fixture.snapshots).execute(
            """{"path":"multi.txt","patches":[
              {"old_string":"one","new_string":"1"},
              {"old_string":"two","new_string":"2"},
              {"old_string":"three","new_string":"3"}]}""",
        )

        assertTrue(result is ToolResult.Success)
        assertEquals("1 2 3", file.readText())
        assertTrue((result as ToolResult.Success).content.contains("3 patch(es)"))
    }

    @Test
    fun `multi edit leaves the file untouched when any patch misses`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "multi.txt").apply { writeText("one two") }
        read(fixture, "multi.txt")

        val result = FileMultiEditTool(fixture.sandbox, fixture.journal, fixture.snapshots).execute(
            """{"path":"multi.txt","patches":[
              {"old_string":"one","new_string":"1"},
              {"old_string":"missing","new_string":"x"}]}""",
        )

        assertTrue((result as ToolResult.Failure).message.contains("patch 2"))
        assertEquals("one two", file.readText())
        assertTrue(fixture.snapshots.versions("multi.txt").isEmpty())
    }

    @Test
    fun `multi edit refuses an empty patch list`() = runBlocking {
        val fixture = fixture()
        File(fixture.sandbox.root, "multi.txt").writeText("one")
        read(fixture, "multi.txt")

        val result = FileMultiEditTool(fixture.sandbox, fixture.journal)
            .execute("""{"path":"multi.txt","patches":[]}""")

        assertTrue((result as ToolResult.Failure).message.contains("patches"))
    }

    @Test
    fun `snapshot lists the version an edit replaced and restores it`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "history.txt").apply { writeText("first") }
        read(fixture, "history.txt")
        FileEditTool(fixture.sandbox, fixture.journal, fixture.snapshots)
            .execute("""{"path":"history.txt","old_string":"first","new_string":"second"}""")

        val listed = FileSnapshotTool(fixture.sandbox, fixture.journal, fixture.snapshots)
            .execute("""{"path":"history.txt"}""")
        assertTrue((listed as ToolResult.Success).content.contains("1 snapshot(s)"))
        val id = fixture.snapshots.versions("history.txt").single().id

        val restored = FileSnapshotTool(fixture.sandbox, fixture.journal, fixture.snapshots)
            .execute("""{"path":"history.txt","action":"restore","snapshot":"$id"}""")

        assertTrue(restored is ToolResult.Success)
        assertEquals("first", file.readText())
    }

    @Test
    fun `snapshot restore refuses a file that was never read`() = runBlocking {
        val fixture = fixture()
        val file = File(fixture.sandbox.root, "history.txt").apply { writeText("first") }
        val id = fixture.snapshots.snapshot("history.txt", "first".toByteArray()).id
        file.writeText("tampered")

        val result = FileSnapshotTool(fixture.sandbox, fixture.journal, fixture.snapshots)
            .execute("""{"path":"history.txt","action":"restore","snapshot":"$id"}""")

        assertTrue((result as ToolResult.Failure).message.contains("read it with file_read first"))
        assertEquals("tampered", file.readText())
    }

    @Test
    fun `clearing the journal at a run boundary forgets the earlier read`() = runBlocking {
        val fixture = fixture()
        File(fixture.sandbox.root, "notes.txt").writeText("alpha")
        read(fixture, "notes.txt")
        fixture.journal.clear()

        val result = FileEditTool(fixture.sandbox, fixture.journal)
            .execute("""{"path":"notes.txt","old_string":"alpha","new_string":"beta"}""")

        assertTrue((result as ToolResult.Failure).message.contains("read it with file_read first"))
        assertEquals("alpha", File(fixture.sandbox.root, "notes.txt").readText())
    }

    @Test
    fun `snapshot restore refuses an unknown id`() = runBlocking {
        val fixture = fixture()
        File(fixture.sandbox.root, "history.txt").writeText("first")
        read(fixture, "history.txt")

        val result = FileSnapshotTool(fixture.sandbox, fixture.journal, fixture.snapshots)
            .execute("""{"path":"history.txt","action":"restore","snapshot":"nope"}""")

        assertTrue((result as ToolResult.Failure).message.contains("no snapshot"))
        assertFalse(File(fixture.sandbox.root, "history.txt.part").exists())
    }
}
