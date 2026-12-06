package com.niro.chat.data.artifact

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * One persisted tool call, as the projection needs it. Deliberately not the Room entity: the same
 * shape is produced from a `ToolCallEntity` row by the caller, which keeps this file free of Android
 * and makes the projection unit-testable on the JVM.
 */
data class ArtifactCall(
    val toolName: String,
    val output: String,
    val argumentsJson: String = "",
    val isError: Boolean = false,
)

/**
 * Turns a tool call into the deliverables it left behind.
 *
 * The rule the user asked for: **the call's output names a file that actually exists in the sandbox**.
 * Nothing is inferred from the tool's name or its arguments, so a call that merely *read* a file can
 * never present that file as something new, and a tool that says it wrote a file it did not write is
 * not trusted either. `isError` short-circuits first: a failed call produced nothing.
 *
 * Output is model-visible text, so every candidate is re-resolved through [ArtifactSandbox.file],
 * which refuses traversal, absolute paths, control characters, directories and anything whose
 * canonical location escapes the root. A refused candidate is dropped, not reported: the card is a
 * list of what the user can open, not an error log.
 */
fun projectArtifacts(call: ArtifactCall, sandbox: ArtifactSandbox): List<Artifact> {
    if (call.isError) return emptyList()
    if (call.toolName.substringAfterLast('.').lowercase() in READ_ONLY_TOOLS) return emptyList()

    val found = LinkedHashMap<String, Artifact>()
    for (token in candidatePaths(call.output)) {
        if (found.size >= MAX_ARTIFACTS_PER_CALL) break
        val resolution = sandbox.file(token)
        if (resolution !is ArtifactResolution.Allowed) continue
        val file = resolution.file
        val relative = sandbox.relative(file) ?: continue
        if (relative in found) continue
        val extension = file.name.substringAfterLast('.', "")
        found[relative] = Artifact(
            kind = artifactKindOf(extension),
            path = relative,
            displayName = file.name,
            byteSize = file.length(),
            mimeType = artifactMimeType(extension),
            content = ArtifactContent.File(file.path),
            toolName = call.toolName,
        )
    }
    return found.values.toList()
}

/**
 * Fenced `html`, `svg` and `mermaid` blocks in an assistant answer, as artifacts that never touch the
 * disk. The body is the block's text and the path is a synthetic `inline/block-N.<ext>` token used as
 * the card's identity; [Artifact.absolutePath] stays null so nothing can try to open or share it.
 *
 * Only those three labels: a `kotlin` block is the message's code sample, not a deliverable, and the
 * projection must not turn every answer into a pile of cards.
 */
fun projectInlineArtifacts(message: String, maxArtifacts: Int = MAX_ARTIFACTS_PER_CALL): List<Artifact> {
    if (message.isEmpty()) return emptyList()
    val artifacts = ArrayList<Artifact>()
    var marker: String? = null
    var label = ""
    val body = StringBuilder()

    for (line in message.lineSequence()) {
        val fence = fenceOf(line)
        if (marker == null) {
            if (fence != null) {
                marker = fence.marker
                label = fence.label
                body.setLength(0)
            }
            continue
        }
        if (fence != null && fence.marker == marker && fence.label.isEmpty()) {
            inlineArtifact(artifacts.size + 1, label, body.toString().trimEnd('\n'))?.let(artifacts::add)
            marker = null
            if (artifacts.size >= maxArtifacts) break
            continue
        }
        body.append(line).append('\n')
    }
    return artifacts
}

/**
 * All artifacts of one assistant turn: files the tools wrote, then the fenced blocks in [message].
 * The integrator calls this once per message and renders the result with `ArtifactStrip`.
 */
fun projectArtifacts(
    calls: List<ArtifactCall>,
    sandbox: ArtifactSandbox,
    message: String,
): List<Artifact> {
    val artifacts = projectArtifacts(calls, sandbox).toMutableList()
    for (inline in projectInlineArtifacts(message)) {
        if (artifacts.size >= MAX_ARTIFACTS_PER_TURN) break
        if (artifacts.none { it.path == inline.path }) artifacts += inline
    }
    return artifacts
}

