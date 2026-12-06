package com.niro.chat.ui.components

/**
 * Block-level markdown splitting for chat answers.
 *
 * Deliberately not CommonMark: a general parser is a large dependency whose behaviour we cannot
 * verify offline, and a chat answer exercises a small subset. Unknown syntax degrades to a paragraph
 * rather than being mangled or dropped, and an unterminated fence still produces a code block, which
 * is exactly what a *streaming* answer looks like halfway through.
 *
 * Pure Kotlin (no Compose imports) so it is JVM-unit-testable: see MarkdownParserTest.
 */
/** One `- [ ]` / `- [x]` item. [checked] is the state the author wrote, never a claim we can edit. */
data class MdTaskItem(val checked: Boolean, val text: String)

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Code(val code: String, val language: String?) : MdBlock
    data class BulletList(val items: List<String>) : MdBlock
    data class OrderedList(val items: List<String>, val start: Int) : MdBlock
    data class Quote(val text: String) : MdBlock
    /** Pipe table: the header row plus data rows, all cells already split and trimmed. */
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class TaskList(val items: List<MdTaskItem>) : MdBlock
    /** Block math: the TeX source, flattened for display by [texToUnicode]. */
    data class Math(val tex: String) : MdBlock
    data object Rule : MdBlock
}

private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
private val bulletRegex = Regex("^\\s*[-*+]\\s+(.*)$")
private val orderedRegex = Regex("^\\s*(\\d{1,9})[.)]\\s+(.*)$")
private val taskRegex = Regex("^\\s*[-*+]\\s+\\[([ xX])]\\s+(.*)$")
private val ruleRegex = Regex("^\\s*([-*_])\\1{2,}\\s*$")
private val mathLanguageRegex = Regex("^(math|tex|latex)$", RegexOption.IGNORE_CASE)

/** `|---|:---:|` style separator: the row that turns the preceding pipe row into a table header. */
private val tableSeparatorRegex = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
private val tableRowRegex = Regex("^\\s*\\|.*\\|\\s*$|^\\s*[^|]+\\s*\\|\\s*[^|]+$")

internal fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

