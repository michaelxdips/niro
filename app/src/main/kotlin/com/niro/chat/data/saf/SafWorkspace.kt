package com.niro.chat.data.saf

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.util.UUID

/** The tree the user granted: the URI string plus the flags the grant was taken with. */
data class SafMount(val treeUri: String, val flags: Int, val session: String = "")

/** The tree URI identifies history; the session distinguishes successive grants to that tree. */
data class WorkspaceMount(val treeUri: String, val session: String, val writable: Boolean)

data class WorkspaceAccess(val health: SafMountHealth, val mount: WorkspaceMount? = null)

/** What the persisted mount currently is. Distinct from "the folder is empty" on purpose. */
enum class SafMountHealth { NOT_MOUNTED, MOUNTED, PERMISSION_REVOKED }

/**
 * Pure decision: a mount is only [SafMountHealth.MOUNTED] while the grant is still in
 * `ContentResolver.persistedUriPermissions`. Persisting the URI is not the same as still holding the
 * permission (the user can revoke it in system settings, or a restore can drop it), so the two facts
 * are compared rather than assumed.
 */
object SafMountStatus {
    fun classify(mount: SafMount?, grantedTreeUris: Collection<String>): SafMountHealth = when {
        mount == null -> SafMountHealth.NOT_MOUNTED
        grantedTreeUris.contains(mount.treeUri) -> SafMountHealth.MOUNTED
        else -> SafMountHealth.PERMISSION_REVOKED
    }
}

/** One child of a directory. [relativePath] is `/`-joined, never absolute. */
data class SafEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val mimeType: String,
)

/** Why a SAF operation did nothing. Every variant is something the UI can say out loud. */
sealed interface SafFailure {
    data object NotMounted : SafFailure
    data object PermissionRevoked : SafFailure
    data class NotFound(val path: String) : SafFailure
    data class Refused(val reason: String) : SafFailure
    data class Io(val reason: String) : SafFailure
}

sealed interface SafResult<out T> {
    /** Non-null exactly when the call succeeded. Reading it never needs a cast. */
    val valueOrNull: T?

    data class Ok<T>(val value: T) : SafResult<T> {
        override val valueOrNull: T get() = value
    }

    data class Failed(val failure: SafFailure) : SafResult<Nothing> {
        override val valueOrNull: Nothing? get() = null
    }
}

/** The failure on rejection, null on success. `Failed` is not generic, so this check is exact. */
val SafResult<*>.failureOrNull: SafFailure?
    get() = (this as? SafResult.Failed)?.failure

fun SafFailure.message(): String = when (this) {
    SafFailure.NotMounted -> "No workspace folder is connected"
    SafFailure.PermissionRevoked -> "Access to the workspace folder was revoked. Choose the folder again"
    is SafFailure.NotFound -> "Not found: $path"
    is SafFailure.Refused -> reason
    is SafFailure.Io -> "The workspace could not be read: $reason"
}

/**
 * Path rules for a tree URI. A SAF path is a sequence of display names, not a filesystem path: it is
 * resolved one document id at a time, so nothing here ever becomes a [java.io.File].
 *
 * [check] is pure so the rules are unit-tested without a device: blank or `/` is the root, `..`,
 * `.`, empty segments, backslashes, absolute paths and control characters are refused. A refused
 * path never reaches [DocumentsContract].
 */
object SafPath {

    sealed interface Check {
        data class Ok(val segments: List<String>) : Check
        data class Refused(val reason: String) : Check
    }

    const val MAX_SEGMENT_LENGTH = 255

    private val UNSAFE_CHARS = Regex("[\\x00-\\x1f\\x7f\\x85\\x{2028}\\x{2029}]")

    fun check(relativePath: String): Check {
        if (relativePath.isEmpty() || relativePath == "/") return Check.Ok(emptyList())
        if (UNSAFE_CHARS.containsMatchIn(relativePath)) return Check.Refused("the path contains a control character")
        if (relativePath.contains('\\')) return Check.Refused("use / between folders, not \\")
        if (relativePath.startsWith("/")) return Check.Refused("the path must be relative to the workspace folder")
        val segments = relativePath.split('/')
        segments.forEach { segment ->
            if (segment.isEmpty()) return Check.Refused("the path has an empty segment")
            if (segment == "." || segment == "..") return Check.Refused("path traversal is not allowed: $relativePath")
            if (segment.length > MAX_SEGMENT_LENGTH) return Check.Refused("a name is longer than $MAX_SEGMENT_LENGTH characters")
        }
        return Check.Ok(segments)
    }

