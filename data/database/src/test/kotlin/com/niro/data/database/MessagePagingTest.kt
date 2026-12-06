package com.niro.data.database

import java.sql.Connection
import kotlin.system.measureNanoTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Keyset paging over a 10 000-row conversation (MEGA_PLAN §9 N3), on a real SQLite engine running the
 * exact statements the DAO ships ([ChatSql]).
 *
 * The three properties the transcript depends on are asserted, not assumed: the first page is one
 * page and ends at the newest row, walking backwards yields no duplicate and no gap, and a second
 * conversation interleaved in the same table never leaks into a page or shifts a cursor.
 */
class MessagePagingTest {

    private lateinit var connection: Connection

    /** Rows in the paged conversation. */
    private val total = 10_000

    private fun page(
        sql: String,
        vararg values: Pair<String, Any?>,
    ): List<Row> = SqliteTestSupport.query(connection, sql, *values) { row ->
        Row(
            id = row.getString("id"),
            seq = row.getLong("seq"),
            conversationId = row.getString("conversationId"),
        )
    }

    private fun newestPage(): List<Row> = page(
        ChatSql.MESSAGES_NEWEST_PAGE,
        "conversationId" to "c1",
        "limit" to MessagePaging.PAGE_SIZE,
    )

    private fun pageBefore(cursor: Long): List<Row> = page(
        ChatSql.MESSAGES_PAGE_BEFORE,
        "conversationId" to "c1",
        "beforeRowId" to cursor,
        "limit" to MessagePaging.PAGE_SIZE,
    )

    private fun existsBefore(cursor: Long): Boolean {
        val value = SqliteTestSupport.scalar(
            connection,
            ChatSql.MESSAGES_EXIST_BEFORE,
            "conversationId" to "c1",
            "beforeRowId" to cursor,
        ) as Number
        return value.toInt() != 0
    }

    private data class Row(val id: String, val seq: Long, val conversationId: String)

    @Before
    fun setUp() {
        connection = SqliteTestSupport.openV5()
        SqliteTestSupport.seedConversation(connection, conversationId = "c1")
        SqliteTestSupport.seedConversation(connection, conversationId = "c2")
        repeat(total) { index ->
            SqliteTestSupport.seedMessage(
                connection,
                id = "m-$index",
                role = if (index % 2 == 0) "USER" else "ASSISTANT",
                content = "message $index",
                createdAtEpochMs = index.toLong(),
                finalizedAtEpochMs = index.toLong(),
            )
            // Interleaved rows in another conversation: rowids (and therefore cursors) are not dense
            // per conversation, which is what a naive OFFSET/LIMIT paging gets wrong.
            if (index % 7 == 0) {
                SqliteTestSupport.seedMessage(
                    connection,
                    id = "other-$index",
                    conversationId = "c2",
                    role = "USER",
                    content = "elsewhere $index",
                    createdAtEpochMs = index.toLong(),
                )
            }
        }
    }

    @After
    fun tearDown() {
        connection.close()
    }

    @Test
    fun `the first page is one full page and ends at the newest row`() {
        val first = newestPage()

        assertEquals(MessagePaging.PAGE_SIZE, first.size)
        assertEquals("m-${total - 1}", first.first().id)
        assertEquals(MessagePaging.PAGE_SIZE, first.map { it.id }.toSet().size)
        assertTrue("the newest page must only contain its own conversation", first.all { it.conversationId == "c1" })
        assertEquals("newest first", first.map { it.seq }.sortedDescending(), first.map { it.seq })
    }

    @Test
    fun `ten pages backwards contain no duplicate and no gap`() {
        val first = newestPage()
        val walked = mutableListOf<Row>()
        walked += first

        repeat(9) {
            val previous = walked.last()
            val next = pageBefore(previous.seq)
            assertEquals("every page but the oldest is full", MessagePaging.PAGE_SIZE, next.size)
            walked += next
        }

        assertEquals(500, walked.size)
        assertEquals("no row may be returned twice", 500, walked.map { it.id }.toSet().size)

        // Newest first, so reversing gives ascending cursor order: it must be exactly the newest 500
        // rows of the conversation, back to back.
        val oldestFirst = walked.reversed().map { it.id }
        val expected = (total - 500 until total).map { "m-$it" }
        assertEquals("no row may be skipped across a page boundary", expected, oldestFirst)
    }