fun parseMarkdownBlocks(text: String): List<MdBlock> {
    if (text.isEmpty()) return emptyList()

    val blocks = mutableListOf<MdBlock>()
    val paragraph = StringBuilder()
    val code = StringBuilder()
    val listItems = mutableListOf<String>()
    val taskItems = mutableListOf<MdTaskItem>()
    val quote = StringBuilder()
    val math = StringBuilder()
    var inCode = false
    var inMath = false
    var language: String? = null
    var listStart = 1
    var listOrdered = false
    var listTask = false

    fun flushParagraph() {
        val value = paragraph.toString().trim('\n')
        if (value.isNotBlank()) blocks += MdBlock.Paragraph(value)
        paragraph.clear()
    }

    fun flushList() {
        when {
            listTask && taskItems.isNotEmpty() -> blocks += MdBlock.TaskList(taskItems.toList())
            !listTask && listItems.isNotEmpty() -> blocks += if (listOrdered) {
                MdBlock.OrderedList(listItems.toList(), listStart)
            } else {
                MdBlock.BulletList(listItems.toList())
            }
        }
        listItems.clear()
        taskItems.clear()
        listTask = false
    }

    fun flushQuote() {
        val value = quote.toString().trim('\n')
        if (value.isNotBlank()) blocks += MdBlock.Quote(value)
        quote.clear()
    }

    fun flushAll() {
        flushParagraph()
        flushList()
        flushQuote()
    }

    val lines = text.lines()
    var index = 0
    while (index < lines.size) {
        val line = lines[index].trimEnd()
        val trimmed = line.trim()
        val fence = trimmed.startsWith("```")
        val mathFenceLine = !inCode && (
            trimmed == "$$" ||
                (trimmed.length > 4 && trimmed.startsWith("$$") && trimmed.endsWith("$$"))
            )

        // A pipe row followed by a separator row is a table; everything else that contains pipes is
        // prose (a streamed half-table renders as text until its separator arrives).
        val next = lines.getOrNull(index + 1)?.trimEnd()
        val tableStart = !inCode && !inMath && tableRowRegex.containsMatchIn(line) &&
            line.contains('|') && next != null && tableSeparatorRegex.matches(next)

        when {
            inMath -> {
                if (trimmed == "$$") {
                    blocks += MdBlock.Math(math.toString().trim())
                    math.clear()
                    inMath = false
                } else {
                    math.appendLine(line)
                }
            }

            mathFenceLine -> {
                flushAll()
                if (trimmed == "$$") {
                    inMath = true
                } else {
                    blocks += MdBlock.Math(trimmed.removePrefix("$$").removeSuffix("$$").trim())
                }
            }

            fence -> {
                if (inCode) {
                    val body = code.toString().trimEnd('\n')
                    blocks += if (language != null && mathLanguageRegex.matches(language!!)) {
                        MdBlock.Math(body)
                    } else {
                        MdBlock.Code(body, language)
                    }
                    code.clear()
                    language = null
                } else {
                    flushAll()
                    language = trimmed.removePrefix("```").trim().substringBefore(' ').ifEmpty { null }
                }
                inCode = !inCode
            }

            inCode -> code.appendLine(line)

            tableStart -> {
                flushAll()
                val header = splitTableRow(line)
                index += 2
                val rows = mutableListOf<List<String>>()
                while (index < lines.size) {
                    val row = lines[index].trimEnd()
                    if (row.isBlank() || !row.contains('|')) break
                    rows += splitTableRow(row)
                    index++
                }
                blocks += MdBlock.Table(header = header, rows = rows)
                continue
            }

            line.isBlank() -> flushAll()

            ruleRegex.matches(line) -> {
                flushAll()
                blocks += MdBlock.Rule
            }

            headingRegex.matches(line) -> {
                flushAll()
                val match = headingRegex.find(line)!!
                blocks += MdBlock.Heading(match.groupValues[1].length, match.groupValues[2].trim())
            }

            taskRegex.matches(line) -> {
                flushParagraph()
                flushQuote()
                if (!listTask) flushList()
                listOrdered = false
                listTask = true
                val match = taskRegex.find(line)!!
                taskItems += MdTaskItem(
                    checked = match.groupValues[1].equals("x", ignoreCase = true),
                    text = match.groupValues[2].trim(),
                )
            }

            bulletRegex.matches(line) -> {
                flushParagraph()
                flushQuote()
                if (listTask) flushList()
                if (listOrdered) flushList()
                listOrdered = false
                listItems += bulletRegex.find(line)!!.groupValues[1].trim()
            }

            orderedRegex.matches(line) -> {
                flushParagraph()
                flushQuote()
                if (listTask) flushList()
                val match = orderedRegex.find(line)!!
                if (!listOrdered) {
                    flushList()
                    listOrdered = true
                    listStart = match.groupValues[1].toIntOrNull() ?: 1
                }
                listItems += match.groupValues[2].trim()
            }

            line.trimStart().startsWith(">") -> {
                flushParagraph()
                flushList()
                quote.appendLine(line.trimStart().removePrefix(">").trimStart())
            }

            else -> {
                flushList()
                flushQuote()
                paragraph.appendLine(line)
            }
        }
        index++
    }

    // Streaming-friendly: an open fence and an unclosed display block still render as their block.
    when {
        inCode -> {
            val body = code.toString().trimEnd('\n')
            blocks += if (language != null && mathLanguageRegex.matches(language!!)) {
                MdBlock.Math(body)
            } else {
                MdBlock.Code(body, language)
            }
        }
        inMath -> blocks += MdBlock.Math(math.toString().trim())
        else -> flushAll()
    }

    return if (blocks.isEmpty()) listOf(MdBlock.Paragraph(text)) else blocks
}

enum class InlineKind { PLAIN, BOLD, ITALIC, CODE, STRIKE, LINK, CITATION, MATH }

data class InlineSpan(val kind: InlineKind, val text: String, val href: String? = null)

private val linkRegex = Regex("^!?\\[([^\\]]*)\\]\\(([^)\\s]+)\\)")
private val citationRegex = Regex("^\\[(\\d{1,3})\\]")

/**
 * Inline emphasis pass: bold, italic, inline code, strikethrough, links. Unmatched markers are kept
 * as literal text (never dropped), so a partially streamed `**bol` is shown verbatim until it closes.
 */
