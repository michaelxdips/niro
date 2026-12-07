package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Argument errors are data, never exceptions: a model that sends bad JSON gets told so and retries. */
internal fun JsonObject.text(name: String): String? {
    val element = this[name] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull
}

internal fun JsonObject.int(name: String): Int? = text(name)?.toIntOrNull()

internal fun JsonObject.flag(name: String): Boolean? = text(name)?.toBooleanStrictOrNull()

internal fun parseObject(argumentsJson: String): JsonObject? =
    runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()

/** Shared plumbing: resolve, or answer with a refusal the model can read. */
abstract class SandboxedTool(protected val sandbox: Sandbox) : ToolProvider {

    protected sealed interface Target {
        data class Ok(val file: File) : Target
        data class No(val message: String) : Target
    }

    protected fun target(argumentsJson: String, field: String = "path"): Target {
        val args = parseObject(argumentsJson) ?: return Target.No("arguments are not a JSON object")
        val requested = args.text(field) ?: return Target.No("missing required argument: $field")
        return resolve(requested)
    }

    /** For tools whose path may be omitted, defaulting to the sandbox root. */
    protected fun targetOr(argumentsJson: String, field: String = "path", fallback: String = "."): Target {
        val args = parseObject(argumentsJson) ?: return Target.No("arguments are not a JSON object")
        return resolve(args.text(field) ?: fallback)
    }

    private fun resolve(requested: String): Target = when (val resolution = sandbox.resolve(requested)) {
        is SandboxResolution.Allowed -> Target.Ok(resolution.file)
        is SandboxResolution.Refused -> Target.No(resolution.reason)
    }
}

/** Reads a text file inside the sandbox, paged and clamped. Records the read for [FileReadJournal]. */
class FileReadTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
    private val journal: FileReadJournal? = null,
) : SandboxedTool(sandbox) {

    override val name: String = "file_read"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "Read a UTF-8 text file from the Niro sandbox. Use offset/limit to page a long file."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "offset":{"type":"integer","description":"1-based first line. Default 1."},
          "limit":{"type":"integer","description":"How many lines. Default 2000."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.exists()) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        if (file.isDirectory) return ToolResult.Failure("${sandbox.displayName(file)} is a directory")
        if (file.length() > MAX_FILE_BYTES) {
            return ToolResult.Failure(
                "file is ${file.length()} bytes, larger than the ${MAX_FILE_BYTES}-byte read cap",
            )
        }
        val bytes = runCatching { file.readBytes() }.getOrElse {
            return ToolResult.Failure("read failed: ${it.message ?: it::class.simpleName}")
        }
        // A NUL byte, a control-byte flood or invalid UTF-8 means the model would read noise.
        val verdict = BinaryContent.inspect(bytes)
        if (verdict is BinaryVerdict.Binary) {
            return ToolResult.Failure(
                "${sandbox.displayName(file)} looks binary (${verdict.reason}); refusing to decode it. " +
                    "Use pdf_extract_text, docx_read or xlsx_read for documents.",
            )
        }
        journal?.record(file, bytes)

        val args = parseObject(argumentsJson)
        val offset = (args?.int("offset") ?: 1).coerceAtLeast(1)
        val requestedLimit = (args?.int("limit") ?: limits.maxLines).coerceAtLeast(1)
        val allLines = String(bytes, Charsets.UTF_8).lines()
        val window = allLines.drop(offset - 1).take(minOf(requestedLimit, limits.maxLines))
        if (window.isEmpty()) return ToolResult.Failure("offset $offset is past the end of the file")

        val body = window.joinToString("\n") { line ->
            if (line.length <= limits.maxLineLength) {
                line
            } else {
                line.take(limits.maxLineLength) + "... [truncated]"
            }
        }
        val footer = if (offset - 1 + window.size < allLines.size) {
            "\n\n[showing lines $offset-${offset - 1 + window.size} of ${allLines.size}]"
        } else {
            ""
        }
        return ToolResult.Success(clampUtf8(body + footer, limits.maxBytes))
    }

    private companion object {
        const val MAX_FILE_BYTES: Long = 4L * 1024 * 1024
    }
}

/** Writes a text file atomically, so a crash cannot leave a half file where a good one was. */
class FileWriteTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "file_write"

    override val description: String =
        "Write a UTF-8 text file inside the Niro sandbox. Creates parent folders. Replaces the file atomically."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "content":{"type":"string","description":"Full file content."}
        },"required":["path","content"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val content = args.text("content") ?: return ToolResult.Failure("missing required argument: content")
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CONTENT_BYTES) {
            return ToolResult.Failure(
                "content is ${bytes.size} bytes, larger than the ${MAX_CONTENT_BYTES}-byte write cap",
            )
        }
        if (file.isDirectory) return ToolResult.Failure("${sandbox.displayName(file)} is a directory")

        return try {
            file.parentFile?.mkdirs()
            val part = File(file.parentFile, "${file.name}.part")
            part.writeBytes(bytes)
            if (file.exists() && !file.delete()) {
                part.delete()
                return ToolResult.Failure("could not replace ${sandbox.displayName(file)}")
            }
            if (!part.renameTo(file)) {
                part.delete()
                return ToolResult.Failure("could not finalise ${sandbox.displayName(file)}")
            }
            ToolResult.Success("wrote ${bytes.size} bytes to ${sandbox.displayName(file)}")
        } catch (e: Exception) {
            ToolResult.Failure("write failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_CONTENT_BYTES: Int = 4 * 1024 * 1024
    }
}

/** Lists the sandbox, capped: an unbounded listing is a prompt bomb, not information. */
class FileListTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "file_list"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "List files inside the Niro sandbox. Set recursive=true to walk subfolders."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Folder relative to the sandbox root. Default the root."},
          "recursive":{"type":"boolean","description":"Walk subfolders. Default false."}
        },"required":[]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val base = when (val t = targetOr(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!base.exists()) return ToolResult.Failure("no such folder: ${sandbox.displayName(base)}")
        if (!base.isDirectory) return ToolResult.Failure("${sandbox.displayName(base)} is not a folder")

        val recursive = args.flag("recursive") ?: false
        val files: List<File> = if (recursive) {
            base.walkTopDown().maxDepth(MAX_DEPTH).filter { it.isFile }.toList()
        } else {
            base.listFiles()?.toList().orEmpty()
        }

        if (files.isEmpty()) return ToolResult.Success("(empty)")

        val shown = files.sortedBy { it.path }.take(MAX_ENTRIES)
        val body = shown.joinToString("\n") { file ->
            val kind = if (file.isDirectory) "d" else "f"
            "$kind ${file.length().toString().padStart(9)}  ${sandbox.displayName(file)}"
        }
        val omitted = files.size - shown.size
        val footer = if (omitted > 0) "\n\n[$omitted more entries not shown]" else ""
        return ToolResult.Success(clampUtf8(body + footer, limits.maxBytes))
    }

    private companion object {
        const val MAX_ENTRIES: Int = 500
        const val MAX_DEPTH: Int = 8
    }
}
