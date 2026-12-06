package com.niro.chat.data.title

import androidx.room.withTransaction
import com.niro.data.database.ChatDatabase

/**
 * Automatic conversation titles with a compare-and-set rule.
 *
 * The rule that makes automation safe: a generated title may replace *only* the title the automation
 * itself wrote last time (or an empty/null one). A title the user typed is never overwritten, no
 * matter how many turns arrive afterwards. The check runs in SQL, inside a transaction, so two
 * writers cannot both decide "it is still auto" and clobber each other.
 */
private val fencedCode = Regex("```[\\s\\S]*?```")
private val markdownNoise = Regex("[*_`#>]+")
private val whitespaceRun = Regex("\\s+")

/**
 * First meaningful line of the first user message, cut at a word boundary.
 *
 * Deliberately not a model call: a title that costs a request and can fail is worse than a title that
 * is exactly what the user wrote. Returns null for an empty message so the caller writes nothing.
 */
fun deriveAutoTitle(firstUserMessage: String, maxChars: Int = 48): String? {
    if (maxChars <= 0) return null
    // The title is one line, so the first non-blank line decides it. Collapsing the whole message
    // first would glue the subject and the body together ("Fix login It fails on Android").
    val withoutCode = firstUserMessage.replace(fencedCode, "\n")
    val firstLine = withoutCode.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
    val cleaned = firstLine
        .replace(markdownNoise, " ")
        .replace(whitespaceRun, " ")
        .trim()
        .trimEnd('.', ',', ';', ':', '-', ' ')
    if (cleaned.isEmpty()) return null
    if (cleaned.length <= maxChars) return cleaned
    val cut = cleaned.take(maxChars).substringBeforeLast(' ', missingDelimiterValue = "").trim()
    val head = cut.ifEmpty { cleaned.take(maxChars).trim() }
    return "$head..."
}

/** True when the automation owns the current title and may replace it. */
fun shouldApplyAutoTitle(currentTitle: String?, previousAutoTitle: String?): Boolean {
    val current = currentTitle?.trim()
    if (previousAutoTitle.isNullOrBlank()) return current.isNullOrEmpty()
    return current == previousAutoTitle.trim()
}

/** Applies an auto title with a real compare-and-set against the stored row. */
class AutoTitleService(private val database: ChatDatabase) {

    /**
     * @param previousAutoTitle the title this automation wrote last time, or null when there is none.
     * @return true only when this call changed the row.
     */
    suspend fun apply(
        conversationId: String,
        candidate: String,
        previousAutoTitle: String?,
        nowEpochMs: Long,
    ): Boolean {
        val title = candidate.trim().takeIf { it.isNotEmpty() } ?: return false
        val current = database.chatDao().conversation(conversationId)?.title
        // Fast path: an obvious refusal needs no write. The SQL repeats the predicate so this is not
        // the enforcement, only the common case.
        if (!shouldApplyAutoTitle(current, previousAutoTitle)) return false

        return database.withTransaction {
            val sqlite = database.openHelper.writableDatabase
            val sql = if (previousAutoTitle.isNullOrBlank()) {
                "UPDATE conversations SET title = ?, updatedAtEpochMs = ? " +
                    "WHERE id = ? AND (title IS NULL OR TRIM(title) = '')"
            } else {
                "UPDATE conversations SET title = ?, updatedAtEpochMs = ? WHERE id = ? AND title = ?"
            }
            val arguments = if (previousAutoTitle.isNullOrBlank()) {
                arrayOf<Any>(title, nowEpochMs, conversationId)
            } else {
                arrayOf<Any>(title, nowEpochMs, conversationId, previousAutoTitle.trim())
            }
            sqlite.execSQL(sql, arguments)
            sqlite.query("SELECT changes()").use { cursor ->
                cursor.moveToFirst() && cursor.getInt(0) == 1
            }
        }
    }
}
