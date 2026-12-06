package com.niro.chat.data

import com.niro.core.model.Citation
import com.niro.core.model.CitationExtractor

/**
 * Turns the `web_search` tool results of one assistant turn back into sources.
 *
 * The tool renders numbered blocks (`1. title: ...` / `url: ...` / `snippet: ...`) because the model
 * reads that text directly, so the display layer reads the same shape instead of asking the tool for
 * a second, machine-only copy of the same facts.
 *
 * A turn may search more than once. [fromSearchOutputs] therefore aggregates every output, drops a
 * URL that appeared twice, and keeps each hit's own number: the tool continues numbering across
 * calls, so `[3]` in the answer can only mean one hit. If two outputs still collide (a replay, a
 * hand-written fixture), the later source takes the next free marker instead of overwriting the
 * first one. A marker the answer never used is not shown by [citedBy].
 */
object CitationSources {

    private val title = Regex("^\\s*(\\d{1,3})\\. title: (.*)$")
    private val url = Regex("^\\s+url: (\\S+)\\s*$")
    private val snippet = Regex("^\\s+snippet: (.*)$")

    /** Sources of one turn's tool outputs, aggregated across every search and deduplicated by URL. */
    fun fromSearchOutputs(outputs: List<String>): List<Citation> {
        if (outputs.isEmpty()) return emptyList()
        val seenUrls = HashSet<String>()
        val usedIndices = HashSet<Int>()
        val rows = ArrayList<Citation>()
        outputs.forEach { output ->
            for (citation in parse(output)) {
                if (citation.url.isEmpty() || !seenUrls.add(citation.url)) continue
                if (usedIndices.add(citation.index)) {
                    rows += citation
                } else {
                    // A replayed numbering must not overwrite a source the answer may cite.
                    var free = 1
                    while (!usedIndices.add(free)) free++
                    rows += citation.copy(index = free)
                }
            }
        }
        return rows.sortedBy { it.index }
    }

    /** Sources named by one rendered result, numbered as the model saw them. */
    fun parse(output: String): List<Citation> {
        if (output.isEmpty()) return emptyList()
        val rows = ArrayList<Citation>()
        var index = 0
        var titleText: String? = null
        var urlText: String? = null
        var snippetText = ""

        fun flush() {
            val t = titleText
            val u = urlText
            if (t != null && !u.isNullOrEmpty()) {
                rows += Citation(index = index, title = t, url = u, snippet = snippetText)
            }
            titleText = null
            urlText = null
            snippetText = ""
        }

        for (line in output.lineSequence()) {
            val heading = title.find(line)
            if (heading != null) {
                flush()
                index = heading.groupValues[1].toIntOrNull() ?: (index + 1)
                titleText = heading.groupValues[2].trim()
                continue
            }
            val link = url.find(line)
            if (link != null) {
                urlText = link.groupValues[1]
                continue
            }
            val snip = snippet.find(line)
            if (snip != null) snippetText = snip.groupValues[1].trim()
        }
        flush()
        return rows
    }

    /** The citations an answer actually used, in the order it first cited them. */
    fun citedBy(answer: String, outputs: List<String>): List<Citation> =
        CitationExtractor.extract(answer, fromSearchOutputs(outputs))
}
