package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Deterministic tabular CSV filter/group/aggregate tool with reproducible transformation audit log
 * and optional sandbox-scoped CSV export (`GAP-044`).
 */
class DataAnalysisTool(private val sandbox: Sandbox) : ToolProvider {

    override val name: String = "data_analyze"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String =
        "Filter, group, and aggregate CSV tables in the sandbox, recording reproducible transformations."

    override fun parametersSchema(): String =
        """{"type":"object","properties":{"path":{"type":"string"},"filter_column":{"type":"string"},"filter_equals":{"type":"string"},"group_by":{"type":"string"},"value_column":{"type":"string"},"export_path":{"type":"string"}},"required":["path","group_by","value_column"]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments.")
        val rawPath = obj["path"]?.jsonPrimitive?.content?.trim()
            ?: return ToolResult.Failure("Missing required argument: path.")
        val groupBy = obj["group_by"]?.jsonPrimitive?.content?.trim()
            ?: return ToolResult.Failure("Missing required argument: group_by.")
        val valueCol = obj["value_column"]?.jsonPrimitive?.content?.trim()
            ?: return ToolResult.Failure("Missing required argument: value_column.")
        val filterCol = obj["filter_column"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
        val filterEquals = obj["filter_equals"]?.jsonPrimitive?.content?.trim()
        val exportPath = obj["export_path"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }

        val srcFile = when (val resolved = sandbox.resolve(rawPath)) {
            is SandboxResolution.Allowed -> resolved.file
            is SandboxResolution.Refused -> return ToolResult.Failure(resolved.reason)
        }
        if (!srcFile.isFile) return ToolResult.Failure("CSV file not found: $rawPath")

        val lines = srcFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        if (lines.isEmpty()) return ToolResult.Failure("CSV file is empty.")

        val headers = parseCsvLine(lines.first())
        val groupIdx = headers.indexOf(groupBy)
        val valIdx = headers.indexOf(valueCol)
        if (groupIdx < 0) return ToolResult.Failure("Unknown group_by column '$groupBy'.")
        if (valIdx < 0) return ToolResult.Failure("Unknown value_column '$valueCol'.")
        val filterIdx = if (filterCol != null) {
            headers.indexOf(filterCol).also { if (it < 0) return ToolResult.Failure("Unknown filter_column '$filterCol'.") }
        } else -1

        val transformations = mutableListOf("read:${sandbox.displayName(srcFile)} (${lines.size - 1} rows)")
        val rows = lines.drop(1).map(::parseCsvLine).filter { row ->
            filterIdx < 0 || (row.getOrNull(filterIdx)?.trim() == filterEquals)
        }
        if (filterCol != null) {
            transformations += "filter:$filterCol==$filterEquals -> ${rows.size} rows"
        }

        val grouped = linkedMapOf<String, MutableList<Double>>()
        for (row in rows) {
            val key = row.getOrNull(groupIdx)?.trim().orEmpty()
            val num = row.getOrNull(valIdx)?.trim()?.toDoubleOrNull() ?: continue
            grouped.getOrPut(key) { mutableListOf() }.add(num)
        }
        transformations += "group_by:$groupBy, aggregate(count,sum,avg):$valueCol"

        val summaryRows = grouped.entries.sortedBy { it.key }.map { (key, values) ->
            val sum = values.sum()
            val avg = if (values.isEmpty()) 0.0 else sum / values.size
            listOf(key, values.size.toString(), sum.toString(), avg.toString())
        }

        if (exportPath != null) {
            val exportTarget = when (val resolved = sandbox.resolve(exportPath)) {
                is SandboxResolution.Allowed -> resolved.file
                is SandboxResolution.Refused -> return ToolResult.Failure(resolved.reason)
            }
            exportTarget.parentFile?.mkdirs()
            val csvText = buildString {
                appendLine("$groupBy,count,sum_$valueCol,avg_$valueCol")
                summaryRows.forEach { appendLine(it.joinToString(",")) }
            }
            exportTarget.writeText(csvText, Charsets.UTF_8)
            transformations += "export:${sandbox.displayName(exportTarget)}"
        }

        return ToolResult.Success(
            buildString {
                appendLine("$groupBy | count | sum | avg")
                summaryRows.forEach { r -> appendLine("${r[0]} | ${r[1]} | ${r[2]} | ${r[3]}") }
                appendLine("transformations:")
                transformations.forEach { t -> appendLine("- $t") }
            }.trimEnd(),
        )
    }

    private fun parseCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out += cur.toString().trim()
                    cur.clear()
                }
                else -> cur.append(ch)
            }
        }
        out += cur.toString().trim()
        return out
    }
}
