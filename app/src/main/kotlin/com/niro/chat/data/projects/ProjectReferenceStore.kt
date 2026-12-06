package com.niro.chat.data.projects

import com.niro.chat.data.artifact.ArtifactResolution
import com.niro.chat.data.artifact.ArtifactSandbox
import java.io.File

/** One file the user attached to a project as reference material. */
data class ProjectReferenceFile(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

sealed interface ReferenceImport {
    data class Saved(val name: String) : ReferenceImport
    data class Rejected(val reason: String) : ReferenceImport
}

/**
 * Project reference files live in the tool sandbox under `projects/<projectId>/`, which is the same
 * directory the file tools can read, so a reference file is usable by the model without a second
 * copy or a path translation.
 *
 * Every path goes through [ArtifactSandbox], which refuses `..`, absolute paths and control
 * characters; the project id is additionally checked against a fixed alphabet so a stored id cannot
 * address a parent directory. Display names are reduced to their last segment because a provider can
 * hand back "Folder/name.pdf", and a name is not a path.
 */
class ProjectReferenceStore(private val sandbox: ArtifactSandbox) {

    fun directory(projectId: String): File? {
        if (!PROJECT_ID.matches(projectId)) return null
        val resolved = sandbox.resolve("$DIRECTORY/$projectId")
        return (resolved as? ArtifactResolution.Allowed)?.file
    }

    /** Newest name order is not useful here; a stable name order makes the list predictable. */
    fun list(projectId: String): List<ProjectReferenceFile> {
        val directory = directory(projectId) ?: return emptyList()
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles()
            .orEmpty()
            .filter { it.isFile }
            .sortedBy { it.name.lowercase() }
            .map { ProjectReferenceFile(name = it.name, sizeBytes = it.length(), lastModifiedEpochMs = it.lastModified()) }
    }

    fun import(projectId: String, displayName: String, bytes: ByteArray): ReferenceImport {
        if (bytes.size > MAX_BYTES) {
            return ReferenceImport.Rejected("the file is larger than ${MAX_BYTES / (1024 * 1024)} MB")
        }
        val directory = directory(projectId) ?: return ReferenceImport.Rejected("this project cannot store files")
        val name = safeName(displayName) ?: return ReferenceImport.Rejected("that file name cannot be stored")
        if (!directory.isDirectory && !directory.mkdirs()) {
            return ReferenceImport.Rejected("the project folder could not be created")
        }
        val target = availableName(directory, name) ?: return ReferenceImport.Rejected("too many files with that name")
        return try {
            File(directory, target).writeBytes(bytes)
            ReferenceImport.Saved(target)
        } catch (failure: Exception) {
            ReferenceImport.Rejected("the file could not be written: ${failure.javaClass.simpleName}")
        }
    }

    fun remove(projectId: String, name: String): Boolean {
        // A name from [list] is a plain file name, never a path: a separator means the caller is
        // trying to address something else, so refuse instead of reducing it.
        if (name.contains('/') || name.contains('\\')) return false
        val clean = safeName(name) ?: return false
        val directory = directory(projectId) ?: return false
        val target = File(directory, clean).canonicalFile
        if (target.parentFile?.canonicalFile != directory.canonicalFile) return false
        return target.isFile && target.delete()
    }

    fun deleteAll(projectId: String) {
        directory(projectId)?.deleteRecursively()
    }

    private fun availableName(directory: File, name: String): String? {
        if (!File(directory, name).exists()) return name
        for (index in 2..MAX_COLLISION_ATTEMPTS) {
            val candidate = withSuffix(name, index)
            if (!File(directory, candidate).exists()) return candidate
        }
        return null
    }

    private fun withSuffix(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            name.substring(0, dot) + " ($index)" + name.substring(dot)
        } else {
            "$name ($index)"
        }
    }

    /** Last path segment, no control characters, not a traversal token, short enough for a file name. */
    private fun safeName(raw: String): String? {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }
            .trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
        if (cleaned.length > MAX_NAME_LENGTH) return null
        if (UNSAFE_CHARS.containsMatchIn(cleaned)) return null
        return cleaned
    }

    companion object {
        const val DIRECTORY = "projects"
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_NAME_LENGTH = 120
        private const val MAX_COLLISION_ATTEMPTS = 50
        private val PROJECT_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
        private val UNSAFE_CHARS = Regex("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]")
    }
}
