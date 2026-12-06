package com.niro.tool.builtin

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun utc(text: String): Long = Instant.parse(text).toEpochMilli()

private fun cron(text: String): CronExpression = CronExpression.parse(text).getOrThrow()

class CronExpressionTest {

    @Test
    fun `a step schedule fires on the next matching quarter hour`() {
        val expression = cron("*/15 * * * *")
        assertEquals(utc("2026-01-01T00:15:00Z"), expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-01T00:15:00Z"), expression.nextAfter(utc("2026-01-01T00:14:59Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `the next fire time is strictly after the reference time`() {
        val expression = cron("30 9 * * *")
        val exactlyOnTime = utc("2026-01-01T09:30:00Z")
        assertEquals(utc("2026-01-02T09:30:00Z"), expression.nextAfter(exactlyOnTime, ZoneId.of("UTC")))
    }

    @Test
    fun `a daily schedule rolls to tomorrow once its time has passed`() {
        val expression = cron("30 9 * * *")
        assertEquals(utc("2026-01-01T09:30:00Z"), expression.nextAfter(utc("2026-01-01T08:00:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-02T09:30:00Z"), expression.nextAfter(utc("2026-01-01T10:00:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `a range with a step expands to the values inside it`() {
        val expression = cron("10-20/5 * * * *")
        assertEquals("10,15,20", expression.normalized().substringBefore(' '))
        assertEquals(utc("2026-01-01T00:10:00Z"), expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-01T00:15:00Z"), expression.nextAfter(utc("2026-01-01T00:11:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-01T01:10:00Z"), expression.nextAfter(utc("2026-01-01T00:21:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `a list of values fires at each of them`() {
        val expression = cron("0 6,18 * * *")
        assertEquals(utc("2026-01-01T18:00:00Z"), expression.nextAfter(utc("2026-01-01T12:00:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-02T06:00:00Z"), expression.nextAfter(utc("2026-01-01T18:30:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `day of month and day of week are ORed when both are restricted`() {
        val expression = cron("0 9 1 * 1")
        // Jan 1 2026 is a Thursday and also the first of the month.
        assertEquals(utc("2026-01-01T09:00:00Z"), expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")))
        // From Jan 2 the next match is Monday Jan 5, not Feb 1.
        assertEquals(utc("2026-01-05T09:00:00Z"), expression.nextAfter(utc("2026-01-02T00:00:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `a weekday only schedule ignores the day of month`() {
        val expression = cron("0 9 * * 1")
        assertEquals(utc("2026-01-05T09:00:00Z"), expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")))
        assertEquals(utc("2026-01-12T09:00:00Z"), expression.nextAfter(utc("2026-01-05T09:00:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `both 0 and 7 mean Sunday`() {
        // Jan 4 2026 is a Sunday.
        for (day in listOf("0", "7")) {
            val expression = cron("0 9 * * $day")
            assertEquals(
                "day-of-week $day",
                utc("2026-01-04T09:00:00Z"),
                expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")),
            )
        }
    }

    @Test
    fun `a leap day schedule waits for the next leap year`() {
        assertEquals(
            utc("2028-02-29T00:00:00Z"),
            cron("0 0 29 2 *").nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")),
        )
    }

    @Test
    fun `an expression that can never match returns null instead of hanging`() {
        assertNull(cron("0 0 31 2 *").nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")))
    }

    @Test
    fun `the same expression fires at the wall clock of its zone`() {
        val expression = cron("0 7 * * *")
        assertEquals(
            "UTC fires at 07:00 UTC",
            utc("2026-01-01T07:00:00Z"),
            expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("UTC")),
        )
        assertEquals(
            "Jakarta fires at 07:00 WIB, which is 00:00 UTC",
            utc("2026-01-02T00:00:00Z"),
            expression.nextAfter(utc("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Jakarta")),
        )
    }

    @Test
    fun `every malformed schedule is refused with a message about its field`() {
        val cases = mapOf(
            "0 9 * *" to "5 fields",
            "0 0 9 * * *" to "5 fields",
            "" to "5 fields",
            "60 * * * *" to "minute",
            "* 24 * * *" to "hour",
            "* * 0 * *" to "day-of-month",
            "* * 32 * *" to "day-of-month",
            "* * * 13 *" to "month",
            "* * * * 8" to "day-of-week",
            "*/0 * * * *" to "step",
            "5-1 * * * *" to "after its end",
            "1-2-3 * * * *" to "range",
            "abc * * * *" to "not a number",
            "1,,2 * * * *" to "empty list entry",
            "1/2/3 * * * *" to "more than one step",
        )
        for ((input, expectedFragment) in cases) {
            val failure = CronExpression.parse(input).exceptionOrNull()
            assertNotNull("expected \"$input\" to be refused", failure)
            assertTrue(
                "\"$input\" reported \"${failure?.message}\" which does not mention $expectedFragment",
                failure?.message.orEmpty().contains(expectedFragment, ignoreCase = true),
            )
        }
    }
}
