package com.niro.chat.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.R
import com.niro.chat.data.artifact.ArtifactResolution
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.files.FileVersion
import com.niro.chat.data.files.FileVersionStore
import com.niro.chat.data.saf.SafFailure
import com.niro.chat.data.saf.SafMountHealth
import com.niro.chat.data.saf.SafPath
import com.niro.chat.data.saf.SafResult
import com.niro.chat.data.saf.WorkspaceAccess
import com.niro.chat.data.saf.WorkspaceBrowser
import com.niro.chat.data.saf.failureOrNull
import com.niro.chat.data.saf.message
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The two roots the explorer can show. Values are stable; [label] is used in test tags. */
enum class FilesSource(val label: String) {
    SANDBOX("Sandbox"),
    WORKSPACE("Workspace"),
}

data class FilesEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedEpochMs: Long,
)

data class FilesPreview(
    val name: String,
    val relativePath: String,
    val sizeBytes: Long,
    /** Null for a binary file; the screen then says so instead of rendering replacement characters. */
    val text: String?,
    val binary: Boolean,
)

data class FilesUiState(
    val source: FilesSource = FilesSource.SANDBOX,
    val path: List<String> = emptyList(),
    val entries: List<FilesEntry> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val preview: FilesPreview? = null,
    val versions: List<FileVersion> = emptyList(),
    val versionsBound: Boolean = false,
    val workspaceHealth: SafMountHealth = SafMountHealth.NOT_MOUNTED,
    val workspaceLabel: String? = null,
    val message: String? = null,
    val workspaceWritable: Boolean = false,
    val canRetry: Boolean = false,
    @StringRes val errorRes: Int? = null,
    @StringRes val messageRes: Int? = null,
) {
    val pathText: String get() = if (path.isEmpty()) "/" else path.joinToString("/")
    val canGoUp: Boolean get() = path.isNotEmpty()
    val canRevert: Boolean get() = source == FilesSource.SANDBOX || workspaceWritable
}

