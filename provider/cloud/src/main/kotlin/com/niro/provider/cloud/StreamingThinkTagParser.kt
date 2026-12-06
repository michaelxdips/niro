package com.niro.provider.cloud

/**
 * Splits a streamed reply into visible text and reasoning when the model emits its own thinking
 * tags. Open-weight models served through custom gateways often write `&lt;think&gt;...&lt;/think&gt;`
 * inside `content` instead of using a dedicated reasoning channel.
 *
 * The parser is a filter, never a requirement: when no tag appears, the concatenation of [accept]
 * and [finish] output is byte-for-byte the input, so native reasoning streams and plain answers are
 * untouched. Tags may be split across deltas, including a lone `<` at a chunk boundary, so the last
 * few characters that could still become a tag are held back until the next delta decides.
 */
class StreamingThinkTagParser(
    private val tags: Map<String, String> = DEFAULT_TAGS,
) {

    /** What one delta produced. Either side may be empty. */
    data class Emitted(val text: String = "", val reasoning: String = "") {
        val isEmpty: Boolean get() = text.isEmpty() && reasoning.isEmpty()
    }

    private val openings: List<String> = tags.keys.sortedByDescending { it.length }
    private val buffer = StringBuilder()
    private var closingTag: String? = null

    /** Accepts one content delta and returns the parts that are decidable now. */
    fun accept(delta: String): Emitted {
        if (delta.isEmpty()) return Emitted()
        buffer.append(delta)
        return drain(final = false)
    }

    /** Ends the stream, flushing any held characters and any unterminated thinking block. */
    fun finish(): Emitted {
        val tail = drain(final = true)
        buffer.clear()
        closingTag = null
        return tail
    }

    /** True while the reply has opened a thinking tag and not closed it. */
    val inReasoning: Boolean get() = closingTag != null

    private fun drain(final: Boolean): Emitted {
        val visible = StringBuilder()
        val reasoning = StringBuilder()
        while (true) {
            val close = closingTag
            if (close != null) {
                val at = buffer.indexOf(close)
                if (at >= 0) {
                    reasoning.append(buffer, 0, at)
                    buffer.delete(0, at + close.length)
                    closingTag = null
                    continue
                }
                if (final) {
                    reasoning.append(buffer)
                    buffer.clear()
                    closingTag = null
                } else {
                    // Hold only what could still complete the closing tag.
                    val keep = prefixSuffix(buffer, close)
                    reasoning.append(buffer, 0, buffer.length - keep)
                    buffer.delete(0, buffer.length - keep)
                }
                break
            }
            val open = earliestOpening()
            if (open != null) {
                visible.append(buffer, 0, open.index)
                buffer.delete(0, open.index + open.tag.length)
                closingTag = open.close
                continue
            }
            if (final) {
                visible.append(buffer)
                buffer.clear()
            } else {
                val keep = openings.maxOf { prefixSuffix(buffer, it) }
                visible.append(buffer, 0, buffer.length - keep)
                buffer.delete(0, buffer.length - keep)
            }
            break
        }
        return Emitted(text = visible.toString(), reasoning = reasoning.toString())
    }

    private class Opening(val index: Int, val tag: String, val close: String)

    private fun earliestOpening(): Opening? {
        var best: Opening? = null
        for (tag in openings) {
            val at = buffer.indexOf(tag)
            if (at < 0) continue
            val candidate = Opening(at, tag, tags.getValue(tag))
            val current = best
            // Same start: the longer tag is the real one (`<thinking>` vs `<think>`).
            if (current == null || at < current.index || (at == current.index && tag.length > current.tag.length)) {
                best = candidate
            }
        }
        return best
    }

    /**
     * Length of the longest suffix of [text] that is a proper prefix of [tag], i.e. the characters
     * that might still grow into a tag. A full match is never held: it was handled above.
     */
    private fun prefixSuffix(text: CharSequence, tag: String): Int {
        val max = minOf(tag.length - 1, text.length)
        for (candidate in max downTo 1) {
            if (startsWithAt(text, text.length - candidate, tag, candidate)) return candidate
        }
        return 0
    }

    private fun startsWithAt(text: CharSequence, start: Int, tag: String, length: Int): Boolean {
        if (start < 0 || start + length > text.length) return false
        for (offset in 0 until length) {
            if (text[start + offset] != tag[offset]) return false
        }
        return true
    }

    companion object {
        /** The tag spellings open-weight families actually emit. */
        val DEFAULT_TAGS: Map<String, String> = linkedMapOf(
            "<thinking>" to "</thinking>",
            "<think>" to "</think>",
            "<thought>" to "</thought>",
        )
    }
}
