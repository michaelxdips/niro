package com.niro.tool.builtin

import java.io.File

/** Outcome of turning a model-supplied path into a real file. */
sealed interface SandboxResolution {
    data class Allowed(val file: File) : SandboxResolution
    data class Refused(val reason: String) : SandboxResolution
}

/**
 * Every filesystem tool goes through here first.
 *
 * A model-supplied path is untrusted input: it can be absolute, contain `..`, or reach a symlink that
 * points outside the sandbox. Resolution therefore rejects the cheap cases literally, then compares
 * *canonical* paths so a symlink cannot smuggle the target out.
 *
 * Behaviour mirrors the guard a mature harness uses (Hermes' `validate_within_dir`): resolve, then
 * require the result to sit under the resolved root. Control characters are refused because a newline
 * in a path forges line-delimited output and log entries.
 */
class Sandbox(val root: File) {

    private val rootCanonical: File = root.canonicalFile

    fun resolve(requested: String): SandboxResolution {
        if (requested.isBlank()) return SandboxResolution.Refused("path is blank")
        if (UNSAFE_CHARS.containsMatchIn(requested)) {
            return SandboxResolution.Refused("path contains a control character")
        }
        // Cheap literal pre-check, before any filesystem call.
        if (requested.split('/', '\\').any { it == ".." }) {
            return SandboxResolution.Refused("path traversal is not allowed: $requested")
        }
        if (File(requested).isAbsolute) {
            return SandboxResolution.Refused("absolute paths are not allowed: $requested")
        }
        return try {
            val candidate = File(rootCanonical, requested).canonicalFile
            if (candidate != rootCanonical && !candidate.path.startsWith(rootCanonical.path + File.separator)) {
                SandboxResolution.Refused("path escapes the sandbox: $requested")
            } else {
                SandboxResolution.Allowed(candidate)
            }
        } catch (e: Exception) {
            SandboxResolution.Refused("path could not be resolved: ${e.message ?: requested}")
        }
    }

    /** Path shown to the model, relative to the sandbox root. */
    fun displayName(file: File): String {
        val path = file.path
        return if (path == rootCanonical.path) "." else path.removePrefix(rootCanonical.path + File.separator)
    }

    companion object {
        // Control chars plus Unicode line separators: legal in POSIX names, hostile to line protocols.
        private val UNSAFE_CHARS = Regex("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]")

        /** Where tools actually live. App-private on Android; a temp dir in tests. */
        fun under(base: File): Sandbox = Sandbox(File(base, "tool-sandbox").apply { mkdirs() })
    }
}