/** One fenced block, or null when the label is not a deliverable or the block is empty. */
private fun inlineArtifact(index: Int, label: String, body: String): Artifact? {
    val extension = when (label) {
        "html" -> "html"
        "svg" -> "svg"
        "mermaid" -> "mmd"
        else -> return null
    }
    if (body.isBlank()) return null
    val name = "block-$index.$extension"
    return Artifact(
        kind = artifactKindOf(extension),
        path = "inline/$name",
        displayName = name,
        byteSize = body.toByteArray(Charsets.UTF_8).size.toLong(),
        mimeType = artifactMimeType(extension),
        content = ArtifactContent.Inline(body = body, language = label),
        toolName = INLINE_TOOL_NAME,
    )
}

private data class Fence(val marker: String, val label: String)

/**
 * Fence opener/closer: three backticks or tildes, optionally indented (the fenced-block form, not a
 * four-space code block). The info string's first word is the label; a closing fence has none.
 * `ponytail:` one line-based pass; indented blocks inside list items are read as if unindented.
 */
private fun fenceOf(line: String): Fence? {
    val trimmed = line.trimStart(' ', '\t')
    val marker = when {
        trimmed.startsWith("```") -> "```"
        trimmed.startsWith("~~~") -> "~~~"
        else -> return null
    }
    val info = trimmed.drop(3).trim()
    return Fence(marker, info.substringBefore(' ').lowercase())
}

private const val INLINE_TOOL_NAME = "assistant"

/** Every artifact of a turn, in call order, one entry per path (a file written twice is one card). */
fun projectArtifacts(calls: List<ArtifactCall>, sandbox: ArtifactSandbox): List<Artifact> {
    val byPath = LinkedHashMap<String, Artifact>()
    for (call in calls) {
        for (artifact in projectArtifacts(call, sandbox)) {
            byPath.putIfAbsent(artifact.path, artifact)
        }
        if (byPath.size >= MAX_ARTIFACTS_PER_TURN) break
    }
    return byPath.values.toList()
}

/**
 * One persisted `ToolCallEntity` row without wrapping it first: `projectArtifacts(row.toolName,
 * row.output, row.isError, sandbox)`.
 */
fun projectArtifacts(
    toolName: String,
    output: String,
    isError: Boolean,
    sandbox: ArtifactSandbox,
): List<Artifact> = projectArtifacts(ArtifactCall(toolName = toolName, output = output, isError = isError), sandbox)

/**
 * Path-shaped tokens in free text. A token must end in `.<1-8 alphanumeric>` and may not contain
 * characters that never appear in a relative path we accept (`:`, quotes, brackets). Deliberately
 * simple: a quoted path containing a space is not recovered. Add a quoted-string pass the day a tool
 * prints one (`ponytail:` ceiling: one file per whitespace-delimited token).
 */
private val PATH_TOKEN = Regex("""[^\s"'`<>|*?:;,\[\](){}]+\.[A-Za-z0-9]{1,8}(?![A-Za-z0-9])""")

internal fun candidatePaths(output: String): List<String> =
    PATH_TOKEN.findAll(output).map { it.value }.distinct().toList()

private const val MAX_ARTIFACTS_PER_CALL = 8
private const val MAX_ARTIFACTS_PER_TURN = 24

/**
 * Tools whose success text quotes a path they did **not** produce. Without this list, reading
 * `docs/report.pdf` would render a card offering to "share" a file the agent only looked at.
 */
private val READ_ONLY_TOOLS = setOf(
    "file_read",
    "file_list",
    "file_glob",
    "file_grep",
    "file_info",
    "file_delete",
    "csv_read",
    "docx_read",
    "xlsx_read",
    "pdf_extract_text",
    "memory_search",
    "todo_list",
    "web_fetch",
)

/** Bounded text read result: [truncated] is true when the file was longer than the cap. */
data class ArtifactText(val body: String, val truncated: Boolean)

/**
 * Reads at most [maxBytes] of a text artifact. Returns null for a binary file (a NUL in the first
 * 8 KiB is the cheap, reliable signal) or an unreadable one, so the viewer can say so instead of
 * rendering mojibake.
 */
fun readArtifactText(file: File, maxBytes: Int = 1 shl 20): ArtifactText? {
    val bytes = readHead(file, maxBytes) ?: return null
    if (bytes.take(8 * 1024).any { it == 0.toByte() }) return null
    val body = String(bytes, Charsets.UTF_8)
    return ArtifactText(body = body, truncated = file.length() > bytes.size)
}

private fun readHead(file: File, maxBytes: Int): ByteArray? = runCatching {
    file.inputStream().buffered().use { input ->
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(chunk, 0, minOf(chunk.size, remaining))
            if (read < 0) break
            out.write(chunk, 0, read)
            remaining -= read
        }
        out.toByteArray()
    }
}.getOrNull()
