package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File

/**
 * Copies a file or a folder inside the sandbox.
 *
 * Exists because the useful safety pattern for editing is copy-then-edit: a model that can duplicate
 * a file before rewriting it can be wrong without destroying anything. It refuses to overwrite, so a
 * careless `to` path cannot silently replace a different file, and it never deletes the source.
 */
class FileCopyTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "file_copy"
    override val description: String = "Copy a file or folder inside the Niro sandbox. Never overwrites."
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
        if (to.exists()) return ToolResult.Failure("target already exists: ${sandbox.displayName(to)}")
        if (to.path.startsWith(from.path + File.separator)) {
            return ToolResult.Failure("cannot copy a folder into itself")
        }

        return try {
            val copied = if (from.isDirectory) copyDirectory(from, to) else copyFile(from, to)
            if (copied < 0) {
                ToolResult.Failure("copy failed for ${sandbox.displayName(from)}")
            } else {
                ToolResult.Success(
                    "copied ${if (from.isDirectory) "$copied files" else "${from.length()} bytes"} " +
                        "to ${sandbox.displayName(to)}",
                )
            }
        } catch (e: Exception) {
            ToolResult.Failure("copy failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private fun copyFile(from: File, to: File): Int {
        to.parentFile?.mkdirs()
        from.inputStream().use { input -> to.outputStream().use { output -> input.copyTo(output) } }
        return from.length().toInt()
    }

    private fun copyDirectory(from: File, to: File): Int {
        val files = from.walkTopDown().filter { it.isFile }.toList()
        if (files.size > MAX_FILES) return -1
        var copied = 0
        for (file in files) {
            val relative = file.path.removePrefix(from.path + File.separator)
            val destination = File(to, relative)
            destination.parentFile?.mkdirs()
            file.inputStream().use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
            copied++
        }
        if (files.isEmpty()) to.mkdirs()
        return copied
    }

    private companion object {
        const val MAX_FILES = 2_000
    }
}