    @Test
    fun `the newest page contains the newest row even after another conversation wrote last`() {
        SqliteTestSupport.seedMessage(
            connection,
            id = "c2-last",
            conversationId = "c2",
            role = "USER",
            content = "written after every c1 row",
        )

        val first = newestPage()

        assertEquals("m-${total - 1}", first.first().id)
        assertFalse(first.any { it.id == "c2-last" })
    }

    @Test
    fun `the window is twelve pages and history below it still exists`() {
        assertEquals(600, MessagePaging.WINDOW)
        assertEquals(12, MessagePaging.WINDOW_PAGES)

        var cursor = newestPage().last().seq
        var loaded = MessagePaging.PAGE_SIZE
        repeat(MessagePaging.WINDOW_PAGES - 1) {
            val page = pageBefore(cursor)
            assertEquals(MessagePaging.PAGE_SIZE, page.size)
            cursor = page.last().seq
            loaded += page.size
        }

        assertEquals(MessagePaging.WINDOW, loaded)
        assertTrue("the window is a client cap, not the end of history", existsBefore(cursor))
        assertTrue("thousands of rows sit below the window", existsBefore(MessagePaging.PAGE_SIZE.toLong() + 1))
        assertFalse("nothing sits below the very first row", existsBefore(1))
    }

    @Test
    fun `paging is not disturbed by a row written between two page reads`() {
        val first = newestPage()
        val second = pageBefore(first.last().seq)

        SqliteTestSupport.seedMessage(
            connection,
            id = "m-late",
            role = "USER",
            content = "written mid-scroll",
            createdAtEpochMs = total.toLong(),
        )

        val third = pageBefore(second.last().seq)

        val alreadyShown = first.map { it.id }.toSet()
        assertFalse("a new row must never appear on an older page", third.any { it.id in alreadyShown })
        assertEquals(MessagePaging.PAGE_SIZE, third.size)
        assertEquals("m-${total - 1 - 2 * MessagePaging.PAGE_SIZE}", third.first().id)
        assertEquals("m-${total - 1 - 3 * MessagePaging.PAGE_SIZE + 1}", third.last().id)
        assertEquals("the late row is newer than every loaded page", "m-late", newestPage().first().id)
    }

    @Test
    fun `the page queries seek the keyset index instead of sorting`() {
        listOf(ChatSql.MESSAGES_NEWEST_PAGE, ChatSql.MESSAGES_PAGE_BEFORE, ChatSql.MESSAGES_FROM_ROW).forEach { sql ->
            val plan = SqliteTestSupport.query(
                connection,
                "EXPLAIN QUERY PLAN $sql",
                "conversationId" to "c1",
                "beforeRowId" to 1_000L,
                "fromRowId" to 1_000L,
                "limit" to MessagePaging.PAGE_SIZE,
            ) { it.getString("detail") }

            assertTrue("$sql must seek the keyset index, plan was $plan", plan.any { "index_messages_conversationId_seq" in it })
            assertFalse("$sql must not sort the page in memory, plan was $plan", plan.any { "TEMP B-TREE" in it })
        }
    }

    @Test
    fun `the first page loads well inside the slice budget`() {
        // Warm the statement cache and the JIT first: the budget is about the query, not class loading.
        repeat(20) { newestPage() }

        var best = Long.MAX_VALUE
        repeat(20) { best = minOf(best, measureNanoTime { newestPage() }) }
        val bestMillis = best / 1_000_000.0

        assertTrue(
            "the first page took $bestMillis ms on 10 000 rows, budget is 100 ms",
            bestMillis < 100.0,
        )
    }
}
