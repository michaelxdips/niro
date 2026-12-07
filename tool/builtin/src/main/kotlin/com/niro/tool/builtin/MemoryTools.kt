package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent memory, file-backed inside the sandbox.
 *
 * Deliberately not Room: memory is a document the model reads and appends to, and a plain markdown
 * file is both the storage and a format the user can open, edit or delete. The cap matters more than
 * the format - an unbounded memory file becomes a permanent tax on every prompt.
 */
class MemoryTools(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    private val memoryDir: File get() = File(sandbox.root, "memory").apply { mkdirs() }
    private val memoryFile: File get() = File(memoryDir, "MEMORY.md")

    /** One tool with two read-only actions would be ambiguous for the gate, so this class only reads. */
    override val name: String = "memory_search"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String = "Search Niro's persistent memory for notes saved in earlier sessions."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "query":{"type":"string","description":"Words to look for. Empty lists everything."},
          "limit":{"type":"integer","description":"Max matches. Default 20."}
        },"required":[]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val query = args.text("query").orEmpty().trim()
        val limit = (args.int("limit") ?: 20).coerceIn(1, 200)
        if (!memoryFile.exists()) return ToolResult.Success("(memory is empty)")

        val lines = memoryFile.readLines().filter { it.isNotBlank() }
        val matches = if (query.isEmpty()) {
            lines
        } else {
            lines.filter { it.contains(query, ignoreCase = true) }
        }
        if (matches.isEmpty()) return ToolResult.Success("no memory matches \"$query\"")
        val body = matches.takeLast(limit).joinToString("\n")
        val note = if (matches.size > limit) "\n\n[${matches.size - limit} older matches not shown]" else ""
        return ToolResult.Success(clampUtf8(body + note, limits.maxBytes))
    }

    /** Appends one note. Separate class so the write is CONFIRM-tier while search stays unattended. */
    class Write(sandbox: Sandbox) : SandboxedTool(sandbox) {

        override val name: String = "memory_write"
        override val description: String = "Save a durable note to Niro's memory, kept across sessions."
        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "text":{"type":"string","description":"The fact or preference to remember."}
            },"required":["text"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val text = args.text("text")?.trim().orEmpty()
            if (text.isEmpty()) return ToolResult.Failure("missing required argument: text")
            if (text.length > MAX_NOTE) return ToolResult.Failure("note is longer than $MAX_NOTE characters")

            val dir = File(sandbox.root, "memory").apply { mkdirs() }
            val file = File(dir, "MEMORY.md")
            if (file.exists() && file.length() > MAX_FILE) {
                return ToolResult.Failure("memory is full (${file.length()} bytes); remove notes before adding more")
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())
            return try {
                file.appendText("- [$stamp] $text\n")
                ToolResult.Success("remembered (${file.length()} bytes in memory)")
            } catch (e: Exception) {
                ToolResult.Failure("memory write failed: ${e.message ?: e::class.simpleName}")
            }
        }

        private companion object {
            const val MAX_NOTE = 2_000
            const val MAX_FILE: Long = 256 * 1024
        }
    }
}
