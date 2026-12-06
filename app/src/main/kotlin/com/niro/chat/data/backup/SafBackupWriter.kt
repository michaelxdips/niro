package com.niro.chat.data.backup

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

/**
 * Writes and prunes backup files inside a SAF tree the user picked.
 *
 * `androidx.documentfile` is in the Gradle cache but is not a declared dependency of this build, and
 * adding one is outside this worker's scope, so the same operations are done with
 * [DocumentsContract]: list children, create a document, open its output stream, delete a document.
 * The tree grant is what limits every call; no path is constructed by string concatenation.
 */
class SafBackupWriter(private val resolver: ContentResolver) {

    data class Document(val name: String, val uri: Uri, val lastModifiedMs: Long)

    fun list(treeUri: Uri): List<Document> = runCatching {
        val children = childrenUri(treeUri)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val result = mutableListOf<Document>()
        resolver.query(children, projection, null, null, null)?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val modifiedIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idIndex) ?: continue
                val name = cursor.getString(nameIndex) ?: continue
                val modified = if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) {
                    cursor.getLong(modifiedIndex)
                } else {
                    0L
                }
                result += Document(name, documentUri(treeUri, id), modified)
            }
        }
        result
    }.getOrDefault(emptyList())

    /**
     * Creates [name] and writes [text]. A failure is returned, never swallowed: the worker turns it
     * into a visible failure with a reason instead of a silent "success".
     */
    fun write(treeUri: Uri, name: String, text: String): Result<Uri> = runCatching {
        require(BackupRetention.isOurs(name)) { "refusing to write a file that is not a backup name" }
        val created = DocumentsContract.createDocument(
            resolver,
            childrenUri(treeUri),
            "application/json",
            name,
        ) ?: error("the folder refused to create $name")
        val stream = resolver.openOutputStream(created, "wt")
            ?: error("the folder refused to open $name for writing")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        created
    }.recoverCatching { error ->
        throw IllegalStateException(error.message ?: "backup write failed")
    }

    fun delete(uri: Uri): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        .getOrDefault(false)

    /** Deletes only our own files beyond the retention window; returns the names removed. */
    fun prune(treeUri: Uri, keepCopies: Int): List<String> {
        val documents = list(treeUri).map { BackupFile(it.name, it.lastModifiedMs) to it }
        val byName = documents.toMap()
        return BackupRetention.expired(documents.map { it.first }, keepCopies).mapNotNull { expired ->
            val document = byName[expired] ?: return@mapNotNull null
            if (delete(document.uri)) document.name else null
        }
    }

    private fun childrenUri(treeUri: Uri): Uri =
        DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))

    private fun documentUri(treeUri: Uri, documentId: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
}
