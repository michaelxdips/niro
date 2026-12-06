package com.niro.chat.data.media

/**
 * Page range grammar for the PDF picker: `1`, `1-3`, or `1-3,7,9-10`.
 *
 * Pure on purpose: the renderer is Android-only, but the rule that decides which pages get attached
 * is the part that can silently attach the wrong pages, so it is tested on the JVM.
 */
object PdfPageSelection {

    /** A page range larger than this is a "read the document" job, not an attachment. */
    const val MAX_PAGES: Int = 20

    fun parse(spec: String, pageCount: Int): Result<List<Int>> {
        if (pageCount <= 0) return Result.failure(IllegalArgumentException("this PDF has no pages"))
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("enter at least one page or range"))

        val pages = sortedSetOf<Int>()
        for (rawToken in trimmed.split(',')) {
            val token = rawToken.trim()
            if (token.isEmpty()) return Result.failure(IllegalArgumentException("empty page number"))
            val pagesInToken = parseToken(token, pageCount).getOrElse { return Result.failure(it) }
            pages += pagesInToken
        }
        if (pages.size > MAX_PAGES) {
            return Result.failure(
                IllegalArgumentException("select at most $MAX_PAGES pages, ${pages.size} were chosen"),
            )
        }
        return Result.success(pages.toList())
    }

    /** Renders a chosen set back into the same grammar, so the field can show what will be attached. */
    fun format(pages: List<Int>): String {
        val sorted = pages.distinct().sorted()
        if (sorted.isEmpty()) return ""
        val parts = mutableListOf<String>()
        var start = sorted.first()
        var previous = start
        for (page in sorted.drop(1)) {
            if (page == previous + 1) {
                previous = page
                continue
            }
            parts += if (start == previous) "$start" else "$start-$previous"
            start = page
            previous = page
        }
        parts += if (start == previous) "$start" else "$start-$previous"
        return parts.joinToString(",")
    }

    fun defaultSpec(pageCount: Int): String = if (pageCount > 0) "1" else ""

    private fun parseToken(token: String, pageCount: Int): Result<Set<Int>> {
        SINGLE.matchEntire(token)?.let { match ->
            val page = match.groupValues[1].toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("page number is too large: $token"))
            if (page !in 1..pageCount) {
                return Result.failure(IllegalArgumentException("page $page is outside 1..$pageCount"))
            }
            return Result.success(setOf(page))
        }
        RANGE.matchEntire(token)?.let { match ->
            val from = match.groupValues[1].toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("page number is too large: $token"))
            val to = match.groupValues[2].toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("page number is too large: $token"))
            if (from < 1 || to < 1) return Result.failure(IllegalArgumentException("pages start at 1"))
            if (from > to) return Result.failure(IllegalArgumentException("range $from-$to is backwards"))
            if (to > pageCount) {
                return Result.failure(IllegalArgumentException("page $to is outside 1..$pageCount"))
            }
            return Result.success((from..to).toSet())
        }
        return Result.failure(IllegalArgumentException("not a page or range: $token"))
    }

    private val SINGLE = Regex("""^(\d+)$""")
    private val RANGE = Regex("""^(\d+)\s*-\s*(\d+)$""")
}
