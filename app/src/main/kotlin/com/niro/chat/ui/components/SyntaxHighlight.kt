package com.niro.chat.ui.components

/**
 * Syntax highlighting for fenced code blocks.
 *
 * A hand-written scanner rather than a grammar library: the output has to be *lossless* (the
 * concatenation of its tokens is exactly the input) so a highlight bug can never corrupt what the
 * user copies out of a code block. That invariant is asserted by SyntaxHighlightTest.
 *
 * The language set is the one a chat about code actually produces. An unknown language yields a
 * single PLAIN token, which renders as it did before highlighting existed.
 */
enum class CodeTokenKind { PLAIN, KEYWORD, STRING, COMMENT, NUMBER, FUNCTION }

data class CodeToken(val kind: CodeTokenKind, val text: String)

private class LanguageSpec(
    val keywords: Set<String>,
    val lineComment: String?,
    val blockComment: Pair<String, String>?,
    val strings: Set<Char>,
    val tripleQuotes: Boolean = false,
    val caseInsensitiveKeywords: Boolean = false,
)

private val kotlinKeywords = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in",
    "interface", "is", "null", "object", "package", "return", "super", "this", "throw", "true",
    "try", "typealias", "typeof", "val", "var", "when", "while", "by", "catch", "constructor",
    "delegate", "dynamic", "field", "file", "finally", "get", "import", "init", "param", "property",
    "receiver", "set", "setparam", "where", "actual", "abstract", "annotation", "companion", "const",
    "crossinline", "data", "enum", "expect", "external", "final", "infix", "inline", "inner",
    "internal", "lateinit", "noinline", "open", "operator", "out", "override", "private",
    "protected", "public", "reified", "sealed", "suspend", "tailrec", "vararg",
)

private val javascriptKeywords = setOf(
    "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default",
    "delete", "do", "else", "export", "extends", "false", "finally", "for", "function", "if",
    "import", "in", "instanceof", "let", "new", "null", "return", "static", "super", "switch",
    "this", "throw", "true", "try", "typeof", "undefined", "var", "void", "while", "with", "yield",
    "async", "interface", "type", "enum", "implements", "private", "protected", "public", "readonly",
)

private val pythonKeywords = setOf(
    "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif",
    "else", "except", "False", "finally", "for", "from", "global", "if", "import", "in", "is",
    "lambda", "None", "nonlocal", "not", "or", "pass", "raise", "return", "True", "try", "while",
    "with", "yield", "match", "case", "self",
)

private val shellKeywords = setOf(
    "if", "then", "else", "elif", "fi", "for", "in", "do", "done", "while", "until", "case",
    "esac", "function", "return", "local", "export", "readonly", "echo", "cd", "exit", "set",
    "unset", "shift", "source", "alias", "sudo",
)

private val sqlKeywords = setOf(
    "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create",
    "table", "alter", "drop", "index", "on", "join", "inner", "left", "right", "outer", "group",
    "by", "order", "having", "limit", "offset", "as", "and", "or", "not", "null", "is", "in",
    "exists", "case", "when", "then", "else", "end", "distinct", "union", "all", "between",
    "primary", "key", "foreign", "references", "default", "unique", "constraint", "begin", "commit",
    "rollback", "with", "recursive", "pragma",
)

private val cLikeSpec = LanguageSpec(
    keywords = kotlinKeywords + javascriptKeywords,
    lineComment = "//",
    blockComment = "/*" to "*/",
    strings = setOf('"', '\''),
    tripleQuotes = true,
)

private val pythonSpec = LanguageSpec(
    keywords = pythonKeywords,
    lineComment = "#",
    blockComment = null,
    strings = setOf('"', '\''),
    tripleQuotes = true,
)

private val shellSpec = LanguageSpec(
    keywords = shellKeywords,
    lineComment = "#",
    blockComment = null,
    strings = setOf('"', '\''),
)

private val sqlSpec = LanguageSpec(
    keywords = sqlKeywords,
    lineComment = "--",
    blockComment = "/*" to "*/",
    strings = setOf('\''),
    caseInsensitiveKeywords = true,
)

