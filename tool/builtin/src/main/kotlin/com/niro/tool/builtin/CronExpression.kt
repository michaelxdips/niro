package com.niro.tool.builtin

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Five-field cron, parsed once and evaluated against a real time zone.
 *
 * Supported per field: `*`, a number, `a-b`, and any of those with a `/step` suffix (star-over-15,
 * 10-50-over-10), plus comma lists of those forms. There are no month or weekday names and no
 * `@daily` aliases: the tool description says "cron", and a parser that silently accepts a dialect
 * the documentation never mentions is worse than one that reports what it understood.
 *
 * Day-of-month and day-of-week follow the standard rule rather than "both must match": when both are
 * restricted (neither is `*`) a day matches if EITHER does; when one is `*` the other alone decides.
 * Getting this backwards makes `0 9 1 * 1` (first of the month OR Monday) fire once a month quietly.
 *
 * A time that does not exist in the zone (the spring-forward gap) is resolved the way
 * [java.time.ZonedDateTime] resolves it: shifted forward to the first valid minute, never skipped.
 */
class CronExpression private constructor(
    private val minutes: IntArray,
    private val hours: IntArray,
    private val daysOfMonth: IntArray,
    private val months: IntArray,
    private val daysOfWeek: IntArray,
    private val dayOfMonthRestricted: Boolean,
    private val dayOfWeekRestricted: Boolean,
) {

    /**
     * First fire time strictly after [epochMs], or null when nothing matches inside the search
     * horizon (a `31 2 * *` style mistake, or a leap-day-only expression searched for four years).
     */
    fun nextAfter(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val start = Instant.ofEpochMilli(epochMs).atZone(zone)
        var day: LocalDate = start.toLocalDate()
        // A candidate must be later than the minute [epochMs] falls in, so the search starts after it.
        var lowestMinuteOfDay = (start.hour * 60) + start.minute + 1
        repeat(MAX_SEARCH_DAYS) {
            if (matchesDay(day)) {
                for (hour in hours) {
                    for (minute in minutes) {
                        if ((hour * 60) + minute < lowestMinuteOfDay) continue
                        val candidateMs = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
                        if (candidateMs > epochMs) return candidateMs
                    }
                }
            }
            day = day.plusDays(1)
            lowestMinuteOfDay = 0
        }
        return null
    }

    private fun matchesDay(day: LocalDate): Boolean {
        if (months.binarySearch(day.monthValue) < 0) return false
        val dom = daysOfMonth.binarySearch(day.dayOfMonth) >= 0
        // Cron numbers Sunday as 0 and 7; java.time numbers Monday as 1 and Sunday as 7.
        val dow = daysOfWeek.binarySearch(day.dayOfWeek.value % 7) >= 0
        return when {
            dayOfMonthRestricted && dayOfWeekRestricted -> dom || dow
            dayOfMonthRestricted -> dom
            dayOfWeekRestricted -> dow
            else -> true
        }
    }

    /** The text this expression means, normalised to single spaces. */
    fun normalized(): String = buildString {
        append(minutes.joinToString(","))
        append(' ').append(hours.joinToString(","))
        append(' ').append(daysOfMonth.joinToString(","))
        append(' ').append(months.joinToString(","))
        append(' ').append(daysOfWeek.joinToString(","))
    }

    override fun toString(): String = normalized()

    companion object {

        /** Four years of days: covers a leap day and every other combination cron can express. */
        private const val MAX_SEARCH_DAYS: Int = 366 * 4 + 1

        private val MINUTES = 0..59
        private val HOURS = 0..23
        private val DAYS_OF_MONTH = 1..31
        private val MONTHS = 1..12
        private val DAYS_OF_WEEK = 0..7

        fun parse(text: String): Result<CronExpression> = runCatching {
            val fields = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            require(fields.size == 5) {
                "a cron schedule needs 5 fields (minute hour day-of-month month day-of-week), got ${fields.size}"
            }
            val minutes = parseInts(fields[0], MINUTES, "minute")
            val hours = parseInts(fields[1], HOURS, "hour")
            val daysOfMonth = parseInts(fields[2], DAYS_OF_MONTH, "day-of-month")
            // 7 and 0 both mean Sunday; folding 7 to 0 is what keeps the day match above simple.
            val daysOfWeek = parseInts(fields[4], DAYS_OF_WEEK, "day-of-week")
                .map { if (it == 7) 0 else it }
                .distinct()
                .sorted()
                .toIntArray()
            CronExpression(
                minutes = minutes,
                hours = hours,
                daysOfMonth = daysOfMonth,
                months = parseInts(fields[3], MONTHS, "month"),
                daysOfWeek = daysOfWeek,
                dayOfMonthRestricted = fields[2] != "*",
                dayOfWeekRestricted = fields[4] != "*",
            )
        }

        /** Expands one field, or throws with the field name and the raw text in the message. */
        private fun parseInts(text: String, range: IntRange, field: String): IntArray {
            val values = sortedSetOf<Int>()
            for (raw in text.split(',')) {
                val token = raw.trim()
                if (token.isEmpty()) throw invalid(field, text, "empty list entry")
                val stepSplit = token.split('/')
                if (stepSplit.size > 2) throw invalid(field, text, "more than one step")
                val step = if (stepSplit.size == 2) {
                    stepSplit[1].toIntOrNull() ?: throw invalid(field, text, "step is not a number")
                } else {
                    1
                }
                if (step < 1 || step > range.last + 1) {
                    throw invalid(field, text, "step must be between 1 and ${range.last + 1}")
                }
                val bounds = when {
                    stepSplit[0] == "*" -> range
                    '-' in stepSplit[0] -> {
                        val parts = stepSplit[0].split('-')
                        if (parts.size != 2) throw invalid(field, text, "a range has exactly two ends")
                        val start = parts[0].toIntOrNull() ?: throw invalid(field, text, "range start is not a number")
                        val end = parts[1].toIntOrNull() ?: throw invalid(field, text, "range end is not a number")
                        if (start > end) throw invalid(field, text, "range start $start is after its end $end")
                        start..end
                    }
                    else -> {
                        val single = stepSplit[0].toIntOrNull() ?: throw invalid(field, text, "not a number")
                        single..single
                    }
                }
                if (bounds.isEmpty() || bounds.first < range.first || bounds.last > range.last) {
                    throw invalid(field, text, "must be within ${range.first}..${range.last}")
                }
                var value = bounds.first
                while (value <= bounds.last) {
                    values += value
                    value += step
                }
            }
            if (values.isEmpty()) throw invalid(field, text, "matches nothing")
            return values.toIntArray()
        }

        private fun invalid(field: String, value: String, detail: String) =
            IllegalArgumentException("cron $field field \"$value\": $detail")
    }
}
