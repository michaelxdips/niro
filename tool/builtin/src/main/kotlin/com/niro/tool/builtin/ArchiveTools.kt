package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Refuses archives that try to write outside their folder, or that expand past a sane size. */
internal object ZipSafety {

    /** True when an entry name is safe to join under a target folder. */
    fun isSafeEntryName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.startsWith("/") || name.startsWith("\\")) return false
        if (name.contains(':')) return false // drive letters and URI schemes
        val parts = name.split('/', '\\')
        if (parts.any { it == ".." }) return false
        return true
    }
}

/** Packs a file or folder from the sandbox into a zip that stays inside the sandbox. */
class ArchiveZipTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "archive_zip"
    override val description: String = "Zip a file or folder inside the Niro sandbox into a new archive."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "source":{"type":"string","description":"File or folder to pack."},
          "output":{"type":"string","description":"Destination .zip path inside the sandbox."},
          "recursive":{"type":"boolean","description":"Include subfolders when source is a folder. Default true."}
        },"required":["source","output"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val sourceName = args.text("source") ?: return ToolResult.Failure("missing required argument: source")
        val outputName = args.text("output") ?: return ToolResult.Failure("missing required argument: output")
        val source = when (val r = sandbox.resolve(sourceName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        val output = when (val r = sandbox.resolve(outputName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        if (!source.exists()) return ToolResult.Failure("no such path: ${sandbox.displayName(source)}")
        if (output.extension.lowercase() != "zip") return ToolResult.Failure("output must end with .zip")
        if (output.exists()) return ToolResult.Failure("output already exists: ${sandbox.displayName(output)}")

        val recursive = args.flag("recursive") ?: true
        val files: List<File> = if (source.isDirectory) {
            val walk = source.walkTopDown().filter { it.isFile }
            if (recursive) walk.toList() else source.listFiles()?.filter { it.isFile }.orEmpty()
        } else {
            listOf(source)
        }
        if (files.isEmpty()) return ToolResult.Failure("nothing to zip under ${sandbox.displayName(source)}")
        if (files.size > MAX_ENTRIES) {
            return ToolResult.Failure("refusing to zip ${files.size} files; the cap is $MAX_ENTRIES")
        }

        return try {
            output.parentFile?.mkdirs()
            val part = File(output.parentFile, "${output.name}.part")
            ZipOutputStream(part.outputStream().buffered()).use { zip ->
                for (file in files) {
                    val entryName = file.path
                        .removePrefix(if (source.isDirectory) source.path + File.separator else source.parentFile.path + File.separator)
                        .replace(File.separatorChar, '/')
                    zip.putNextEntry(ZipEntry(entryName))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            if (!part.renameTo(output)) {
                part.delete()
                return ToolResult.Failure("could not finalise ${sandbox.displayName(output)}")
            }
            ToolResult.Success("zipped ${files.size} files into ${sandbox.displayName(output)} (${output.length()} bytes)")
        } catch (e: Exception) {
            ToolResult.Failure("zip failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_ENTRIES = 5_000
    }
}

/**
 * Extracts a zip into the sandbox.
 *
 * Two refusals carry the weight: an entry name with `..`, a drive letter or a leading slash is a
 * zip-slip attempt, and the *actual* bytes written are counted so a declared-size lie cannot turn
 * into a zip bomb. Both are checked per entry, not once up front.
 */
class ArchiveUnzipTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "archive_unzip"
    override val description: String = "Extract a zip archive inside the Niro sandbox into a target folder."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "archive":{"type":"string","description":"Path to the .zip inside the sandbox."},
          "into":{"type":"string","description":"Target folder inside the sandbox."}
        },"required":["archive","into"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val archiveName = args.text("archive") ?: return ToolResult.Failure("missing required argument: archive")
        val intoName = args.text("into") ?: return ToolResult.Failure("missing required argument: into")
        val archive = when (val r = sandbox.resolve(archiveName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        val into = when (val r = sandbox.resolve(intoName)) {
            is SandboxResolution.Allowed -> r.file
            is SandboxResolution.Refused -> return ToolResult.Failure(r.reason)
        }
        if (!archive.isFile) return ToolResult.Failure("no such archive: ${sandbox.displayName(archive)}")

        var written = 0L
        var entries = 0
        try {
            ZipFile(archive).use { zip ->
                val names = zip.entries().toList()
                if (names.size > MAX_ENTRIES) {
                    return ToolResult.Failure("archive has ${names.size} entries; the cap is $MAX_ENTRIES")
                }
                for (entry in names) {
                    if (entry.isDirectory) continue
                    if (!ZipSafety.isSafeEntryName(entry.name)) {
                        return ToolResult.Failure("refusing unsafe archive entry: ${entry.name}")
                    }
                    val relative = entry.name.replace('/', File.separatorChar)
                    val destination = File(into, relative).canonicalFile
                    // Second line of defence: the resolved path must still be under the target.
                    if (!destination.path.startsWith(into.canonicalFile.path + File.separator)) {
                        return ToolResult.Failure("refusing archive entry that escapes the target: ${entry.name}")
                    }
                    destination.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        destination.outputStream().buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                written += read
                                if (written > MAX_TOTAL_BYTES) {
                                    destination.delete()
                                    return ToolResult.Failure(
                                        "archive expands past the $MAX_TOTAL_BYTES-byte cap; refusing the rest",
                                    )
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    entries++
                }
            }
        } catch (e: Exception) {
            return ToolResult.Failure("unzip failed: ${e.message ?: e::class.simpleName}")
        }
        return ToolResult.Success("extracted $entries files ($written bytes) into ${sandbox.displayName(into)}")
    }

    private companion object {
        const val MAX_ENTRIES = 5_000
        const val MAX_TOTAL_BYTES: Long = 64L * 1024 * 1024
    }
}

/** Reads a CSV file as an aligned table, capped so a huge file cannot flood the prompt. */
class CsvReadTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "csv_read"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Read a CSV/TSV file from the Niro sandbox as a table."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "delimiter":{"type":"string","description":"Field separator. Default comma."},
          "limit":{"type":"integer","description":"Max rows. Default 200."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        val delimiter = args.text("delimiter")?.firstOrNull() ?: ','
        val limit = (args.int("limit") ?: 200).coerceIn(1, 2_000)

        val text = runCatching { file.readText() }.getOrElse {
            return ToolResult.Failure("read failed: ${it.message ?: it::class.simpleName}")
        }
        val rows = Csv.parse(text, delimiter)
        if (rows.isEmpty()) return ToolResult.Success("(empty file)")

        val width = rows.maxOf { it.size }.coerceAtMost(MAX_COLUMNS)
        val shown = rows.take(limit).joinToString("\n") { row ->
            (0 until width).joinToString(" | ") { index -> row.getOrNull(index).orEmpty().take(MAX_CELL) }
        }
        val footer = if (rows.size > limit) "\n\n[${rows.size - limit} more rows not shown]" else ""
        return ToolResult.Success(clampUtf8(shown + footer, limits.maxBytes))
    }

    private companion object {
        const val MAX_COLUMNS = 24
        const val MAX_CELL = 120
    }
}

/** Minimal RFC4180 parser: quotes delimit fields, doubled quotes escape, newlines may sit inside quotes. */
internal object Csv {
    fun parse(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        while (index < text.length) {
            val c = text[index]
            when {
                quoted && c == '"' && index + 1 < text.length && text[index + 1] == '"' -> {
                    field.append('"')
                    index++
                }
                c == '"' -> quoted = !quoted
                !quoted && c == delimiter -> {
                    row.add(field.toString())
                    field.clear()
                }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
                    row.add(field.toString())
                    field.clear()
                    if (row.any { it.isNotEmpty() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> field.append(c)
            }
            index++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            if (row.any { it.isNotEmpty() }) rows.add(row)
        }
        return rows
    }
}
