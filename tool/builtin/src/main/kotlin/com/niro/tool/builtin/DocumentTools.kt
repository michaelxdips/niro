package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.util.zip.Inflater
import java.util.zip.ZipFile

/** Reads the text out of a .docx without a dependency: it is a zip whose word/document.xml holds the text. */
class DocxReadTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "docx_read"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Read the text of a .docx document inside the Niro sandbox."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path to the .docx file."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        if (file.extension.lowercase() != "docx") return ToolResult.Failure("not a .docx file")
        if (file.length() > MAX_BYTES) return ToolResult.Failure("document is larger than $MAX_BYTES bytes")

        return try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("word/document.xml")
                    ?: return ToolResult.Failure("not a valid docx: word/document.xml is missing")
                val xml = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                val text = DocxText.fromDocumentXml(xml)
                if (text.isBlank()) ToolResult.Success("(document has no text)") else
                    ToolResult.Success(clampUtf8(text, limits.maxBytes))
            }
        } catch (e: Exception) {
            ToolResult.Failure("docx read failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_BYTES: Long = 20L * 1024 * 1024
    }
}

/** WordprocessingML to plain text: paragraphs become newlines, runs are concatenated. */
internal object DocxText {

    fun fromDocumentXml(xml: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < xml.length) {
            val paragraphEnd = xml.indexOf("</w:p>", index)
            val textStart = xml.indexOf("<w:t", index)
            // A </w:p> before the next <w:t> means an empty or non-text paragraph.
            if (paragraphEnd in 0 until (if (textStart < 0) xml.length else textStart)) {
                out.append('\n')
                index = paragraphEnd + "</w:p>".length
                continue
            }
            if (textStart < 0) break
            val openEnd = xml.indexOf('>', textStart)
            if (openEnd < 0) break
            // `<w:t/>` is an empty run.
            if (xml[openEnd - 1] == '/') {
                index = openEnd + 1
                continue
            }
            val close = xml.indexOf("</w:t>", openEnd)
            if (close < 0) break
            out.append(unescape(xml.substring(openEnd + 1, close)))
            index = close + "</w:t>".length
        }
        return out.toString()
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun unescape(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

/**
 * Extracts text from a PDF's content streams.
 *
 * Covers what a real document actually uses: uncompressed streams, FlateDecode streams, literal
 * strings shown with Tj and arrays shown with TJ. It does not do font subsetting, encodings or
 * layout, so the output is the text in reading order as the producer wrote it, not a reconstruction.
 */
object PdfTextExtractor {

    fun extract(bytes: ByteArray, maxChars: Int = 200_000): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        var cursor = 0
        while (out.length < maxChars) {
            val streamAt = raw.indexOf("stream", cursor)
            if (streamAt < 0) break
            val bodyStart = when {
                raw.startsWith("stream\r\n", streamAt) -> streamAt + 8
                raw.startsWith("stream\n", streamAt) -> streamAt + 7
                else -> streamAt + 6
            }
            val streamEnd = raw.indexOf("endstream", bodyStart)
            if (streamEnd < 0) break
            val header = raw.substring(maxOf(0, streamAt - 400), streamAt)
            val body = raw.substring(bodyStart, streamEnd)
            val decoded = if (header.contains("/FlateDecode")) inflate(body) else body
            if (decoded != null) {
                out.append(ContentStream.text(decoded))
                out.append('\n')
            }
            cursor = streamEnd + "endstream".length
        }
        return out.toString().replace(Regex("\n{3,}"), "\n\n").trim().take(maxChars)
    }

    private fun inflate(body: String): String? = try {
        val bytes = body.toByteArray(Charsets.ISO_8859_1)
        val inflater = Inflater()
        inflater.setInput(bytes)
        val buffer = ByteArray(maxOf(1024, bytes.size * 4))
        val length = inflater.inflate(buffer)
        inflater.end()
        String(buffer, 0, length, Charsets.ISO_8859_1)
    } catch (e: Exception) {
        null
    }
}

/** The text operators of one decoded content stream. */
internal object ContentStream {

    fun text(stream: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < stream.length) {
            when {
                stream[index] == '(' -> {
                    val (text, next) = readLiteral(stream, index + 1)
                    out.append(text)
                    index = next
                }
                stream.startsWith("T*", index) -> {
                    out.append('\n')
                    index += 2
                }
                stream.startsWith("ET", index) -> {
                    out.append('\n')
                    index += 2
                }
                else -> index++
            }
        }
        return out.toString()
    }

    /** Reads a PDF literal string, honouring escapes and balanced parentheses. */
    private fun readLiteral(stream: String, start: Int): Pair<String, Int> {
        val text = StringBuilder()
        var depth = 1
        var index = start
        while (index < stream.length && depth > 0) {
            val c = stream[index]
            when {
                c == '\\' && index + 1 < stream.length -> {
                    when (val escaped = stream[index + 1]) {
                        'n' -> text.append('\n')
                        'r' -> text.append('\r')
                        't' -> text.append('\t')
                        '(', ')', '\\' -> text.append(escaped)
                        else -> text.append(escaped)
                    }
                    index += 2
                }
                c == '(' -> { depth++; text.append(c); index++ }
                c == ')' -> { depth--; if (depth > 0) text.append(c); index++ }
                else -> { text.append(c); index++ }
            }
        }
        return text.toString() to index
    }
}

/** Reads the text of a PDF inside the sandbox. */
class PdfExtractTextTool(
    sandbox: Sandbox,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = "pdf_extract_text"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Extract the text of a PDF inside the Niro sandbox."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path to the .pdf file."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val t = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(t.message)
            is Target.Ok -> t.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        if (file.extension.lowercase() != "pdf") return ToolResult.Failure("not a .pdf file")
        if (file.length() > MAX_BYTES) return ToolResult.Failure("file is larger than $MAX_BYTES bytes")

        return try {
            val bytes = file.readBytes()
            val raw = String(bytes, Charsets.ISO_8859_1)
            if (!raw.startsWith("%PDF-")) {
                return ToolResult.Failure("not a PDF: missing the %PDF- header")
            }
            // An encrypted document cannot be decoded without the password: that is a permission
            // problem, not damage, and the model must be told which one it is.
            if (raw.contains("/Encrypt")) {
                throw SecurityException("the document is encrypted")
            }
            if (!raw.contains("%%EOF")) {
                throw java.io.IOException("missing the %%EOF trailer")
            }
            val text = PdfTextExtractor.extract(bytes, limits.maxBytes * 4)
            if (text.isBlank()) {
                ToolResult.Failure("no extractable text; the document may be scanned images")
            } else {
                ToolResult.Success(clampUtf8(text, limits.maxBytes))
            }
        } catch (e: SecurityException) {
            ToolResult.Failure(
                "pdf is password protected: ${e.message ?: "the document is encrypted"}. " +
                    "Remove the password before reading it.",
            )
        } catch (e: java.io.IOException) {
            ToolResult.Failure(
                "pdf is corrupt or unreadable: ${e.message ?: e::class.simpleName}. " +
                    "The file may be truncated or not a real PDF.",
            )
        } catch (e: Exception) {
            ToolResult.Failure("pdf extract failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private companion object {
        const val MAX_BYTES: Long = 32L * 1024 * 1024
    }
}
