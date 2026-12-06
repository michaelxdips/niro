package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File

/** Writes a text PDF into the sandbox. The PDF bytes come from [PdfText], which is dependency-free. */
class PdfCreateTool(sandbox: Sandbox) : SandboxedTool(sandbox) {

    override val name: String = "pdf_create"
    override val description: String =
        "Create a PDF from plain text inside the Niro sandbox. Helvetica, paginated, no images."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Destination .pdf path inside the sandbox."},
          "content":{"type":"string","description":"Body text. Blank lines separate paragraphs."},
          "title":{"type":"string","description":"Optional heading rendered above the body."},
          "fontSize":{"type":"number","description":"Body font size in points. Default 11."}
        },"required":["path","content"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val content = args.text("content") ?: return ToolResult.Failure("missing required argument: content")
        if (file.extension.lowercase() != "pdf") return ToolResult.Failure("path must end with .pdf")
        if (file.isDirectory) return ToolResult.Failure("${sandbox.displayName(file)} is a directory")

        val fontSize = (args.text("fontSize")?.toFloatOrNull() ?: 11f).coerceIn(6f, 24f)
        val bytes = PdfText.render(body = content, title = args.text("title"), fontSize = fontSize)
        if (bytes.size > MAX_BYTES) {
            return ToolResult.Failure("document would be ${bytes.size} bytes; the cap is $MAX_BYTES")
        }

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
            ToolResult.Success("wrote ${bytes.size} bytes of PDF to ${sandbox.displayName(file)}")
        } catch (e: Exception) {
            ToolResult.Failure("pdf write failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_BYTES: Int = 8 * 1024 * 1024
    }
}
