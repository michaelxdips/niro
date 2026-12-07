package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Directory name the trash lives in. Deleting means moving here, so one mistake is recoverable. */
private const val TRASH = ".trash"

/** Converts a glob to a regex over a forward-slash relative path. */
internal fun globToRegex(glob: String): Regex {
    val out = StringBuilder("^")
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when {
            c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                out.append(".*")
                i += 2
                // Swallow a following slash so `**/x` also matches `x`.
                if (i < glob.length && glob[i] == '/') i++
            }
            c == '*' -> { out.append("[^/]*"); i++ }
            c == '?' -> { out.append("[^/]"); i++ }
            c in ".()+|^$@%[]{}\\".toCharArray() -> { out.append('\\').append(c); i++ }
            c == '/' -> { out.append('/'); i++ }
            else -> { out.append(c); i++ }
        }
    }
    return Regex(out.append('$').toString())
}

private fun SandboxedTool.relative(file: File, base: File): String =
    file.path.removePrefix(base.path + File.separator)

/** Finds files by glob pattern, for example every markdown file under a folder. */
class FileGlobTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "file_glob"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Find files inside the Niro sandbox by glob pattern."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "pattern":{"type":"string","description":"Glob, e.g. **/*.md"},
          "path":{"type":"string","description":"Base folder. Default the sandbox root."}
        },"required":["pattern"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val pattern = args.text("pattern") ?: return ToolResult.Failure("missing required argument: pattern")
        val base = when (val t = targetOr(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!base.isDirectory) return ToolResult.Failure("${sandbox.displayName(base)} is not a folder")

        val regex = globToRegex(pattern)
        val matches = base.walkTopDown()
            .maxDepth(MAX_DEPTH)
            .filter { it.isFile && regex.matches(relative(it, base)) }
            .sortedBy { it.path }
            .take(MAX_ENTRIES)
            .toList()

        if (matches.isEmpty()) return ToolResult.Success("no files match $pattern")
        val body = matches.joinToString("\n") { "${it.length()}\t${sandbox.displayName(it)}" }
        return ToolResult.Success(clampUtf8(body, limits.maxBytes))
    }

    private companion object {
        const val MAX_ENTRIES = 500
        const val MAX_DEPTH = 12
    }
}

/** Searches file contents with a regex, reporting `path:line: text`. */
class FileGrepTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "file_grep"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Search text file contents inside the Niro sandbox with a regular expression."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "pattern":{"type":"string","description":"Regular expression."},
          "path":{"type":"string","description":"Base folder. Default the sandbox root."},
          "include":{"type":"string","description":"Optional glob restricting which files are read."}
        },"required":["pattern"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val pattern = args.text("pattern") ?: return ToolResult.Failure("missing required argument: pattern")
        val regex = runCatching { Regex(pattern) }.getOrElse {
            return ToolResult.Failure("invalid regular expression: ${it.message ?: pattern}")
        }
        val include = args.text("include")?.let { globToRegex(it) }
        val base = when (val t = targetOr(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }

        val hits = mutableListOf<String>()
        var scanned = 0
        for (file in base.walkTopDown().maxDepth(MAX_DEPTH).filter { it.isFile }) {
            scanned++
            if (scanned > MAX_FILES) break
            if (include != null && !include.matches(relative(file, base))) continue
            if (file.length() > MAX_FILE_BYTES) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            if (BinaryContent.inspect(bytes) is BinaryVerdict.Binary) continue
            val lines = String(bytes, Charsets.UTF_8).lines()
            for ((index, line) in lines.withIndex()) {
                if (regex.containsMatchIn(line)) {
                    hits += "${sandbox.displayName(file)}:${index + 1}: ${line.trim().take(MAX_LINE)}"
                    if (hits.size >= MAX_HITS) break
                }
            }
            if (hits.size >= MAX_HITS) break
        }

        if (hits.isEmpty()) return ToolResult.Success("no matches for $pattern")
        val note = if (hits.size >= MAX_HITS) "\n\n[$MAX_HITS matches shown; refine the pattern]" else ""
        return ToolResult.Success(clampUtf8(hits.joinToString("\n") + note, limits.maxBytes))
    }

    private companion object {
        const val MAX_HITS = 200
        const val MAX_FILES = 2_000
        const val MAX_FILE_BYTES: Long = 1024 * 1024
        const val MAX_LINE = 200
        const val MAX_DEPTH = 12
    }
}

/** Deletes by moving into `.trash`, never by unlinking: a model error should be undoable. */
class FileDeleteTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "file_delete"
    override val description: String = "Move a file or folder into the Niro sandbox trash. Recoverable, not erased."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (file == sandbox.root) return ToolResult.Failure("refusing to delete the sandbox root")
        if (!file.exists()) return ToolResult.Failure("no such path: ${sandbox.displayName(file)}")

        val trash = File(sandbox.root, TRASH).apply { mkdirs() }
        val stamped = "${System.currentTimeMillis()}-${file.name}"
        val destination = File(trash, stamped)
        return if (file.renameTo(destination)) {
            ToolResult.Success("moved ${sandbox.displayName(file)} to $TRASH/$stamped")
        } else {
            ToolResult.Failure("could not move ${sandbox.displayName(file)} to the trash")
        }
    }
}

/** Renames or moves a path. Refuses to overwrite, so a typo cannot destroy a file silently. */
class FileMoveTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "file_move"
    override val description: String = "Move or rename a path inside the Niro sandbox. Will not overwrite an existing target."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "from":{"type":"string","description":"Source path relative to the sandbox root."},
          "to":{"type":"string","description":"Destination path relative to the sandbox root."}
        },"required":["from","to"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val fromName = args.text("from") ?: return ToolResult.Failure("missing required argument: from")
        val toName = args.text("to") ?: return ToolResult.Failure("missing required argument: to")
        val from = when (val r = sandbox.resolve(fromName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        val to = when (val r = sandbox.resolve(toName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        if (!from.exists()) return ToolResult.Failure("no such path: ${sandbox.displayName(from)}")
        if (to.exists()) {
            return ToolResult.Failure("target already exists: ${sandbox.displayName(to)}")
        }
        to.parentFile?.mkdirs()
        return if (from.renameTo(to)) {
            ToolResult.Success("moved ${sandbox.displayName(from)} to ${sandbox.displayName(to)}")
        } else {
            ToolResult.Failure("move failed; the target may be on another volume")
        }
    }
}

/** Metadata about one path. */
class FileInfoTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "file_info"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Report size, modified time and kind of a path inside the Niro sandbox."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.exists()) return ToolResult.Failure("no such path: ${sandbox.displayName(file)}")
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(file.lastModified()))
        val kind = if (file.isDirectory) {
            "directory, ${file.listFiles()?.size ?: 0} entries"
        } else {
            "file, ${file.extension.ifEmpty { "no extension" }}"
        }
        return ToolResult.Success(
            "path: ${sandbox.displayName(file)}\nkind: $kind\nsize: ${file.length()} bytes\nmodified: $stamp",
        )
    }
}
