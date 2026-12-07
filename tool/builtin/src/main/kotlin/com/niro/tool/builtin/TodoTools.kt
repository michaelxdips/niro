package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File

/**
 * A plan the model keeps for itself, stored as a file in the sandbox.
 *
 * Same reasoning as memory: the plan survives process death and a rebuild, and the user can read it
 * without a database browser. Two classes so listing is unattended and mutation asks.
 */
class TodoListTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "todo_list"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Show the current task plan Niro is working through."
    override fun parametersSchema(): String = """{"type":"object","properties":{},"required":[]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        val items = readItems(File(File(sandbox.root, "todo").apply { mkdirs() }, "todo.txt"))
        if (items.isEmpty()) return ToolResult.Success("(no tasks)")
        val body = items.withIndex().joinToString("\n") { (index, item) -> "${index + 1}. $item" }
        return ToolResult.Success(clampUtf8(body, limits.maxBytes))
    }

    internal companion object {
        fun readItems(file: File): List<String> =
            if (!file.exists()) emptyList() else file.readLines().filter { it.isNotBlank() }
    }
}

/** Adds, completes or clears plan items. Every call rewrites the file atomically. */
class TodoUpdateTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "todo_update"
    override val description: String =
        "Update the task plan: add an item, mark one done, or clear the list."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "action":{"type":"string","enum":["add","done","clear"],"description":"What to do."},
          "text":{"type":"string","description":"Item text for add."},
          "index":{"type":"integer","description":"1-based item number for done."}
        },"required":["action"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val action = args.text("action") ?: return ToolResult.Failure("missing required argument: action")
        val dir = File(sandbox.root, "todo").apply { mkdirs() }
        val file = File(dir, "todo.txt")
        val items = TodoListTool.readItems(file).toMutableList()

        when (action) {
            "add" -> {
                val text = args.text("text")?.trim().orEmpty()
                if (text.isEmpty()) return ToolResult.Failure("action add needs text")
                if (items.size >= MAX_ITEMS) return ToolResult.Failure("plan is full ($MAX_ITEMS items)")
                items += text
            }
            "done" -> {
                val index = args.int("index") ?: return ToolResult.Failure("action done needs index")
                if (index < 1 || index > items.size) {
                    return ToolResult.Failure("index $index is outside 1..${items.size}")
                }
                items.removeAt(index - 1)
            }
            "clear" -> items.clear()
            else -> return ToolResult.Failure("unknown action: $action")
        }

        return try {
            val body = items.joinToString("\n")
            val part = File(dir, "todo.txt.part")
            part.writeText(body)
            if (file.exists() && !file.delete()) {
                part.delete()
                return ToolResult.Failure("could not replace the plan file")
            }
            if (!part.renameTo(file)) {
                part.delete()
                return ToolResult.Failure("could not finalise the plan file")
            }
            ToolResult.Success("plan has ${items.size} item(s)")
        } catch (e: Exception) {
            ToolResult.Failure("plan write failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_ITEMS = 200
    }
}
