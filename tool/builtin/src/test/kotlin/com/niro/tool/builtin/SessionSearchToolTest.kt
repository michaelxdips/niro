package com.niro.tool.builtin

import com.niro.core.contracts.SessionHit
import com.niro.core.contracts.SessionSearchMode
import com.niro.core.contracts.SessionSearchPort
import com.niro.core.contracts.SessionSearchQuery
import com.niro.core.contracts.SessionSearchResult
import com.niro.core.contracts.ToolResult
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSearchToolTest {

    private class RecordingPort(
        private val hits: List<SessionHit> = emptyList(),
    ) : SessionSearchPort {
        var last: SessionSearchQuery? = null
        override suspend fun search(query: SessionSearchQuery): SessionSearchResult {
            last = query
            return SessionSearchResult(query.mode, hits, truncated = false)
        }
    }

    @Test
    fun `keyword search formats hits with conversation and snippet`() = runBlocking {
        val port = RecordingPort(
            listOf(SessionHit("c1", "m1", "user", "cari PDF ringkasan", 1_000L)),
        )

        val result = SessionSearchTool(port).execute("""{"mode":"keyword","text":"pdf ringkasan"}""")

        assertEquals(SessionSearchMode.KEYWORD, port.last?.mode)
        assertEquals("pdf ringkasan", port.last?.text)
        val content = (result as ToolResult.Success).content
        assertTrue(content.contains("1 hit(s) for keyword"))
        assertTrue(content.contains("conversation=c1"))
        assertTrue(content.contains("cari PDF ringkasan"))
    }

    @Test
    fun `tool name search passes the tool filter through`() = runBlocking {
        val port = RecordingPort()

        SessionSearchTool(port).execute("""{"mode":"tool_name","tool":"file_read"}""")

        assertEquals(SessionSearchMode.TOOL_NAME, port.last?.mode)
        assertEquals("file_read", port.last?.toolName)
    }

    @Test
    fun `role search normalises the role`() = runBlocking {
        val port = RecordingPort()

        SessionSearchTool(port).execute("""{"mode":"role","role":"USER"}""")

        assertEquals("user", port.last?.role)
    }

    @Test
    fun `date range expands a bare end date to the end of that day`() = runBlocking {
        val port = RecordingPort()
        val start = LocalDate.parse("2026-11-01")
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val end = LocalDate.parse("2026-11-02")
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1

        SessionSearchTool(port).execute("""{"mode":"date_range","from":"2026-11-01","to":"2026-11-01"}""")

        assertEquals(start, port.last?.fromEpochMs)
        assertEquals(end, port.last?.toEpochMs)
    }

    @Test
    fun `limit is clamped to the documented maximum`() = runBlocking {
        val port = RecordingPort()

        SessionSearchTool(port).execute("""{"mode":"keyword","text":"a","limit":5000}""")

        assertEquals(100, port.last?.limit)
    }

    @Test
    fun `keyword search without text is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"keyword"}""")

        assertTrue((result as ToolResult.Failure).message.contains("requires text"))
    }

    @Test
    fun `tool name search without a tool is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"tool_name"}""")

        assertTrue((result as ToolResult.Failure).message.contains("requires tool"))
    }

    @Test
    fun `role search with an unknown role is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"role","role":"admin"}""")

        assertTrue((result as ToolResult.Failure).message.contains("role"))
    }

    @Test
    fun `date range without bounds is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"date_range"}""")

        assertTrue((result as ToolResult.Failure).message.contains("from and/or to"))
    }

    @Test
    fun `a reversed range is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort())
            .execute("""{"mode":"date_range","from":"2026-11-02","to":"2026-11-01"}""")

        assertTrue((result as ToolResult.Failure).message.contains("from is after to"))
    }

    @Test
    fun `an unknown mode is refused`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"semantic"}""")

        assertTrue((result as ToolResult.Failure).message.contains("mode must be"))
    }

    @Test
    fun `a host without history search is refused, not answered with no matches`() = runBlocking {
        val result = SessionSearchTool(null).execute("""{"mode":"keyword","text":"a"}""")

        assertTrue((result as ToolResult.Failure).message.contains("unavailable"))
    }

    @Test
    fun `no matches is reported as text, not as an error`() = runBlocking {
        val result = SessionSearchTool(RecordingPort()).execute("""{"mode":"keyword","text":"nothing"}""")

        assertTrue((result as ToolResult.Success).content.contains("no matches"))
    }
}
