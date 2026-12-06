package com.niro.chat.data.portability

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The three text formats a portable export can be written as.
 *
 * JSON is the archive itself, the only format this build can import. Markdown and HTML are for
 * reading and sharing: they carry the same redacted rows, and they are never offered as an import
 * source, so a lossy human format can never be mistaken for a backup.
 */
enum class PortableExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
    val importable: Boolean,
) {
    JSON("json", "application/json", "JSON", importable = true),
    MARKDOWN("md", "text/markdown", "Markdown", importable = false),
    HTML("html", "text/html", "HTML", importable = false),
}

/**
 * Renders a redacted archive as JSON, Markdown or HTML.
 *
 * Redaction happens once, on the archive copy, before any renderer sees a string. A new format
 * therefore cannot forget it: there is no unredacted value in scope here. `PortableExportFormatTest`
 * proves that for all three formats with a real credential-shaped string stored in a message.
 */
object PortableExportFormats {

    private val timestamp: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.US).withZone(ZoneOffset.UTC)

    private val fileNameStamp: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US).withZone(ZoneOffset.UTC)

    fun export(
        archive: PortableArchive,
        format: PortableExportFormat,
        knownSecrets: Set<String> = emptySet(),
    ): String {
        val safe = PortableRedaction.redactArchive(archive, knownSecrets)
        return when (format) {
            PortableExportFormat.JSON -> PortableArchiveCodec.encode(safe)
            PortableExportFormat.MARKDOWN -> markdown(safe)
            PortableExportFormat.HTML -> html(safe)
        }
    }

    /** `niro-export-20261129-131200.json`, deterministic for a supplied clock. */
    fun fileName(format: PortableExportFormat, epochMs: Long): String =
        "niro-export-${fileNameStamp.format(Instant.ofEpochMilli(epochMs))}.${format.extension}"

    private fun markdown(archive: PortableArchive): String = buildString {
        val messageCount = archive.conversations.sumOf { it.messages.size }
        appendLine("# Niro conversation export")
        appendLine()
        appendLine(
            "Exported ${timestamp.format(Instant.ofEpochMilli(archive.exportedAtEpochMs))} " +
                "from Niro ${archive.appVersionName} (${archive.appVersionCode}).",
        )
        appendLine()
        appendLine("${archive.conversations.size} conversation(s), $messageCount message(s).")
        appendLine()
        appendLine(
            "Credential-shaped values are redacted before writing and appear as " +
                "${PortableRedaction.PLACEHOLDER}.",
        )
        archive.conversations.forEach { conversation ->
            appendLine()
            appendLine("---")
            appendLine()
            appendLine("## ${markdownHeading(conversation.title ?: "Untitled conversation")}")
            appendLine()
            appendLine(
                "Started ${timestamp.format(Instant.ofEpochMilli(conversation.createdAtEpochMs))}, " +
                    "updated ${timestamp.format(Instant.ofEpochMilli(conversation.updatedAtEpochMs))}.",
            )
            conversation.messages.forEach { message ->
                appendLine()
                appendLine("### ${roleLabel(message.role)}")
                appendLine()
                appendLine(message.content)
                val reasoning = message.reasoning
                if (!reasoning.isNullOrBlank()) {
                    appendLine()
                    appendLine("> Reasoning: ${reasoning.replace("\n", "\n> ")}")
                }
                if (message.status != "complete") {
                    appendLine()
                    appendLine("Status: ${message.status}")
                }
            }
            if (conversation.runs.isNotEmpty()) {
                appendLine()
                appendLine("Runs: ${conversation.runs.size}")
                conversation.runs.forEach { run ->
                    appendLine("- ${run.providerId} / ${run.modelId}: ${run.state}")
                }
            }
        }
        appendLine()
    }

    private fun html(archive: PortableArchive): String = buildString {
        val messageCount = archive.conversations.sumOf { it.messages.size }
        appendLine("<!DOCTYPE html>")
        appendLine("<html lang=\"en\">")
        appendLine("<head>")
        appendLine("<meta charset=\"utf-8\">")
        appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        appendLine("<title>Niro conversation export</title>")
        appendLine("<style>")
        appendLine("body{font-family:system-ui,sans-serif;line-height:1.5;margin:0 auto;max-width:46rem;padding:1.5rem;color:#171d19;background:#f6faf4}")
        appendLine("h1,h2,h3{line-height:1.25}section{margin:1.25rem 0}b,time{color:#404943;font-weight:600}")
        appendLine("p{white-space:normal}details{margin:.5rem 0}summary{cursor:pointer;color:#404943}")
        appendLine("</style>")
        appendLine("</head>")
        appendLine("<body>")
        appendLine("<header>")
        appendLine("<h1>Niro conversation export</h1>")
        appendLine(
            "<p>Exported ${escape(timestamp.format(Instant.ofEpochMilli(archive.exportedAtEpochMs)))} " +
                "from Niro ${escape(archive.appVersionName)} (${archive.appVersionCode}).</p>",
        )
        appendLine("<p>${archive.conversations.size} conversation(s), $messageCount message(s).</p>")
        appendLine(
            "<p>Credential-shaped values are redacted before writing and appear as " +
                "${escape(PortableRedaction.PLACEHOLDER)}.</p>",
        )
        appendLine("</header>")
        appendLine("<main>")
        archive.conversations.forEach { conversation ->
            appendLine("<article>")
            appendLine("<h2>${escape(conversation.title ?: "Untitled conversation")}</h2>")
            appendLine(
                "<p><b>Started</b> <time>${escape(timestamp.format(Instant.ofEpochMilli(conversation.createdAtEpochMs)))}</time> " +
                    "<b>Updated</b> <time>${escape(timestamp.format(Instant.ofEpochMilli(conversation.updatedAtEpochMs)))}</time></p>",
            )
            conversation.messages.forEach { message ->
                appendLine("<section>")
                appendLine(
                    "<h3>${escape(roleLabel(message.role))} " +
                        "<time>${escape(timestamp.format(Instant.ofEpochMilli(message.createdAtEpochMs)))}</time></h3>",
                )
                appendLine("<p>${escape(message.content).replace("\n", "<br>")}</p>")
                val reasoning = message.reasoning
                if (!reasoning.isNullOrBlank()) {
                    appendLine(
                        "<details><summary>Reasoning</summary><p>" +
                            escape(reasoning).replace("\n", "<br>") + "</p></details>",
                    )
                }
                if (message.status != "complete") {
                    appendLine("<p><b>Status</b> ${escape(message.status)}</p>")
                }
                appendLine("</section>")
            }
            if (conversation.runs.isNotEmpty()) {
                appendLine("<section><h3>Runs</h3><ul>")
                conversation.runs.forEach { run ->
                    appendLine(
                        "<li>${escape(run.providerId)} / ${escape(run.modelId)}: ${escape(run.state)}</li>",
                    )
                }
                appendLine("</ul></section>")
            }
            appendLine("</article>")
        }
        appendLine("</main>")
        appendLine("</body>")
        appendLine("</html>")
    }

    private fun roleLabel(role: String): String = when (role.uppercase(Locale.US)) {
        "USER" -> "User"
        "ASSISTANT" -> "Assistant"
        else -> role
    }

    /** A title is a single heading line: newlines would break the heading, so they become spaces. */
    private fun markdownHeading(title: String): String =
        title.replace("\r\n", " ").replace('\n', ' ').trim().ifEmpty { "Untitled conversation" }

    internal fun escape(value: String): String = buildString(value.length) {
        value.forEach { character ->
            when (character) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(character)
            }
        }
    }
}
