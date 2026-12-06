package com.niro.chat.data.canvas

enum class CanvasDiffKind { UNCHANGED, ADDED, REMOVED }

/**
 * One aligned line. [oldLine] and [newLine] are 1-based positions in the two versions; an added line
 * has no old position and a removed line has no new one, which is what lets the UI show both gutters
 * without inventing a line number that does not exist.
 */
data class CanvasDiffLine(
    val kind: CanvasDiffKind,
    val oldLine: Int?,
    val newLine: Int?,
    val text: String,
)

data class CanvasDiff(
    val lines: List<CanvasDiffLine>,
    val added: Int,
    val removed: Int,
    /** True when the inputs were too large to align and only a coarse replace was produced. */
    val truncated: Boolean,
) {
    val hasChanges: Boolean get() = added > 0 || removed > 0

    /** "+3 -1" or "too large to align: +1200 -1200", short enough for a header line. */
    val summary: String
        get() = if (truncated) "too large to align: +$added -$removed" else "+$added -$removed"
}

/**
 * Line diff between two canvas versions.
 *
 * Longest-common-subsequence alignment, which is what makes a moved paragraph show as few changed
 * lines instead of one huge replacement. The table is `(n + 1) * (m + 1)` ints, so both sides are
 * capped at [MAX_DIFF_LINES]; beyond that the answer is a labelled coarse diff ([CanvasDiff.truncated])
 * rather than a multi-megabyte allocation or a wrong claim of precision.
 */
fun diffCanvasText(old: String, new: String, maxLines: Int = MAX_DIFF_LINES): CanvasDiff {
    val before = linesOf(old)
    val after = linesOf(new)
    if (before.size > maxLines || after.size > maxLines) return coarse(before, after)

    val width = after.size + 1
    val table = IntArray((before.size + 1) * width)
    fun cell(row: Int, column: Int): Int = table[row * width + column]

    for (row in before.size - 1 downTo 0) {
        for (column in after.size - 1 downTo 0) {
            table[row * width + column] = if (before[row] == after[column]) {
                1 + cell(row + 1, column + 1)
            } else {
                maxOf(cell(row + 1, column), cell(row, column + 1))
            }
        }
    }

    val lines = mutableListOf<CanvasDiffLine>()
    var added = 0
    var removed = 0
    var row = 0
    var column = 0
    while (row < before.size && column < after.size) {
        when {
            before[row] == after[column] -> {
                lines += CanvasDiffLine(CanvasDiffKind.UNCHANGED, row + 1, column + 1, before[row])
                row++
                column++
            }
            cell(row + 1, column) >= cell(row, column + 1) -> {
                lines += CanvasDiffLine(CanvasDiffKind.REMOVED, row + 1, null, before[row])
                removed++
                row++
            }
            else -> {
                lines += CanvasDiffLine(CanvasDiffKind.ADDED, null, column + 1, after[column])
                added++
                column++
            }
        }
    }
    while (row < before.size) {
        lines += CanvasDiffLine(CanvasDiffKind.REMOVED, row + 1, null, before[row])
        removed++
        row++
    }
    while (column < after.size) {
        lines += CanvasDiffLine(CanvasDiffKind.ADDED, null, column + 1, after[column])
        added++
        column++
    }
    return CanvasDiff(lines = lines, added = added, removed = removed, truncated = false)
}

/** Alignment cap for both sides; 800 lines is 640k table cells. */
const val MAX_DIFF_LINES: Int = 800

private fun linesOf(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split('\n')

private fun coarse(before: List<String>, after: List<String>): CanvasDiff {
    val lines = buildList {
        before.forEachIndexed { index, line ->
            add(CanvasDiffLine(CanvasDiffKind.REMOVED, index + 1, null, line))
        }
        after.forEachIndexed { index, line ->
            add(CanvasDiffLine(CanvasDiffKind.ADDED, null, index + 1, line))
        }
    }
    return CanvasDiff(lines = lines, added = after.size, removed = before.size, truncated = true)
}
