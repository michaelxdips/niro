package com.niro.chat.viewmodel

import com.niro.chat.R
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.files.FileVersion
import com.niro.chat.data.files.FileVersionStore
import com.niro.chat.data.saf.SafEntry
import com.niro.chat.data.saf.SafFailure
import com.niro.chat.data.saf.SafMountHealth
import com.niro.chat.data.saf.SafResult
import com.niro.chat.data.saf.WorkspaceAccess
import com.niro.chat.data.saf.WorkspaceBrowser
import com.niro.chat.data.saf.WorkspaceMount
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Files explorer logic: sandbox listing and preview through the containment guard, workspace listing
 * through the SAF browser interface, and a revert that snapshots the content it replaces.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModelTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun filesViewModel(
        workspace: FakeWorkspace = FakeWorkspace(),
        versions: FileVersionStore? = FakeVersions(),
    ) = FilesViewModel(ArtifactSandbox(temporary.root), workspace, versions, io = dispatcher)

    @Test
    fun `the sandbox root lists folders before files`() {
        temporary.newFolder("sub")
        temporary.newFile("b.txt").writeText("hello")

        val viewModel = filesViewModel()

        assertEquals(listOf("sub", "b.txt"), viewModel.state.value.entries.map { it.name })
        assertTrue(viewModel.state.value.entries.first().isDirectory)
        assertFalse(viewModel.state.value.loading)
        assertEquals("/", viewModel.state.value.pathText)
    }

    @Test
    fun `a nested folder is opened and closed by updating the path`() {
        temporary.newFolder("sub")
        File(temporary.root, "sub/inside.txt").writeText("nested")
        val viewModel = filesViewModel()

        viewModel.open(viewModel.state.value.entries.first())
        assertEquals("sub", viewModel.state.value.pathText)
        assertEquals(listOf("inside.txt"), viewModel.state.value.entries.map { it.name })

        viewModel.navigateUp()
        assertEquals("/", viewModel.state.value.pathText)
        assertEquals(listOf("sub"), viewModel.state.value.entries.map { it.name })
    }

    @Test
    fun `opening a text file previews its content and a binary file says so`() {
        temporary.newFile("b.txt").writeText("hello")
        temporary.newFile("bin.dat").writeBytes(byteArrayOf(0, 1, 2))
        val viewModel = filesViewModel()

        viewModel.openFile("b.txt")
        assertEquals("hello", viewModel.state.value.preview?.text)
        assertFalse(viewModel.state.value.preview!!.binary)

        viewModel.openFile("bin.dat")
        assertTrue(viewModel.state.value.preview!!.binary)
        assertNull(viewModel.state.value.preview!!.text)
    }

    @Test
    fun `reverting restores the stored bytes and keeps the replaced content as a version`() = runTest {
        val file = temporary.newFile("b.txt")
        file.writeText("new")
        val versions = FakeVersions()
        val original = versions.snapshot("sandbox:b.txt", "old".toByteArray())!!
        val viewModel = filesViewModel(versions = versions)

        viewModel.openFile("b.txt")
        assertEquals(1, viewModel.state.value.versions.size)

        viewModel.revert(original.id)

        assertEquals("old", file.readText())
        assertEquals("old", viewModel.state.value.preview?.text)
        assertEquals(
            "the replaced content is captured before the write, so the revert itself can be undone",
            2,
            versions.stored["sandbox:b.txt"]!!.size,
        )
        assertEquals(2, viewModel.state.value.versions.size)
    }

    @Test
    fun `the workspace source lists the mounted folder through the browser`() {
        val workspace = FakeWorkspace(
            directories = mapOf(
                "" to listOf(
                    SafEntry("docs", "docs", isDirectory = true, sizeBytes = 0L, lastModifiedEpochMs = 0L, mimeType = "inode/directory"),
                    SafEntry("a.md", "a.md", isDirectory = false, sizeBytes = 4L, lastModifiedEpochMs = 0L, mimeType = "text/markdown"),
                ),
            ),
        )
        val viewModel = filesViewModel(workspace = workspace)

        viewModel.selectSource(FilesSource.WORKSPACE)

        assertEquals(FilesSource.WORKSPACE, viewModel.state.value.source)
        assertEquals(listOf("docs", "a.md"), viewModel.state.value.entries.map { it.name })
        assertEquals(SafMountHealth.MOUNTED, viewModel.state.value.workspaceHealth)
        assertEquals("Fake workspace", viewModel.state.value.workspaceLabel)
    }

    @Test
    fun `a revoked grant is reported instead of an empty folder`() {
        val workspace = FakeWorkspace(
            health = SafMountHealth.PERMISSION_REVOKED,
            childrenFailure = SafFailure.PermissionRevoked,
        )
        val viewModel = filesViewModel(workspace = workspace)

        viewModel.selectSource(FilesSource.WORKSPACE)

        assertEquals(SafMountHealth.PERMISSION_REVOKED, viewModel.state.value.workspaceHealth)
        assertTrue(viewModel.state.value.error!!.contains("revoked"))
        assertTrue(viewModel.state.value.entries.isEmpty())
    }

    @Test
    fun `without a bound version store the history is absent and the action says so`() {
        temporary.newFile("b.txt").writeText("hello")
        val viewModel = filesViewModel(versions = null)

        viewModel.openFile("b.txt")
        assertFalse(viewModel.state.value.versionsBound)
        assertTrue(viewModel.state.value.versions.isEmpty())

        viewModel.snapshotCurrent()
        assertTrue(viewModel.state.value.message!!.contains("not available"))
    }

    @Test
    fun `trees with the same label and path have separate histories and reconnect retains history`() {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "alpha document")
        val viewModel = filesViewModel(workspace)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.openFile("report.txt")
        viewModel.snapshotCurrent()
        val alphaVersion = viewModel.state.value.versions.single()

        workspace.remount("beta")
        workspace.put("report.txt", "beta document")
        viewModel.refreshMount()
        assertNull(viewModel.state.value.preview)
        viewModel.openFile("report.txt")
        assertEquals("beta document", viewModel.state.value.preview?.text)
        assertTrue(viewModel.state.value.versions.isEmpty())
        viewModel.revert(alphaVersion.id)
        assertEquals(R.string.niro_files_restore_version_error, viewModel.state.value.errorRes)
        assertTrue(workspace.writes.isEmpty())
        viewModel.snapshotCurrent()
        val betaVersion = viewModel.state.value.versions.single()

        workspace.remount("alpha")
        viewModel.refreshMount()
        viewModel.openFile("report.txt")
        assertEquals("alpha document", viewModel.state.value.preview?.text)
        assertEquals(listOf(alphaVersion), viewModel.state.value.versions)
        assertFalse(viewModel.state.value.versions.contains(betaVersion))
    }

    @Test
    fun `a remount during preview drops old bytes even when the tree identity did not change`() {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "old session bytes")
        val viewModel = filesViewModel(workspace)
        viewModel.selectSource(FilesSource.WORKSPACE)
        workspace.afterRead = {
            workspace.remount("alpha")
            workspace.put("report.txt", "new session bytes")
            workspace.afterRead = null
        }

        viewModel.openFile("report.txt")

        assertNull(viewModel.state.value.preview)
        assertFalse(viewModel.state.value.loading)
        assertEquals("/", viewModel.state.value.pathText)
        viewModel.openFile("report.txt")
        assertEquals("new session bytes", viewModel.state.value.preview?.text)
    }

    @Test
    fun `a disconnect while preview history is loading invalidates both bytes and history`() = runTest {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "old content")
        val store = FakeVersions()
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        val resume = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        store.beforeVersions = { entered.complete(Unit); resume.await() }
        viewModel.openFile("report.txt")
        entered.await()

        workspace.health = SafMountHealth.NOT_MOUNTED
        viewModel.refreshMount()
        resume.complete(Unit)

        assertEquals(SafMountHealth.NOT_MOUNTED, viewModel.state.value.workspaceHealth)
        assertNull(viewModel.state.value.preview)
        assertTrue(viewModel.state.value.versions.isEmpty())
        assertFalse(viewModel.state.value.loading)
    }

    @Test
    fun `switching trees during undo persistence cannot write to either tree or publish stale history`() = runTest {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "alpha current")
        val store = FakeVersions()
        val key = versionKey(FilesSource.WORKSPACE, "report.txt", workspace.mount.treeUri)
        val old = store.snapshot(key, "old".toByteArray())!!
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.openFile("report.txt")
        val resume = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        store.beforeSnapshot = { entered.complete(Unit); resume.await() }
        viewModel.revert(old.id)
        entered.await()

        workspace.remount("beta")
        workspace.put("report.txt", "beta current")
        resume.complete(Unit)

        assertTrue(workspace.writes.isEmpty())
        assertEquals("alpha current", workspace.text("alpha", "report.txt"))
        assertEquals("beta current", workspace.text("beta", "report.txt"))
        assertNull(viewModel.state.value.preview)
        assertNull(viewModel.state.value.messageRes)
        assertFalse(viewModel.state.value.canRetry)
        viewModel.openFile("report.txt")
        assertTrue(viewModel.state.value.versions.isEmpty())
    }

    @Test
    fun `switching trees during a standalone snapshot cannot publish its success to the new tree`() = runTest {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "alpha current")
        val store = FakeVersions()
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.openFile("report.txt")
        val resume = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        store.beforeSnapshot = { entered.complete(Unit); resume.await() }
        viewModel.snapshotCurrent()
        entered.await()

        workspace.remount("beta")
        workspace.put("report.txt", "beta current")
        resume.complete(Unit)

        assertNull(viewModel.state.value.preview)
        assertNull(viewModel.state.value.messageRes)
        assertTrue(viewModel.state.value.versions.isEmpty())
        assertEquals(setOf(versionKey(FilesSource.WORKSPACE, "report.txt", FakeWorkspace.treeUri("alpha"))), store.stored.keys)
    }

    @Test
    fun `read-only mounts allow preview and local snapshot but never start revert`() {
        val workspace = FakeWorkspace()
        workspace.remount("alpha", writable = false)
        workspace.put("report.txt", "current")
        val store = FakeVersions()
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.openFile("report.txt")
        viewModel.snapshotCurrent()
        val version = viewModel.state.value.versions.single()
        assertFalse(viewModel.state.value.canRevert)
        assertEquals("current", viewModel.state.value.preview?.text)

        viewModel.revert(version.id)

        assertEquals(R.string.niro_files_read_only_revert, viewModel.state.value.errorRes)
        assertFalse(viewModel.state.value.canRetry)
        assertTrue(store.reverts.isEmpty())
        assertTrue(workspace.writes.isEmpty())
    }

    @Test
    fun `revert aborts when current bytes cannot be read or undo snapshot is refused or throws`() = runTest {
        val workspace = FakeWorkspace()
        workspace.put("report.txt", "current")
        val store = FakeVersions()
        val key = versionKey(FilesSource.WORKSPACE, "report.txt", workspace.mount.treeUri)
        val old = store.snapshot(key, "old".toByteArray())!!
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.openFile("report.txt")

        workspace.readFailure = SafFailure.Io("offline")
        viewModel.revert(old.id)
        assertEquals(R.string.niro_files_restore_undo_error, viewModel.state.value.errorRes)
        assertTrue(workspace.writes.isEmpty())
        assertEquals(1, store.stored.getValue(key).size)

        workspace.readFailure = null
        store.atCapacity = true
        viewModel.retry()
        assertEquals(R.string.niro_files_restore_undo_error, viewModel.state.value.errorRes)
        assertTrue(workspace.writes.isEmpty())

        store.atCapacity = false
        store.beforeSnapshot = { throw IOException("disk unavailable") }
        viewModel.retry()
        assertEquals(R.string.niro_files_restore_undo_error, viewModel.state.value.errorRes)
        assertTrue(workspace.writes.isEmpty())
        assertEquals("current", workspace.text("alpha", "report.txt"))

        store.beforeSnapshot = {}
        workspace.beforeWrite = { assertEquals("current", store.stored.getValue(key).first().second.decodeToString()) }
        viewModel.retry()
        assertEquals(List(4) { key to old.id }, store.reverts)
        assertEquals("old", workspace.text("alpha", "report.txt"))
        assertEquals("old", viewModel.state.value.preview?.text)
    }

    @Test
    fun `Retry repeats the exact nested preview and a mount change clears its retry`() {
        val workspace = FakeWorkspace(directories = mapOf("" to listOf(folder("docs")), "docs" to emptyList()))
        workspace.put("docs/report.txt", "nested")
        val viewModel = filesViewModel(workspace)
        viewModel.selectSource(FilesSource.WORKSPACE)
        viewModel.open(viewModel.state.value.entries.single())
        workspace.readFailure = SafFailure.Io("temporarily offline")
        viewModel.openFile("report.txt")
        assertTrue(viewModel.state.value.canRetry)
        assertNull(viewModel.state.value.preview)

        workspace.readFailure = null
        viewModel.retry()
        assertEquals("nested", viewModel.state.value.preview?.text)
        assertEquals(listOf("docs/report.txt", "docs/report.txt"), workspace.reads.map { it.second })
        assertEquals(listOf("", "docs"), workspace.listings)

        workspace.readFailure = SafFailure.Io("offline")
        viewModel.openFile("report.txt")
        workspace.remount("beta")
        viewModel.refreshMount()
        viewModel.retry()
        assertFalse(viewModel.state.value.canRetry)
        assertEquals("/", viewModel.state.value.pathText)
        assertEquals(3, workspace.reads.size)
    }

    @Test
    fun `Retry repeats a failed directory listing and standalone snapshot`() {
        val workspace = FakeWorkspace(directories = mapOf("" to listOf(folder("docs")), "docs" to emptyList()))
        workspace.put("docs/report.txt", "current")
        val store = FakeVersions()
        val viewModel = filesViewModel(workspace, store)
        viewModel.selectSource(FilesSource.WORKSPACE)
        workspace.childrenFailure = SafFailure.Io("offline")
        viewModel.open(viewModel.state.value.entries.single())
        workspace.childrenFailure = null
        viewModel.retry()
        assertEquals(listOf("", "docs", "docs"), workspace.listings)

        viewModel.openFile("report.txt")
        store.atCapacity = true
        viewModel.snapshotCurrent()
        assertEquals(R.string.niro_files_snapshot_save_error, viewModel.state.value.errorRes)
        store.atCapacity = false
        viewModel.retry()
        assertEquals(listOf("docs/report.txt", "docs/report.txt", "docs/report.txt"), workspace.reads.map { it.second })
        assertEquals(1, viewModel.state.value.versions.size)
        assertEquals(R.string.niro_files_version_saved, viewModel.state.value.messageRes)
    }

    private fun folder(name: String) = SafEntry(name, name, true, 0L, 0L, "inode/directory")

    private class FakeWorkspace(
        var health: SafMountHealth = SafMountHealth.MOUNTED,
        private val directories: Map<String, List<SafEntry>> = mapOf("" to emptyList()),
        var childrenFailure: SafFailure? = null,
    ) : WorkspaceBrowser {
        private var session = 0
        var mount = WorkspaceMount(treeUri("alpha"), session.toString(), writable = true)
            private set
        private val files = mutableMapOf<Pair<String, String>, ByteArray>()
        val listings = mutableListOf<String>()
        val reads = mutableListOf<Pair<WorkspaceMount, String>>()
        val writes = mutableListOf<Pair<WorkspaceMount, String>>()
        var afterRead: (() -> Unit)? = null
        var beforeWrite: (() -> Unit)? = null
        var readFailure: SafFailure? = null

        fun remount(tree: String, writable: Boolean = true) {
            mount = WorkspaceMount(treeUri(tree), (++session).toString(), writable)
            health = SafMountHealth.MOUNTED
        }

        fun put(path: String, content: String) { files[mount.treeUri to path] = content.toByteArray() }

        fun text(tree: String, path: String) = files[treeUri(tree) to path]?.decodeToString()

        override fun access() = WorkspaceAccess(health, mount.takeIf { health == SafMountHealth.MOUNTED })

        override fun mountLabel(mount: WorkspaceMount): String = "Fake workspace"

        override fun children(mount: WorkspaceMount, relativePath: String): SafResult<List<SafEntry>> {
            listings += relativePath
            childrenFailure?.let { return SafResult.Failed(it) }
            val entries = directories[relativePath] ?: return SafResult.Failed(SafFailure.NotFound(relativePath))
            return SafResult.Ok(entries)
        }

        override fun readBytes(mount: WorkspaceMount, relativePath: String): SafResult<ByteArray> {
            reads += mount to relativePath
            readFailure?.let { return SafResult.Failed(it) }
            val content = files[mount.treeUri to relativePath] ?: return SafResult.Failed(SafFailure.NotFound(relativePath))
            afterRead?.invoke()
            return SafResult.Ok(content)
        }

        override fun writeBytes(mount: WorkspaceMount, relativePath: String, bytes: ByteArray): SafResult<Unit> {
            writes += mount to relativePath
            beforeWrite?.invoke()
            files[mount.treeUri to relativePath] = bytes
            return SafResult.Ok(Unit)
        }

        companion object {
            fun treeUri(tree: String) = "content://provider/tree/$tree"
        }
    }

    private class FakeVersions : FileVersionStore {
        val stored = mutableMapOf<String, MutableList<Pair<String, ByteArray>>>()
        val reverts = mutableListOf<Pair<String, String>>()
        var beforeVersions: suspend () -> Unit = {}
        var beforeSnapshot: suspend () -> Unit = {}
        var atCapacity = false
        private var nextId = 1

        override suspend fun versions(key: String): List<FileVersion> {
            beforeVersions()
            return stored[key].orEmpty().map { (id, bytes) ->
                FileVersion(id = id, createdAtEpochMs = 1_000L, sizeBytes = bytes.size.toLong())
            }
        }

        override suspend fun snapshot(key: String, content: ByteArray): FileVersion? {
            beforeSnapshot()
            if (atCapacity) return null
            val id = "v" + nextId++
            stored.getOrPut(key) { mutableListOf() }.add(0, id to content)
            return FileVersion(id = id, createdAtEpochMs = 1_000L, sizeBytes = content.size.toLong())
        }

        override suspend fun revert(key: String, versionId: String): ByteArray? {
            reverts += key to versionId
            return stored[key]?.firstOrNull { (id, _) -> id == versionId }?.second
        }
    }
}
