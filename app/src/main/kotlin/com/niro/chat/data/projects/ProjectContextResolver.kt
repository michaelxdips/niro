package com.niro.chat.data.projects

import java.io.File

data class InstructionFilePreview(
    val relativePath: String,
    val sizeBytes: Long,
    val content: String,
)

data class MentionPreview(
    val rawToken: String,
    val relativePath: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
)

data class ContextResolutionResult(
    val instructions: List<InstructionFilePreview>,
    val resolvedMentions: List<MentionPreview>,
    val rejectedMentions: List<String>,
)

/**
 * Discovers in-scope `AGENTS.md` files and resolves `@file` / `@folder` mentions with pre-send
 * previews while strictly blocking traversal outside [rootDir] (`GAP-018`).
 */
class ProjectContextResolver {

    fun discoverInstructionFiles(
        rootDir: File,
        activeSubpath: String? = null,
        maxBytesPerFile: Int = DEFAULT_MAX_INSTRUCTION_BYTES,
    ): List<InstructionFilePreview> {
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull() ?: return emptyList()
        if (!canonicalRoot.isDirectory) return emptyList()

        val collected = mutableListOf<InstructionFilePreview>()
        val seenDirs = linkedSetOf<File>()

        fun checkDir(dir: File) {
            val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return
            if (!isInsideOrSame(canonicalRoot, canonicalDir)) return
            if (!seenDirs.add(canonicalDir)) return
            val agentsFile = File(canonicalDir, AGENTS_FILE_NAME)
            if (agentsFile.isFile) {
                val canonicalFile = runCatching { agentsFile.canonicalFile }.getOrNull() ?: return
                if (!isStrictlyInside(canonicalRoot, canonicalFile)) return
                val bytes = runCatching { canonicalFile.readBytes() }.getOrNull() ?: return
                val content = bytes.take(maxBytesPerFile).toByteArray().toString(Charsets.UTF_8)
                val rel = canonicalFile.path.removePrefix(canonicalRoot.path + File.separator)
                    .replace(File.separatorChar, '/')
                collected += InstructionFilePreview(
                    relativePath = rel,
                    sizeBytes = canonicalFile.length(),
                    content = content,
                )
            }
        }

        checkDir(canonicalRoot)

        val cleanSub = activeSubpath?.trim()?.trimStart('/', '\\').orEmpty()
        if (cleanSub.isNotEmpty() && !containsUnsafeSegments(cleanSub)) {
            val targetCanonical = runCatching { File(canonicalRoot, cleanSub).canonicalFile }.getOrNull()
            if (targetCanonical != null && isInsideOrSame(canonicalRoot, targetCanonical)) {
                val segments = cleanSub.split('/', '\\').filter { it.isNotEmpty() }
                var cursor = canonicalRoot
                for (segment in segments) {
                    cursor = File(cursor, segment)
                    val nextCanonical = runCatching { cursor.canonicalFile }.getOrNull() ?: break
                    if (!isInsideOrSame(canonicalRoot, nextCanonical)) break
                    if (nextCanonical.isDirectory) {
                        checkDir(nextCanonical)
                    }
                }
            }
        }

        return collected
    }

    fun resolveMentions(
        rootDir: File,
        promptText: String,
    ): Pair<List<MentionPreview>, List<String>> {
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull()
            ?: return emptyList<MentionPreview>() to emptyList()
        val resolved = mutableListOf<MentionPreview>()
        val rejected = mutableListOf<String>()

        for (match in MENTION_REGEX.findAll(promptText)) {
            val rawToken = match.groupValues[1].trimEnd('.', ',', ';', ':', ')', ']', '"', '\'')
            if (rawToken.isBlank()) continue
            if (containsUnsafeSegments(rawToken) || rawToken.startsWith("/") || rawToken.startsWith("\\") || rawToken.contains(':')) {
                rejected += rawToken
                continue
            }
            val candidate = runCatching { File(canonicalRoot, rawToken).canonicalFile }.getOrNull()
            if (candidate == null || !isStrictlyInside(canonicalRoot, candidate) || !candidate.exists()) {
                rejected += rawToken
                continue
            }
            val rel = candidate.path.removePrefix(canonicalRoot.path + File.separator)
                .replace(File.separatorChar, '/')
            val size = if (candidate.isDirectory) {
                candidate.listFiles()?.size?.toLong() ?: 0L
            } else {
                candidate.length()
            }
            resolved += MentionPreview(
                rawToken = rawToken,
                relativePath = rel,
                sizeBytes = size,
                isDirectory = candidate.isDirectory,
            )
        }

        return resolved to rejected
    }

    fun resolveAll(
        rootDir: File,
        promptText: String,
        activeSubpath: String? = null,
    ): ContextResolutionResult {
        val instructions = discoverInstructionFiles(rootDir, activeSubpath)
        val (resolved, rejected) = resolveMentions(rootDir, promptText)
        return ContextResolutionResult(
            instructions = instructions,
            resolvedMentions = resolved,
            rejectedMentions = rejected,
        )
    }

    private fun containsUnsafeSegments(path: String): Boolean {
        if (UNSAFE_CHARS.containsMatchIn(path)) return true
        return path.split('/', '\\').any { it == ".." }
    }

    private fun isInsideOrSame(root: File, target: File): Boolean =
        target == root || isStrictlyInside(root, target)

    private fun isStrictlyInside(root: File, target: File): Boolean =
        target.path.startsWith(root.path + File.separator)

    companion object {
        const val AGENTS_FILE_NAME = "AGENTS.md"
        const val DEFAULT_MAX_INSTRUCTION_BYTES = 64 * 1024
        private val MENTION_REGEX = Regex("(?:^|\\s)@([^\\s]+)")
        private val UNSAFE_CHARS = Regex("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]")
    }
}
