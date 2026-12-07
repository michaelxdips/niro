package com.niro.tool.builtin

import com.niro.core.contracts.ToolExecutionScopes
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Lowercase hex SHA-256. Used for snapshot ids and for the edit CAS token. */
fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val out = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val value = byte.toInt() and 0xff
        out.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
    }
    return out.toString()
}

private const val HEX = "0123456789abcdef"

/**
 * Writes through a temporary sibling and a rename, so a crash leaves the old file or the new one.
 * Shared by every tool that replaces content: one implementation means one failure mode.
 */
internal fun writeFileAtomically(target: File, bytes: ByteArray): Boolean {
    target.parentFile?.mkdirs()
    val part = File(target.parentFile, target.name + ".part")
    return try {
        part.writeBytes(bytes)
        if (target.exists() && !target.delete()) {
            part.delete()
            return false
        }
        if (!part.renameTo(target)) {
            part.delete()
            return false
        }
        true
    } catch (e: Exception) {
        part.delete()
        false
    }
}

/**
 * Which paths the model has actually read during the current run.
 *
 * `file_edit` refuses to touch a file this journal has not seen, and refuses again when the digest
 * recorded at read time no longer matches the disk: an edit is only safe against the bytes the model
 * read, never against a guess. [clear] marks the boundary of a run, so a read from a previous run
 * cannot authorise a write in this one.
 */
class FileReadJournal {

    private val digestsByRun = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private fun scopeKey(runId: String?): String =
        runId ?: ToolExecutionScopes.currentRunId() ?: DEFAULT_RUN_ID

    fun record(file: File, content: ByteArray, runId: String? = null) {
        digestsByRun.getOrPut(scopeKey(runId)) { ConcurrentHashMap() }[file.canonicalPath] = sha256Hex(content)
    }

    fun recordDigest(file: File, digest: String, runId: String? = null) {
        digestsByRun.getOrPut(scopeKey(runId)) { ConcurrentHashMap() }[file.canonicalPath] = digest
    }

    /** Digest the model saw, or null when the path was never read in this run. */
    fun digestOf(file: File, runId: String? = null): String? =
        digestsByRun[scopeKey(runId)]?.get(file.canonicalPath)

    fun clearRun(runId: String) {
        digestsByRun.remove(runId)
    }

    fun clear() {
        digestsByRun.clear()
    }

    private companion object {
        const val DEFAULT_RUN_ID = "default"
    }
}
