package com.niro.tool.builtin

import java.io.ByteArrayOutputStream

/**
 * A minimal, dependency-free PDF 1.4 writer for text.
 *
 * Deliberately not Android's `PdfDocument`: keeping this pure Kotlin means the byte output is testable
 * on the JVM, and it works in any module. The trade-off is honest: Helvetica only, WinAnsi characters
 * only, no images, no tables. That is enough for the report and summary documents a harness produces,
 * and it is the reason "Agora could not make a PDF" is fixed here rather than deferred.
 *
 * Line breaks are greedy word wrapping with approximate glyph widths; exact metrics would need the
 * Helvetica AFM table, which is not worth its weight for a readable document.
 */
object PdfText {

    private const val PAGE_WIDTH = 595f
    private const val PAGE_HEIGHT = 842f
    private const val MARGIN = 50f

    fun render(
        body: String,
        title: String? = null,
        fontSize: Float = 11f,
    ): ByteArray {
        val leading = fontSize * 1.45f
        val usable = PAGE_WIDTH - 2 * MARGIN
        val rowsPerPage = ((PAGE_HEIGHT - 2 * MARGIN - if (title.isNullOrBlank()) 0f else leading * 1.8f) / leading)
            .toInt()
            .coerceAtLeast(1)

        val lines = buildList {
            if (!title.isNullOrBlank()) {
                addAll(wrap(title, usable, fontSize * 1.25f))
                add("")
            }
            body.split("\r\n", "\n", "\r").forEach { paragraph ->
                addAll(wrap(paragraph, usable, fontSize))
            }
        }
        val pages = lines.chunked(rowsPerPage).ifEmpty { listOf(emptyList()) }

        val objects = mutableListOf<String>()
        val pageIds = pages.indices.map { 4 + it * 2 }
        val kids = pageIds.joinToString(" ") { "$it 0 R" }

        objects += "<< /Type /Catalog /Pages 2 0 R >>"
        objects += "<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>"
        objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"

        for ((index, pageLines) in pages.withIndex()) {
            val contentId = pageIds[index] + 1
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(PAGE_WIDTH)} ${num(PAGE_HEIGHT)}] " +
                "/Resources << /Font << /F1 3 0 R >> >> /Contents $contentId 0 R >>"
            val stream = contentStream(pageLines, fontSize, leading)
            objects += "<< /Length ${stream.toByteArray(Charsets.ISO_8859_1).size} >>\nstream\n$stream\nendstream"
        }

        return assemble(objects)
    }

    private fun contentStream(lines: List<String>, fontSize: Float, leading: Float): String {
        val out = StringBuilder()
        out.append("BT\n")
        out.append("/F1 ${num(fontSize)} Tf\n")
        out.append("${num(leading)} TL\n")
        out.append("${num(MARGIN)} ${num(PAGE_HEIGHT - MARGIN - fontSize)} Td\n")
        for ((index, line) in lines.withIndex()) {
            if (index > 0) out.append("T*\n")
            out.append("(").append(escape(line)).append(") Tj\n")
        }
        out.append("ET")
        return out.toString()
    }

    /** PDF strings are parenthesised, so the three delimiters must be backslash-escaped. */
    private fun escape(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            when (c) {
                '\\' -> out.append("\\\\")
                '(' -> out.append("\\(")
                ')' -> out.append("\\)")
                else -> out.append(if (c.code in 32..255) c else '?')
            }
        }
        return out.toString()
    }

    private fun wrap(text: String, usableWidth: Float, fontSize: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val wrapped = mutableListOf<String>()
        val current = StringBuilder()
        var width = 0f

        fun flush() {
            wrapped += current.toString()
            current.setLength(0)
            width = 0f
        }

        for (word in text.split(' ')) {
            val wordWidth = word.sumOf { (charWidth(it) * fontSize).toDouble() }.toFloat()
            val spaceWidth = charWidth(' ') * fontSize
            if (current.isNotEmpty() && width + spaceWidth + wordWidth > usableWidth) flush()
            if (current.isNotEmpty()) {
                current.append(' ')
                width += spaceWidth
            }
            if (wordWidth > usableWidth) {
                // A single unbreakable token: hard-split it rather than let it run off the page.
                for (c in word) {
                    val cw = charWidth(c) * fontSize
                    if (width + cw > usableWidth && current.isNotEmpty()) flush()
                    current.append(c)
                    width += cw
                }
            } else {
                current.append(word)
                width += wordWidth
            }
        }
        if (current.isNotEmpty() || wrapped.isEmpty()) wrapped += current.toString()
        return wrapped
    }

    private fun charWidth(c: Char): Float = when {
        c in "iIlj.,;:'!|`" -> 0.28f
        c in "mwMW" -> 0.90f
        c == ' ' -> 0.28f
        c in "frt()[]{}/\\-" -> 0.36f
        c.isUpperCase() -> 0.68f
        else -> 0.52f
    }

    /**
     * PDF numbers are always dot-decimal. `String.format` without an explicit locale would emit
     * `15,95` on an Indonesian or German device, which is a syntax error inside a content stream -
     * the file still opens, but the numbers silently read as 0.
     */
    private fun num(value: Float): String =
        if (value == value.toInt().toFloat()) {
            value.toInt().toString()
        } else {
            String.format(java.util.Locale.ROOT, "%.2f", value)
        }

    /** Emits the objects with a correct cross-reference table, which is what makes the file openable. */
    private fun assemble(objects: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
        val offsets = IntArray(objects.size + 1)
        for ((index, body) in objects.withIndex()) {
            offsets[index + 1] = out.size()
            out.write("${index + 1} 0 obj\n$body\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        }
        val xrefOffset = out.size()
        out.write("xref\n0 ${objects.size + 1}\n".toByteArray(Charsets.ISO_8859_1))
        out.write("0000000000 65535 f \n".toByteArray(Charsets.ISO_8859_1))
        for (index in 1..objects.size) {
            out.write(String.format("%010d 00000 n \n", offsets[index]).toByteArray(Charsets.ISO_8859_1))
        }
        out.write(
            ("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
                .toByteArray(Charsets.ISO_8859_1),
        )
        return out.toByteArray()
    }
}