    fun join(segments: List<String>): String = segments.joinToString("/")
}

/** Reads and writes inside the granted tree. Implemented by [SafWorkspace]. */
interface WorkspaceBrowser {
    fun access(): WorkspaceAccess
    fun mountLabel(mount: WorkspaceMount): String?
    fun children(mount: WorkspaceMount, relativePath: String): SafResult<List<SafEntry>>
    fun readBytes(mount: WorkspaceMount, relativePath: String): SafResult<ByteArray>
    fun writeBytes(mount: WorkspaceMount, relativePath: String, bytes: ByteArray): SafResult<Unit>
}

/**
 * The one way the app touches files outside its own sandbox.
 *
 * Three rules hold on every call:
 * 1. A tree URI is only ever turned into document URIs through [DocumentsContract]. No path is
 *    converted to a [java.io.File], and no raw path string is persisted.
 * 2. Access is the *persisted grant*, checked against `persistedUriPermissions` before use; a
 *    revoked grant reports [SafFailure.PermissionRevoked] instead of throwing.
 * 3. Relative paths go through [SafPath.check] first, so `..` and absolute paths are refused before
 *    they can reach a provider.
 *
 * [SafMountStore] persists the URI string and the flags so the mount survives a restart. That is a
 * grant reference, not a secret, which is why it is a preference and not a Keystore entry.
 */