/** The grant session and display label can change; the tree URI alone identifies workspace history. */
internal fun versionKey(source: FilesSource, relativePath: String, treeUri: String? = null): String =
    when (source) {
        FilesSource.SANDBOX -> "sandbox:$relativePath"
        FilesSource.WORKSPACE -> {
            val treeHash = MessageDigest.getInstance("SHA-256").digest(requireNotNull(treeUri).toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            "workspace:$treeHash:$relativePath"
        }
    }

/** The explorer only passes relative SAF paths to operations bound to the captured grant. */
class FilesViewModel(
    private val sandbox: ArtifactSandbox,
    private val workspace: WorkspaceBrowser,
    private val versionStore: FileVersionStore? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(FilesUiState(versionsBound = versionStore != null))
    val state: StateFlow<FilesUiState> = _state.asStateFlow()

    // Main owns the request state. Blocking provider calls run on IO and cannot publish directly.
    private var access = WorkspaceAccess(SafMountHealth.NOT_MOUNTED)
    private var operationJob: Job? = null
    private var refreshJob: Job? = null
    private var failedOperation: Operation? = null

    private data class Root(val source: FilesSource, val access: WorkspaceAccess? = null)

    private sealed interface Operation {
        val root: Root

        data class Directory(override val root: Root, val path: String) : Operation
        data class Preview(override val root: Root, val name: String, val path: String) : Operation
        data class Snapshot(override val root: Root, val preview: FilesPreview) : Operation
        data class Revert(override val root: Root, val preview: FilesPreview, val versionId: String) : Operation
    }

    private sealed interface Result {
        data class Directory(val entries: List<FilesEntry>) : Result
        data class Preview(val preview: FilesPreview, val versions: List<FileVersion>) : Result
        data class Versioned(val versions: List<FileVersion>, @StringRes val message: Int, val preview: FilesPreview? = null) : Result
        data class Failure(val reason: String? = null, @StringRes val resource: Int? = null, val retryable: Boolean = true) : Result
    }

    init {
        refreshMount()
        reload()
    }

    /** Called after the picker adopts or releases a grant, and when entering the workspace. */
    fun refreshMount() = refreshMount(reloadDirectory = false)

    private fun refreshMount(reloadDirectory: Boolean) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val current = withContext(io) { workspace.access() }
            val changed = applyAccess(current)
            if (_state.value.source == FilesSource.WORKSPACE && (changed || reloadDirectory)) loadDirectory()
            val mount = current.mount ?: return@launch
            val label = withContext(io) { workspace.mountLabel(mount) }
            if (access == current) _state.update { it.copy(workspaceLabel = label) }
        }
    }

    private fun applyAccess(current: WorkspaceAccess): Boolean {
        if (access == current) return false
        access = current
        if (_state.value.source == FilesSource.WORKSPACE) {
            operationJob?.cancel()
            failedOperation = null
            _state.update { it.resetDirectory(emptyList()).copy(message = null, messageRes = null) }
        }
        _state.update {
            it.copy(workspaceHealth = current.health, workspaceLabel = null, workspaceWritable = current.mount?.writable == true)
        }
        return true
    }

    fun selectSource(source: FilesSource) {
        if (_state.value.source == source) return
        operationJob?.cancel()
        failedOperation = null
        _state.update { it.resetDirectory(emptyList()).copy(source = source, message = null, messageRes = null) }
        reload()
    }

    fun open(entry: FilesEntry) {
        if (!entry.isDirectory) {
            openFile(entry.name)
        } else {
            _state.update { it.resetDirectory(it.path + entry.name) }
            loadDirectory()
        }
    }

    fun navigateUp() {
        if (_state.value.path.isEmpty()) return
        _state.update { it.resetDirectory(it.path.dropLast(1)) }
        loadDirectory()
    }

    fun reload() {
        if (_state.value.source == FilesSource.WORKSPACE) refreshMount(reloadDirectory = true) else loadDirectory()
    }

    private fun loadDirectory() = start(Operation.Directory(root(), SafPath.join(_state.value.path)))

    fun openFile(name: String) = start(Operation.Preview(root(), name, SafPath.join(_state.value.path + name)))

    fun closePreview() {
        operationJob?.cancel()
        failedOperation = null
        _state.update { it.copy(preview = null, versions = emptyList(), loading = false, error = null, errorRes = null, canRetry = false) }
    }

    fun snapshotCurrent() {
        val preview = _state.value.preview ?: return
        if (_state.value.loading) return
        if (versionStore == null) {
            note("Version history is not available in this build")
            return
        }
        start(Operation.Snapshot(root(), preview))
    }

    fun revert(versionId: String) {
        val preview = _state.value.preview ?: return
        if (_state.value.loading) return
        if (versionStore == null) {
            note("Version history is not available in this build")
            return
        }
        start(Operation.Revert(root(), preview, versionId))
    }

    fun retry() {
        val operation = failedOperation ?: return
        if (operation.root == root()) start(operation)
    }

    fun clearMessage() = _state.update { it.copy(message = null, messageRes = null) }

    /** Lets the screen report a failure it observed itself, such as a folder the picker refused. */
    fun note(message: String) = _state.update { it.copy(message = message, messageRes = null) }

    private fun root(): Root = _state.value.source.let { Root(it, access.takeIf { _ -> it == FilesSource.WORKSPACE }) }

    private fun FilesUiState.resetDirectory(path: List<String>): FilesUiState = copy(
        path = path, entries = emptyList(), preview = null, versions = emptyList(),
        loading = true, error = null, errorRes = null, canRetry = false,
    )

    private fun start(operation: Operation) {
        operationJob?.cancel()
        failedOperation = null
        val state = _state.value
        _state.value = state.copy(
            loading = true, error = null, errorRes = null, canRetry = false, message = null, messageRes = null,
            preview = if (operation is Operation.Preview) null else state.preview,
            versions = if (operation is Operation.Preview) emptyList() else state.versions,
        )
        operationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val (result, current) = withContext(io) {
                val captured = operation.root.access
                val result = if (captured == null || captured == workspace.access()) execute(operation, state.versions) else null
                result to captured?.let { workspace.access() }
            }
            if (current != null && current != operation.root.access) {
                // A replaced grant invalidates both results and the failed operation's Retry action.
                refreshMount(reloadDirectory = true)
                return@launch
            }
            if (result != null) publish(operation, result)
        }
        operationJob?.start()
    }

    private fun publish(operation: Operation, result: Result) {
        if (result is Result.Failure && result.retryable) failedOperation = operation
        _state.update {
            when (result) {
                is Result.Directory -> it.copy(loading = false, entries = result.entries)
                is Result.Preview -> it.copy(loading = false, preview = result.preview, versions = result.versions)
                is Result.Versioned -> it.copy(
                    loading = false, preview = result.preview ?: it.preview, versions = result.versions, messageRes = result.message,
                )
                is Result.Failure -> it.copy(
                    loading = false, error = result.reason, errorRes = result.resource, canRetry = result.retryable,
                    entries = if (operation is Operation.Directory) emptyList() else it.entries,
                )
            }
        }
    }

    private suspend fun execute(operation: Operation, previousVersions: List<FileVersion>): Result? = when (operation) {
        is Operation.Directory -> loadDirectory(operation)
        is Operation.Preview -> loadPreview(operation)
        is Operation.Snapshot -> snapshot(operation, previousVersions)
        is Operation.Revert -> revert(operation, previousVersions)
    }

    private fun loadDirectory(operation: Operation.Directory): Result {
        val (root, path) = operation
        if (root.source == FilesSource.WORKSPACE) {
            val mount = root.access?.mount ?: return unavailable(root)
            val result = workspace.children(mount, path)
            val children = result.valueOrNull ?: return result.asFailure()
            return Result.Directory(children.map {
                FilesEntry(it.name, it.relativePath, it.isDirectory, it.sizeBytes, it.lastModifiedEpochMs)
            })
        }
        val resolution = if (path.isEmpty()) ArtifactResolution.Allowed(sandbox.root) else sandbox.resolve(path)
        val directory = when (resolution) {
            is ArtifactResolution.Refused -> return Result.Failure(resolution.reason)
            is ArtifactResolution.Allowed -> resolution.file
        }
        if (!directory.isDirectory) return Result.Failure("$path is not a folder")
        return Result.Directory(directory.listFiles().orEmpty()
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .map { FilesEntry(it.name, sandbox.relative(it) ?: it.name, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) })
    }

    private suspend fun loadPreview(operation: Operation.Preview): Result {
        val (root, name, path) = operation
        val preview = when (root.source) {
            FilesSource.SANDBOX -> when (val resolution = sandbox.file(path)) {
                is ArtifactResolution.Refused -> return Result.Failure(resolution.reason)
                is ArtifactResolution.Allowed -> {
                    if (resolution.file.length() > MAX_PREVIEW_BYTES) {
                        return Result.Failure("$name is larger than ${MAX_PREVIEW_BYTES / 1024} KB")
                    }
                    val bytes = catching { resolution.file.readBytes() } ?: return Result.Failure("$name could not be read")
                    previewOf(name, path, bytes)
                }
            }
            FilesSource.WORKSPACE -> {
                val mount = root.access?.mount ?: return unavailable(root)
                val result = workspace.readBytes(mount, path)
                previewOf(name, path, result.valueOrNull ?: return result.asFailure())
            }
        }
        val versions = versionStore?.let { store ->
            catching { store.versions(key(root, path)).take(FileVersionStore.HISTORY_LIMIT) }
                ?: return Result.Failure(resource = R.string.niro_files_history_error)
        }.orEmpty()
        return Result.Preview(preview, versions)
    }

    private suspend fun snapshot(operation: Operation.Snapshot, previousVersions: List<FileVersion>): Result? {
        val (root, preview) = operation
        val store = requireNotNull(versionStore)
        val key = key(root, preview.relativePath)
        val bytes = readCurrent(root, preview.relativePath)
            ?: return Result.Failure(resource = R.string.niro_files_snapshot_read_error)
        if (!isCurrent(root)) return null
        val saved = catching { store.snapshot(key, bytes) }
            ?: return Result.Failure(resource = R.string.niro_files_snapshot_save_error)
        return Result.Versioned(historyAfterSave(store, key, saved, previousVersions), R.string.niro_files_version_saved)
    }

    private suspend fun revert(operation: Operation.Revert, previousVersions: List<FileVersion>): Result? {
        val (root, preview, versionId) = operation
        val mount = root.access?.mount
        if (root.source == FilesSource.WORKSPACE && mount?.writable != true) {
            return Result.Failure(resource = R.string.niro_files_read_only_revert, retryable = false)
        }
        val store = requireNotNull(versionStore)
        val path = preview.relativePath
        val key = key(root, path)
        val restored = catching { store.revert(key, versionId) }
            ?: return Result.Failure(resource = R.string.niro_files_restore_version_error)
        if (!isCurrent(root)) return null
        val current = readCurrent(root, path) ?: return undoFailure()
        if (!isCurrent(root)) return null
        val undo = catching { store.snapshot(key, current) } ?: return undoFailure()
        if (!isCurrent(root)) return null
        if (!writeCurrent(root, path, restored)) return Result.Failure(resource = R.string.niro_files_restore_write_error)
        return Result.Versioned(
            historyAfterSave(store, key, undo, previousVersions), R.string.niro_files_version_restored,
            previewOf(preview.name, path, restored),
        )
    }

    private fun undoFailure() = Result.Failure(resource = R.string.niro_files_restore_undo_error)

    private suspend fun isCurrent(root: Root): Boolean {
        currentCoroutineContext().ensureActive()
        return root.access == null || root.access == workspace.access()
    }

    private fun key(root: Root, path: String): String = versionKey(root.source, path, root.access?.mount?.treeUri)

    private suspend fun historyAfterSave(
        store: FileVersionStore, key: String, saved: FileVersion, previous: List<FileVersion>,
    ): List<FileVersion> = catching { store.versions(key).take(FileVersionStore.HISTORY_LIMIT) }
        ?: (listOf(saved) + previous.filterNot { it.id == saved.id }).take(FileVersionStore.HISTORY_LIMIT)

    private fun previewOf(name: String, relativePath: String, bytes: ByteArray): FilesPreview {
        val binary = bytes.any { it == 0.toByte() }
        return FilesPreview(name, relativePath, bytes.size.toLong(), if (binary) null else String(bytes, Charsets.UTF_8), binary)
    }

    private fun readCurrent(root: Root, path: String): ByteArray? = when (root.source) {
        FilesSource.SANDBOX -> (sandbox.file(path) as? ArtifactResolution.Allowed)?.file?.let { file ->
            catching { if (file.length() > MAX_PREVIEW_BYTES) null else file.readBytes() }
        }
        FilesSource.WORKSPACE -> root.access?.mount?.let { workspace.readBytes(it, path).valueOrNull }
    }

    private fun writeCurrent(root: Root, path: String, bytes: ByteArray): Boolean = when (root.source) {
        FilesSource.SANDBOX -> (sandbox.file(path) as? ArtifactResolution.Allowed)?.file?.let { file ->
            catching { file.writeBytes(bytes) } != null
        } ?: false
        FilesSource.WORKSPACE -> root.access?.mount?.let { workspace.writeBytes(it, path, bytes).valueOrNull != null } ?: false
    }

    private fun unavailable(root: Root): Result.Failure = Result.Failure(
        if (root.access?.health == SafMountHealth.PERMISSION_REVOKED) SafFailure.PermissionRevoked.message()
        else SafFailure.NotMounted.message(),
    )

    private fun SafResult<*>.asFailure(): Result.Failure =
        Result.Failure((failureOrNull ?: SafFailure.Io("the workspace returned no result")).message())

    private inline fun <T> catching(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Preview cap; a text preview is a look, not a transfer. */
        const val MAX_PREVIEW_BYTES = 1_048_576
    }
}
