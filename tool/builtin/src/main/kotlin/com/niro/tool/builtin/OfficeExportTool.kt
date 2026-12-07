package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure-Kotlin OOXML `.docx` and `.xlsx` creator strictly scoped to [Sandbox] (`GAP-043`).
 * Generates structurally valid OpenXML ZIP packages with formula preservation (`=SUM(...)`) and
 * XML escaping without requiring external JVM native/Apache POI bloat.
 */
class OfficeExportTool(private val sandbox: Sandbox) : ToolProvider {

    override val name: String = "office_create"
    override val effect: ToolEffect = ToolEffect.MUTATING
    override val description: String =
        "Create a .docx document or multi-sheet .xlsx spreadsheet (with formulas) inside the workspace sandbox."

    override fun parametersSchema(): String =
        """{"type":"object","properties":{"format":{"type":"string","enum":["docx","xlsx"]},"path":{"type":"string"},"title":{"type":"string"},"paragraphs":{"type":"array","items":{"type":"string"}},"sheets":{"type":"array","items":{"type":"object"}}},"required":["format","path"]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments.")
        val format = obj["format"]?.jsonPrimitive?.content?.trim()?.lowercase()
            ?: return ToolResult.Failure("Missing required argument: format.")
        val rawPath = obj["path"]?.jsonPrimitive?.content?.trim()
            ?: return ToolResult.Failure("Missing required argument: path.")

        val target = when (val resolved = sandbox.resolve(rawPath)) {
            is SandboxResolution.Allowed -> resolved.file
            is SandboxResolution.Refused -> return ToolResult.Failure(resolved.reason)
        }

        val bytes = when (format) {
            "docx" -> {
                val title = obj["title"]?.jsonPrimitive?.content.orEmpty()
                val paragraphs = obj["paragraphs"]?.let { runCatching { it.jsonArray }.getOrNull() }
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    .orEmpty()
                buildDocxBytes(title, paragraphs)
            }
            "xlsx" -> {
                val sheetArr = obj["sheets"]?.let { runCatching { it.jsonArray }.getOrNull() }
                    ?: return ToolResult.Failure("XLSX format requires 'sheets' array.")
                val sheets = parseSheets(sheetArr)
                if (sheets.isEmpty()) return ToolResult.Failure("XLSX requires at least one sheet.")
                buildXlsxBytes(sheets)
            }
            else -> return ToolResult.Failure("Unsupported office format '$format'; expected docx or xlsx.")
        }

        target.parentFile?.mkdirs()
        writeAtomically(target, bytes)
        return ToolResult.Success("Created ${sandbox.displayName(target)} (${bytes.size} bytes)")
    }

    private fun parseSheets(array: JsonArray): List<Pair<String, List<List<String>>>> =
        array.mapIndexed { idx, el ->
            val obj = el as? JsonObject ?: JsonObject(emptyMap())
            val rawName = obj["name"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                ?.takeIf { it.isNotBlank() } ?: "Sheet${idx + 1}"
            val rows = obj["rows"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?.map { rowEl ->
                    rowEl.jsonArray.map { cell -> runCatching { cell.jsonPrimitive.content }.getOrElse { cell.toString() } }
                }.orEmpty()
            rawName.take(31) to rows
        }

    private fun buildDocxBytes(title: String, paragraphs: List<String>): ByteArray {
        val allParagraphs = buildList {
            if (title.isNotBlank()) add(title)
            addAll(paragraphs)
        }
        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
        """.trimIndent()
        val rels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>
        """.trimIndent()
        val bodyXml = allParagraphs.joinToString("\n") { p ->
            "<w:p><w:r><w:t xml:space=\"preserve\">${xmlEscape(p)}</w:t></w:r></w:p>"
        }
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                $bodyXml
                <w:sectPr/>
              </w:body>
            </w:document>
        """.trimIndent()

        return zipEntries(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to rels,
            "word/document.xml" to documentXml,
        )
    }

    private fun buildXlsxBytes(sheets: List<Pair<String, List<List<String>>>>): ByteArray {
        val sheetOverrides = sheets.mapIndexed { idx, _ ->
            """<Override PartName="/xl/worksheets/sheet${idx + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
        }.joinToString("\n  ")
        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
              $sheetOverrides
            </Types>
        """.trimIndent()
        val rels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent()
        val sheetDecl = sheets.mapIndexed { idx, (name, _) ->
            """<sheet name="${xmlEscape(name)}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>"""
        }.joinToString("\n    ")
        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                $sheetDecl
              </sheets>
            </workbook>
        """.trimIndent()
        val wbRelsEntries = sheets.mapIndexed { idx, _ ->
            """<Relationship Id="rId${idx + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${idx + 1}.xml"/>"""
        }.joinToString("\n  ")
        val wbRelsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              $wbRelsEntries
            </Relationships>
        """.trimIndent()

        val entries = mutableListOf(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to rels,
            "xl/workbook.xml" to workbookXml,
            "xl/_rels/workbook.xml.rels" to wbRelsXml,
        )

        sheets.forEachIndexed { idx, (_, rows) ->
            val rowsXml = rows.mapIndexed { rIdx, row ->
                val rowNum = rIdx + 1
                val cellsXml = row.mapIndexed { cIdx, cellVal ->
                    val ref = "${colLetters(cIdx)}$rowNum"
                    when {
                        cellVal.startsWith("=") && cellVal.length > 1 ->
                            """<c r="$ref"><f>${xmlEscape(cellVal.drop(1))}</f></c>"""
                        cellVal.toDoubleOrNull() != null ->
                            """<c r="$ref"><v>$cellVal</v></c>"""
                        else ->
                            """<c r="$ref" t="inlineStr"><is><t>${xmlEscape(cellVal)}</t></is></c>"""
                    }
                }.joinToString("")
                """<row r="$rowNum">$cellsXml</row>"""
            }.joinToString("\n    ")
            val sheetXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    $rowsXml
                  </sheetData>
                </worksheet>
            """.trimIndent()
            entries += "xl/worksheets/sheet${idx + 1}.xml" to sheetXml
        }

        return zipEntries(*entries.toTypedArray())
    }

    private fun colLetters(zeroBased: Int): String {
        var idx = zeroBased
        val sb = StringBuilder()
        while (idx >= 0) {
            sb.insert(0, ('A' + (idx % 26)))
            idx = (idx / 26) - 1
        }
        return sb.toString()
    }

    private fun zipEntries(vararg pairs: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            pairs.forEach { (name, xml) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val part = File(target.parentFile, target.name + ".part")
        try {
            part.writeBytes(bytes)
            if (!part.renameTo(target)) {
                target.writeBytes(bytes)
            }
        } finally {
            part.delete()
        }
    }

    private fun xmlEscape(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (ch.code >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') append(ch)
            }
        }
    }
}