class SafWorkspace(
    private val contentResolver: ContentResolver,
    private val store: SafMountStore,
) : WorkspaceBrowser {

    constructor(context: Context) : this(context.contentResolver, SafMountStore(context))

    fun mount(): SafMount? = store.read()

    override fun access(): WorkspaceAccess {
        val mount = store.read() ?: return WorkspaceAccess(SafMountHealth.NOT_MOUNTED)
        val grant = contentResolver.persistedUriPermissions.firstOrNull {
            it.uri.toString() == mount.treeUri && it.isReadPermission
        } ?: return WorkspaceAccess(SafMountHealth.PERMISSION_REVOKED)
        return WorkspaceAccess(SafMountHealth.MOUNTED, WorkspaceMount(mount.treeUri, mount.session, grant.isWritePermission))
    }

    fun health(): SafMountHealth = access().health

    /**
     * Keeps the picker's grant across restarts. The write flag is requested first and the read-only
     * grant is the fallback, because a provider may grant a read-only tree; storing flags that were
     * not actually taken would make the next launch fail instead of degrading to read-only.
     */
    @Synchronized
    fun adopt(treeUri: Uri, requestedFlags: Int): SafResult<SafMount> {
        val readable = requestedFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        val writable = requestedFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val wanted = readable or writable
        if (readable == 0) return SafResult.Failed(SafFailure.Refused("the picker granted no read access to that folder"))
        val attempts = listOf(wanted, readable).filter { it != 0 }.distinct()

        var lastFailure: SecurityException? = null
        for (flags in attempts) {
            try {
                contentResolver.takePersistableUriPermission(treeUri, flags)
                val mount = SafMount(treeUri.toString(), flags, UUID.randomUUID().toString())
                store.write(mount)
                return SafResult.Ok(mount)
            } catch (failure: SecurityException) {
                lastFailure = failure
            } catch (failure: Exception) {
                return SafResult.Failed(SafFailure.Io(failure.javaClass.simpleName))
            }
        }
        return SafResult.Failed(
            SafFailure.Refused(
                "this folder cannot be kept after a restart (${lastFailure?.javaClass?.simpleName ?: "grant refused"}). " +
                    "Pick a folder from a provider that supports persistent access.",
            ),
        )
    }

    /** Drops the grant and the stored mount. The folder itself is untouched. */
    @Synchronized
    fun release() {
        val mount = store.read() ?: return
        store.clear()
        runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(mount.treeUri), mount.flags) }
    }

    override fun mountLabel(mount: WorkspaceMount): String? {
        return try {
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(
                Uri.parse(mount.treeUri),
                DocumentsContract.getTreeDocumentId(Uri.parse(mount.treeUri)),
            )
            queryDocument(rootUri)?.name
        } catch (failure: Exception) {
            null
        }
    }

    override fun children(mount: WorkspaceMount, relativePath: String): SafResult<List<SafEntry>> {
        if (access().mount != mount) return SafResult.Failed(SafFailure.PermissionRevoked)
        val treeUri = Uri.parse(mount.treeUri)
        val segments = when (val check = SafPath.check(relativePath)) {
            is SafPath.Check.Ok -> check.segments
            is SafPath.Check.Refused -> return SafResult.Failed(SafFailure.Refused(check.reason))
        }
        return guard {
            val parentId = resolveDocumentId(treeUri, segments)
                ?: return@guard SafResult.Failed(SafFailure.NotFound(relativePath))
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val entries = mutableListOf<SafEntry>()
            contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                val modifiedIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex) ?: continue
                    val mimeType = cursor.getString(mimeIndex).orEmpty()
                    entries += SafEntry(
                        name = name,
                        relativePath = SafPath.join(segments + name),
                        isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR,
                        sizeBytes = if (cursor.isNull(sizeIndex)) 0L else cursor.getLong(sizeIndex),
                        lastModifiedEpochMs = if (cursor.isNull(modifiedIndex)) 0L else cursor.getLong(modifiedIndex),
                        mimeType = mimeType,
                    )
                }
            }
            SafResult.Ok(entries.sortedWith(compareBy<SafEntry>({ !it.isDirectory }, { it.name.lowercase() })))
        }
    }

    override fun readBytes(mount: WorkspaceMount, relativePath: String): SafResult<ByteArray> {
        if (access().mount != mount) return SafResult.Failed(SafFailure.PermissionRevoked)
        val treeUri = Uri.parse(mount.treeUri)
        val segments = when (val check = SafPath.check(relativePath)) {
            is SafPath.Check.Ok -> check.segments
            is SafPath.Check.Refused -> return SafResult.Failed(SafFailure.Refused(check.reason))
        }
        if (segments.isEmpty()) return SafResult.Failed(SafFailure.Refused("the workspace root is a folder, not a file"))
        return guard {
            val documentId = resolveDocumentId(treeUri, segments)
                ?: return@guard SafResult.Failed(SafFailure.NotFound(relativePath))
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
            val declaredSize = queryDocument(uri)?.sizeBytes ?: 0L
            if (declaredSize > MAX_READ_BYTES) {
                return@guard SafResult.Failed(SafFailure.Refused("$relativePath is larger than ${MAX_READ_BYTES / 1024} KB"))
            }
            val stream = contentResolver.openInputStream(uri)
                ?: return@guard SafResult.Failed(SafFailure.Io("the provider returned no stream"))
            stream.use { SafResult.Ok(readAtMost(it, MAX_READ_BYTES)) }
        }
    }

    @Synchronized
    override fun writeBytes(mount: WorkspaceMount, relativePath: String, bytes: ByteArray): SafResult<Unit> {
        if (access().mount != mount) return SafResult.Failed(SafFailure.PermissionRevoked)
        if (!mount.writable) return SafResult.Failed(SafFailure.Refused("this folder was granted read-only access"))
        val treeUri = Uri.parse(mount.treeUri)
        val segments = when (val check = SafPath.check(relativePath)) {
            is SafPath.Check.Ok -> check.segments
            is SafPath.Check.Refused -> return SafResult.Failed(SafFailure.Refused(check.reason))
        }
        if (segments.isEmpty()) return SafResult.Failed(SafFailure.Refused("a folder is not a file"))
        return guard {
            val parentId = resolveDocumentId(treeUri, segments.dropLast(1))
                ?: return@guard SafResult.Failed(SafFailure.NotFound(SafPath.join(segments.dropLast(1))))
            val name = segments.last()
            val existing = resolveDocumentId(treeUri, segments)
            val targetUri = if (existing != null) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existing)
                if (queryDocument(uri)?.isDirectory == true) {
                    return@guard SafResult.Failed(SafFailure.Refused("$relativePath is a folder"))
                }
                uri
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
                DocumentsContract.createDocument(contentResolver, parentUri, mimeTypeFor(name), name)
                    ?: return@guard SafResult.Failed(SafFailure.Io("the provider refused to create $name"))
            }
            val stream = contentResolver.openOutputStream(targetUri, "wt")
                ?: return@guard SafResult.Failed(SafFailure.Io("the provider returned no stream"))
            stream.use { it.write(bytes) }
            SafResult.Ok(Unit)
        }
    }

    @Synchronized
    fun delete(relativePath: String): SafResult<Unit> {
        val access = access()
        val mount = access.mount ?: return SafResult.Failed(
            if (access.health == SafMountHealth.NOT_MOUNTED) SafFailure.NotMounted else SafFailure.PermissionRevoked,
        )
        val treeUri = Uri.parse(mount.treeUri)
        val segments = when (val check = SafPath.check(relativePath)) {
            is SafPath.Check.Ok -> check.segments
            is SafPath.Check.Refused -> return SafResult.Failed(SafFailure.Refused(check.reason))
        }
        if (segments.isEmpty()) return SafResult.Failed(SafFailure.Refused("the workspace root cannot be deleted"))
        if (!mount.writable) return SafResult.Failed(SafFailure.Refused("this folder was granted read-only access"))
        return guard {
            val documentId = resolveDocumentId(treeUri, segments)
                ?: return@guard SafResult.Failed(SafFailure.NotFound(relativePath))
            val deleted = DocumentsContract.deleteDocument(
                contentResolver,
                DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
            )
            if (deleted) SafResult.Ok(Unit) else SafResult.Failed(SafFailure.Io("the provider refused to delete $relativePath"))
        }
    }

    /** One display name per segment, each resolved to the provider's document id. */
    private fun resolveDocumentId(treeUri: Uri, segments: List<String>): String? {
        var documentId = DocumentsContract.getTreeDocumentId(treeUri)
        for (segment in segments) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
            var found = false
            contentResolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex) == segment) {
                            documentId = cursor.getString(idIndex)
                            found = true
                            break
                        }
                    }
                }
            if (!found) return null
        }
        return documentId
    }

    private data class DocumentMeta(val name: String?, val isDirectory: Boolean, val sizeBytes: Long)

    private fun queryDocument(documentUri: Uri): DocumentMeta? =
        contentResolver.query(documentUri, DOCUMENT_PROJECTION, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
            val mime = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE))
            val sizeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
            DocumentMeta(
                name = name,
                isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                sizeBytes = if (cursor.isNull(sizeIndex)) 0L else cursor.getLong(sizeIndex),
            )
        }

    /**
     * One place where a provider failure becomes a value: `SecurityException` is a revoked grant (the
     * user or the system can withdraw it between the health check and the call), anything else is IO.
     */
    private fun <T> guard(block: () -> SafResult<T>): SafResult<T> = try {
        block()
    } catch (failure: SecurityException) {
        SafResult.Failed(SafFailure.PermissionRevoked)
    } catch (failure: IllegalArgumentException) {
        SafResult.Failed(SafFailure.Io(failure.javaClass.simpleName))
    } catch (failure: Exception) {
        SafResult.Failed(SafFailure.Io(failure.message ?: failure.javaClass.simpleName))
    }

    companion object {
        /** Preview/import cap: a text preview is not a file transfer, and a huge read must be refused. */
        const val MAX_READ_BYTES = 1_048_576

        private val CHILD_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        private val DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        fun mimeTypeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "txt", "log" -> "text/plain"
            "md" -> "text/markdown"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}

