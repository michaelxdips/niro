package com.niro.core.model

import kotlinx.serialization.Serializable

/**
 * One source the model cited, keyed by the `n` of its `[n]` marker in the answer.
 *
 * [index] is the marker number, not a position: the transcript keeps the model's own numbering so a
 * citation chip in the text and its row in the sources sheet cannot drift apart.
 */
@Serializable
data class Citation(
    val index: Int,
    val title: String,
    val url: String,
    val snippet: String = "",
)

/**
 * Turns the `[n]` markers in an answer into the sources that answer actually cited.
 *
 * Pure Kotlin: no Android, no IO, no clock. Ordered by first appearance in the answer, deduped by
 * index, and a marker with no matching source is dropped rather than rendered as a dead link. A
 * source the answer never mentions is not a citation, so it is dropped too.
 */
object CitationExtractor {

    private val marker = Regex("\\[(\\d{1,3})]")

    fun extract(answer: String, sources: List<Citation>): List<Citation> {
        if (answer.isEmpty() || sources.isEmpty()) return emptyList()
        val byIndex = sources.associateBy { it.index }
        val cited = LinkedHashSet<Int>()
        marker.findAll(answer).forEach { match ->
            val index = match.groupValues[1].toIntOrNull() ?: return@forEach
            if (byIndex.containsKey(index)) cited += index
        }
        return cited.mapNotNull(byIndex::get)
    }
}
