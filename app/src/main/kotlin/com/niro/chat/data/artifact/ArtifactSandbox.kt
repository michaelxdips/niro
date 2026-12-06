package com.niro.chat.data.artifact

import java.io.File

sealed interface ArtifactResolution {
    data class Allowed(val file: File) : ArtifactResolution
    data class Refused(val reason: String) : ArtifactResolution
}

/**
 * The only way an artifact path becomes a [File] the app may read, share or save.
 *
 * Tool output is model-controlled text, so a path printed in it is untrusted input. This guard is a
 * second, app-side copy of the rule the tools themselves enforce (`tool/builtin/Sandbox.kt`), kept
 * separate on purpose: the UI must be safe even if it is handed a path by something that never went
 * through a tool, and duplicating the check lets the delivery layer refuse independently of the
 * producer.
 *
 * Refusals are literal first (blank, control characters, `..`, absolute, drive/URI colon) and then
 * canonical: a symlink inside the sandbox pointing outside is resolved before containment is tested,
 * so it cannot smuggle the target out.
 */
class ArtifactSandbox(val root: File) {

    private val rootCanonical: File = root.canonicalFile

    /** Containment only; the path may not exist yet. Used by callers that create files. */
    fun resolve(requested: String): ArtifactResolution {
        if (requested.isBlank()) return ArtifactResolution.Refused("path is blank")
        if (UNSAFE_CHARS.containsMatchIn(requested)) {
            return ArtifactResolution.Refused("path contains a control character")
        }
        if (requested.split('/', '\\').any { it == ".." }) {
            return ArtifactResolution.Refused("path traversal is not allowed: $requested")
        }
        if (requested.contains(':')) {
            return ArtifactResolution.Refused("drive letters and URI schemes are not allowed: $requested")
        }
        if (File(requested).isAbsolute || requested.startsWith("/") || requested.startsWith("\\")) {
            return ArtifactResolution.Refused("absolute paths are not allowed: $requested")
        }
        return try {
            val candidate = File(rootCanonical, requested).canonicalFile
            if (candidate == rootCanonical) {
                ArtifactResolution.Refused("the sandbox root is not a file: $requested")
            } else if (!candidate.path.startsWith(rootCanonical.path + File.separator)) {
                ArtifactResolution.Refused("path escapes the sandbox: $requested")
            } else {
                ArtifactResolution.Allowed(candidate)
            }
        } catch (e: Exception) {
            ArtifactResolution.Refused("path could not be resolved: ${e.message ?: requested}")
        }
    }

    /** Containment plus "a real file exists there", the check every read/share/save path needs. */
    fun file(requested: String): ArtifactResolution {
        val resolved = resolve(requested)
        if (resolved !is ArtifactResolution.Allowed) return resolved
        return when {
            !resolved.file.exists() -> ArtifactResolution.Refused("no such file: $requested")
            resolved.file.isDirectory -> ArtifactResolution.Refused("$requested is a directory")
            !resolved.file.isFile -> ArtifactResolution.Refused("$requested is not a regular file")
            else -> resolved
        }
    }

    /** Sandbox-relative `/` path for [file], or null when it is outside. */
    fun relative(file: File): String? {
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (canonical == rootCanonical) return null
        val prefix = rootCanonical.path + File.separator
        if (!canonical.path.startsWith(prefix)) return null
        return canonical.path.removePrefix(prefix).replace(File.separatorChar, '/')
    }

    /** "docs/report.pdf" as the model and the transcript see it. */
    fun displayName(file: File): String = relative(file) ?: file.name

    companion object {
        /**
         * Must equal `Sandbox.under(base)` in tool/builtin: the tools write into `filesDir/tool-sandbox`,
         * so the viewer reads the same directory. One constant, named here once.
         */
        const val DIR_NAME = "tool-sandbox"

        fun under(filesDir: File): ArtifactSandbox =
            ArtifactSandbox(File(filesDir, DIR_NAME).apply { mkdirs() })

        private val UNSAFE_CHARS = Regex("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]")
    }
}
