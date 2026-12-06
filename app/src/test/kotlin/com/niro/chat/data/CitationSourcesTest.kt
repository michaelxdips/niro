package com.niro.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CitationSourcesTest {

    private val rendered = """
        2 results for "kotlin coroutines"
        1. title: Coroutines guide
           url: https://example.org/coroutines
           snippet: Structured concurrency explained.
        2. title: Cancellation
           url: https://example.org/cancel
           snippet: Cancelling a scope.
    """.trimIndent()

    @Test
    fun `parses the rendered blocks into numbered sources`() {
        val rows = CitationSources.parse(rendered)
        assertEquals(listOf(1, 2), rows.map { it.index })
        assertEquals("Coroutines guide", rows[0].title)
        assertEquals("https://example.org/coroutines", rows[0].url)
        assertEquals("Structured concurrency explained.", rows[0].snippet)
        assertEquals("https://example.org/cancel", rows[1].url)
    }

    @Test
    fun `a result with no url is dropped rather than offered as a dead link`() {
        val broken = """
            1 result for "x"
            1. title: No link here
               snippet: nothing
        """.trimIndent()
        assertTrue(CitationSources.parse(broken).isEmpty())
    }

    @Test
    fun `no results line yields nothing`() {
        assertTrue(CitationSources.parse("no results for \"zzz\"").isEmpty())
        assertTrue(CitationSources.fromSearchOutputs(emptyList()).isEmpty())
    }

    @Test
    fun `two searches in one turn aggregate and keep their own numbers`() {
        val second = """
            2 results for "structured concurrency"
            3. title: Structured concurrency
               url: https://example.org/structured
               snippet: Scopes and jobs.
            4. title: CoroutineScope
               url: https://example.org/scope
               snippet: The scope type.
        """.trimIndent()

        val rows = CitationSources.fromSearchOutputs(listOf(rendered, second))

        assertEquals(listOf(1, 2, 3, 4), rows.map { it.index })
        assertEquals(
            listOf(
                "https://example.org/coroutines",
                "https://example.org/cancel",
                "https://example.org/structured",
                "https://example.org/scope",
            ),
            rows.map { it.url },
        )
    }

    @Test
    fun `the same source returned by two searches is shown once`() {
        val repeated = """
            1 result for "kotlin coroutines again"
            3. title: Coroutines guide
               url: https://example.org/coroutines
               snippet: Duplicate hit.
        """.trimIndent()

        val rows = CitationSources.fromSearchOutputs(listOf(rendered, repeated))

        assertEquals(2, rows.size)
        assertEquals("Coroutines guide", rows.single { it.url == "https://example.org/coroutines" }.title)
    }

    @Test
    fun `a replayed number takes the next free marker instead of replacing a source`() {
        val replay = """
            1 result for "replayed"
            1. title: Another first result
               url: https://example.org/other
               snippet: Same marker, different source.
        """.trimIndent()

        val rows = CitationSources.fromSearchOutputs(listOf(rendered, replay))

        assertEquals(listOf(1, 2, 3), rows.map { it.index })
        assertEquals("https://example.org/other", rows.last().url)
    }

    @Test
    fun `an answer citing the second search resolves to that search's source`() {
        val second = """
            2 results for "structured concurrency"
            3. title: Structured concurrency
               url: https://example.org/structured
               snippet: Scopes and jobs.
            4. title: CoroutineScope
               url: https://example.org/scope
               snippet: The scope type.
        """.trimIndent()

        val cited = CitationSources.citedBy("See [4] and [1].", listOf(rendered, second))

        assertEquals(listOf(4, 1), cited.map { it.index })
        assertEquals("https://example.org/scope", cited[0].url)
        assertEquals("https://example.org/coroutines", cited[1].url)
    }

    @Test
    fun `only the sources the answer cited survive, in citation order`() {
        val answer = "Kotlin uses structured concurrency [2], see also [2] and [9]."
        val cited = CitationSources.citedBy(answer, listOf(rendered))
        assertEquals(1, cited.size)
        assertEquals("https://example.org/cancel", cited.single().url)
    }

    @Test
    fun `an answer with no markers cites nothing`() {
        assertTrue(CitationSources.citedBy("no markers at all", listOf(rendered)).isEmpty())
    }
}