/**
 * Persists the granted tree URI and flags. Plain preferences because a grant reference is not a
 * secret; nothing here can be used to read a file without the system grant that accompanies it.
 */
class SafMountStore(context: Context) {

    private val preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun read(): SafMount? {
        val values = preferences.all
        val uri = values[KEY_TREE_URI] as? String ?: return null
        return SafMount(uri, values[KEY_FLAGS] as? Int ?: 0, values[KEY_SESSION] as? String ?: "")
    }

    fun write(mount: SafMount) {
        preferences.edit()
            .putString(KEY_TREE_URI, mount.treeUri)
            .putInt(KEY_FLAGS, mount.flags)
            .putString(KEY_SESSION, mount.session)
            .apply()
    }

    fun clear() {
        preferences.edit().remove(KEY_TREE_URI).remove(KEY_FLAGS).remove(KEY_SESSION).apply()
    }

    private companion object {
        const val FILE_NAME = "saf_workspace"
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_FLAGS = "flags"
        const val KEY_SESSION = "session"
    }
}

/** Bounded read shared by the SAF reader and the project reference importer. */
fun readAtMost(stream: java.io.InputStream, limit: Int): ByteArray {
    val buffer = ByteArray(8 * 1024)
    val out = java.io.ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        total += read
        if (total > limit) {
            throw java.io.IOException("content is larger than ${limit / 1024} KB")
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