fun inlineSpans(text: String): List<InlineSpan> {
    val spans = mutableListOf<InlineSpan>()
    val plain = StringBuilder()

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            spans += InlineSpan(InlineKind.PLAIN, plain.toString())
            plain.clear()
        }
    }

    var index = 0
    while (index < text.length) {
        val rest = text.substring(index)
        val pair = when {
            rest.startsWith("**") -> "**" to InlineKind.BOLD
            rest.startsWith("__") -> "__" to InlineKind.BOLD
            rest.startsWith("~~") -> "~~" to InlineKind.STRIKE
            rest.startsWith("`") -> "`" to InlineKind.CODE
            rest.startsWith("*") -> "*" to InlineKind.ITALIC
            rest.startsWith("_") -> "_" to InlineKind.ITALIC
            else -> null
        }

        if (pair == null) {
            val link = linkRegex.find(rest)
            val citation = if (link == null) citationRegex.find(rest) else null
            val inlineMath = if (link == null && citation == null) inlineMathAt(rest) else null
            if (link != null) {
                flushPlain()
                spans += InlineSpan(InlineKind.LINK, link.groupValues[1], link.groupValues[2])
                index += link.value.length
            } else if (citation != null) {
                // `[1]` is a citation marker, not a broken link: it gets its own quiet style instead of
                // being emitted as literal brackets that look like a parser failure.
                flushPlain()
                spans += InlineSpan(InlineKind.CITATION, citation.groupValues[1])
                index += citation.value.length
            } else if (inlineMath != null) {
                flushPlain()
                spans += InlineSpan(InlineKind.MATH, inlineMath.first)
                index += inlineMath.second
            } else {
                plain.append(rest.first())
                index++
            }
            continue
        }

        val (marker, kind) = pair
        val close = rest.indexOf(marker, startIndex = marker.length)
        val content = if (close > marker.length) rest.substring(marker.length, close) else null
        val opensOnContent = content != null && content.isNotBlank() && !content.first().isWhitespace()

        if (content != null && opensOnContent) {
            flushPlain()
            spans += InlineSpan(kind, content)
            index += close + marker.length
        } else {
            plain.append(rest.first())
            index++
        }
    }

    flushPlain()
    return spans
}

/**
 * `$...$` is math only when the closing delimiter sits on the same line and the content is plausibly
 * an expression. A price ("$5") has no closing delimiter at all, so it stays prose by construction.
 */
private fun inlineMathAt(rest: String): Pair<String, Int>? {
    if (rest.length < 3 || rest[0] != '$') return null
    if (rest.startsWith("$$")) return null
    var close = 1
    while (close < rest.length) {
        val char = rest[close]
        if (char == '\n') return null
        if (char == '$' && rest[close - 1] != '\\') break
        close++
    }
    if (close >= rest.length) return null
    val content = rest.substring(1, close)
    if (!looksLikeInlineMath(content)) return null
    return content to close + 1
}

/** Plain-text projection, used for clipboard copies and previews. */
fun markdownToPlainText(text: String): String = parseMarkdownBlocks(text).joinToString("\n\n") { block ->
    when (block) {
        is MdBlock.Paragraph -> inlineSpans(block.text).joinToString("") { span ->
            if (span.kind == InlineKind.MATH) texToUnicode(span.text) else span.text
        }
        is MdBlock.Heading -> block.text
        is MdBlock.Code -> block.code
        is MdBlock.BulletList -> block.items.joinToString("\n") { "• $it" }
        is MdBlock.OrderedList -> block.items.mapIndexed { i, item -> "${block.start + i}. $item" }.joinToString("\n")
        is MdBlock.Quote -> block.text.lines().joinToString("\n") { "> $it" }
        is MdBlock.Table -> (listOf(block.header) + block.rows).joinToString("\n") { it.joinToString(" | ") }
        is MdBlock.TaskList -> block.items.joinToString("\n") { item ->
            (if (item.checked) "- [x] " else "- [ ] ") + item.text
        }
        is MdBlock.Math -> texToUnicode(block.tex)
        MdBlock.Rule -> "---"
    }
}.trim()
