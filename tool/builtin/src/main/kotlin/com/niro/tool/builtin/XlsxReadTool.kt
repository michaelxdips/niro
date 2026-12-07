package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.util.zip.ZipFile

/**
 * Reads a .xlsx sheet as a table.
 *
 * An xlsx is a zip of XML: `xl/sharedStrings.xml` holds the string table and
 * `xl/worksheets/sheetN.xml` holds cells that reference it by index. That is the whole format for
 * text and numbers, so no spreadsheet dependency is needed for the case a model actually asks about -
 * "what is in this sheet".
 *
 * Deliberately not handled, and stated rather than guessed: formulas are returned as their cached
 * value, styles and dates come back as the raw serial number, and charts or pivot tables are ignored.
 */
class XlsxReadTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "xlsx_read"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Read a .xlsx sheet inside the Niro sandbox as a table."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path to the .xlsx file."},
          "sheet":{"type":"integer","description":"1-based sheet number. Default 1."},
          "maxRows":{"type":"integer","description":"Row cap. Default 200."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        if (file.extension.lowercase() != "xlsx") return ToolResult.Failure("not a .xlsx file")
        if (file.length() > MAX_BYTES) return ToolResult.Failure("file is larger than $MAX_BYTES bytes")

        val args = parseObject(argumentsJson)
        val sheet = (args?.int("sheet") ?: 1).coerceAtLeast(1)
        val maxRows = (args?.int("maxRows") ?: 200).coerceIn(1, 2_000)

        return try {
            ZipFile(file).use { zip ->
                val shared = zip.getEntry("xl/sharedStrings.xml")
                    ?.let { entry -> zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) } }
                    ?.let { XlsxText.sharedStrings(it) }
                    .orEmpty()

                val sheetEntry = zip.getEntry("xl/worksheets/sheet$sheet.xml")
                    ?: return ToolResult.Failure("sheet $sheet does not exist in this workbook")
                val xml = zip.getInputStream(sheetEntry).use { it.readBytes().toString(Charsets.UTF_8) }

                val rows = XlsxText.rows(xml, shared)
                if (rows.isEmpty()) return ToolResult.Success("(empty sheet)")

                val width = rows.maxOf { it.size }.coerceAtMost(MAX_COLUMNS)
                val shown = rows.take(maxRows).joinToString("\n") { row ->
                    (0 until width).joinToString(" | ") { index ->
                        row.getOrNull(index).orEmpty().take(MAX_CELL)
                    }
                }
                val footer = if (rows.size > maxRows) "\n\n[${rows.size - maxRows} more rows not shown]" else ""
                ToolResult.Success(clampUtf8(shown + footer, limits.maxBytes))
            }
        } catch (e: Exception) {
            ToolResult.Failure("xlsx read failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_BYTES: Long = 30L * 1024 * 1024
        const val MAX_COLUMNS = 24
        const val MAX_CELL = 120
    }
}

/** OOXML text extraction, kept pure so it can be tested without a file. */
internal object XlsxText {

    /** `<si>` entries in declaration order; a rich-text cell concatenates its runs. */
    fun sharedStrings(xml: String): List<String> {
        val out = mutableListOf<String>()
        var cursor = 0
        while (true) {
            val start = xml.indexOf("<si", cursor)
            if (start < 0) break
            val bodyStart = xml.indexOf('>', start)
            if (bodyStart < 0) break
            val end = xml.indexOf("</si>", bodyStart)
            if (end < 0) break
            val body = xml.substring(bodyStart + 1, end)
            out += allTextNodes(body)
            cursor = end + 5
        }
        return out
    }

    /** Rows of cell text, in the order the sheet declares them. */
    fun rows(xml: String, shared: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var cursor = 0
        while (true) {
            val rowStart = xml.indexOf("<row", cursor)
            if (rowStart < 0) break
            val rowBodyStart = xml.indexOf('>', rowStart)
            if (rowBodyStart < 0) break
            val rowEnd = xml.indexOf("</row>", rowBodyStart)
            if (rowEnd < 0) break
            rows += cells(xml.substring(rowBodyStart + 1, rowEnd), shared)
            cursor = rowEnd + 6
        }
        return rows
    }

    private fun cells(rowXml: String, shared: List<String>): List<String> {
        val cells = mutableListOf<String>()
        var cursor = 0
        while (true) {
            val start = rowXml.indexOf("<c", cursor)
            if (start < 0) break
            val tagEnd = rowXml.indexOf('>', start)
            if (tagEnd < 0) break
            val tag = rowXml.substring(start, tagEnd)
            val selfClosing = tag.endsWith("/")
            val end = if (selfClosing) tagEnd else rowXml.indexOf("</c>", tagEnd).let { if (it < 0) rowXml.length else it }
            val body = if (selfClosing) "" else rowXml.substring(tagEnd + 1, end)
            val type = attribute(tag, "t")
            val value = when {
                // A shared-string cell stores an index in <v>; the text lives in the shared table.
                type == "s" -> firstNode(body, "v").trim().toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                type == "inlineStr" -> allTextNodes(body)
                type == "str" -> firstNode(body, "v").let { if (it.isEmpty()) allTextNodes(body) else it }
                else -> firstNode(body, "v").trim()
            }
            cells += value
            cursor = end + 4
        }
        return cells
    }

    private fun attribute(tag: String, name: String): String? {
        val needle = " $name=\""
        val at = tag.indexOf(needle)
        if (at < 0) return null
        val valueStart = at + needle.length
        val valueEnd = tag.indexOf('"', valueStart)
        if (valueEnd < 0) return null
        return tag.substring(valueStart, valueEnd)
    }

    /** Text of the first `<name>` node in [xml], or an empty string. */
    private fun firstNode(xml: String, name: String): String {
        val open = xml.indexOf("<$name")
        if (open < 0) return ""
        val openEnd = xml.indexOf('>', open)
        if (openEnd < 0) return ""
        if (xml[openEnd - 1] == '/') return ""
        val close = xml.indexOf("</$name>", openEnd)
        if (close < 0) return ""
        return unescape(xml.substring(openEnd + 1, close))
    }

    /** Concatenates every `<t>` node, which is how rich text runs and shared strings are stored. */
    private fun allTextNodes(xml: String): String {
        val out = StringBuilder()
        var cursor = 0
        while (true) {
            val start = xml.indexOf("<t", cursor)
            if (start < 0) break
            val openEnd = xml.indexOf('>', start)
            if (openEnd < 0) break
            if (xml[openEnd - 1] == '/') {
                cursor = openEnd + 1
                continue
            }
            val close = xml.indexOf("</t>", openEnd)
            if (close < 0) break
            out.append(unescape(xml.substring(openEnd + 1, close)))
            cursor = close + 4
        }
        return out.toString()
    }

    private fun unescape(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}