private fun specFor(language: String?): LanguageSpec? = when (language?.trim()?.lowercase()) {
    null, "", "text", "txt", "plain", "plaintext", "output" -> null
    "py", "python", "python3" -> pythonSpec
    "sh", "bash", "zsh", "shell", "console", "powershell", "ps1" -> shellSpec
    "sql", "sqlite", "postgres", "postgresql", "mysql" -> sqlSpec
    // Everything else that is plausibly source code shares the C-family scanner. A language we do
    // not recognise still gets comments/strings/numbers, which is where most of the signal is.
    else -> cLikeSpec
}

private fun isIdentifierStart(char: Char): Boolean = char.isLetter() || char == '_' || char == '$'

private fun isIdentifierPart(char: Char): Boolean = char.isLetterOrDigit() || char == '_' || char == '$'

/**
 * Tokenizes [code]. Guarantees `tokens.joinToString("") { it.text } == code`.
 */
fun highlightCode(code: String, language: String?): List<CodeToken> {
    if (code.isEmpty()) return emptyList()
    val spec = specFor(language) ?: return listOf(CodeToken(CodeTokenKind.PLAIN, code))

    val tokens = mutableListOf<CodeToken>()
    val plain = StringBuilder()

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            tokens += CodeToken(CodeTokenKind.PLAIN, plain.toString())
            plain.clear()
        }
    }

    fun emit(kind: CodeTokenKind, text: String) {
        if (text.isEmpty()) return
        flushPlain()
        tokens += CodeToken(kind, text)
    }

    var index = 0
    while (index < code.length) {
        val rest = code.substring(index)
        val char = code[index]

        val lineComment = spec.lineComment
        if (lineComment != null && rest.startsWith(lineComment)) {
            val end = code.indexOf('\n', index).let { if (it < 0) code.length else it }
            emit(CodeTokenKind.COMMENT, code.substring(index, end))
            index = end
            continue
        }

        val block = spec.blockComment
        if (block != null && rest.startsWith(block.first)) {
            val close = code.indexOf(block.second, index + block.first.length)
            val end = if (close < 0) code.length else close + block.second.length
            emit(CodeTokenKind.COMMENT, code.substring(index, end))
            index = end
            continue
        }

        if (char in spec.strings) {
            val triple = spec.tripleQuotes && rest.startsWith("$char$char$char")
            val opener = if (triple) "$char$char$char" else char.toString()
            val end = findStringEnd(code, index, opener, char)
            emit(CodeTokenKind.STRING, code.substring(index, end))
            index = end
            continue
        }

        if (char.isDigit()) {
            var end = index
            while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '.' || code[end] == '_')) end++
            emit(CodeTokenKind.NUMBER, code.substring(index, end))
            index = end
            continue
        }

        if (isIdentifierStart(char)) {
            var end = index
            while (end < code.length && isIdentifierPart(code[end])) end++
            val word = code.substring(index, end)
            val keyword = if (spec.caseInsensitiveKeywords) {
                word.lowercase() in spec.keywords
            } else {
                word in spec.keywords
            }
            val nextNonSpace = code.drop(end).firstOrNull { !it.isWhitespace() }
            when {
                keyword -> emit(CodeTokenKind.KEYWORD, word)
                nextNonSpace == '(' -> emit(CodeTokenKind.FUNCTION, word)
                else -> plain.append(word)
            }
            index = end
            continue
        }

        plain.append(char)
        index++
    }

    flushPlain()
    return tokens
}

/** Index just past the closing delimiter, or the end of input for an unterminated string. */
private fun findStringEnd(code: String, start: Int, opener: String, quote: Char): Int {
    val contentStart = start + opener.length
    var index = contentStart
    while (index < code.length) {
        val char = code[index]
        when {
            char == '\\' -> index += 2
            char == quote -> {
                // A triple-quoted block closes only on three quotes.
                if (opener.length == 3) {
                    if (code.startsWith(opener, index)) return index + 3
                    index++
                } else {
                    return index + 1
                }
            }
            else -> index++
        }
    }
    return code.length
}
