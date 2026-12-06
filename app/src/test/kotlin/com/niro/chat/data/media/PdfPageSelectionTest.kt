package com.niro.chat.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page grammar is the only thing between "pages 2-4" and "the wrong four pages". */
class PdfPageSelectionTest {

    private fun failure(spec: String, pageCount: Int = 10): String {
        val result = PdfPageSelection.parse(spec, pageCount)
        assertTrue("expected a rejection for '$spec'", result.isFailure)
        return result.exceptionOrNull()!!.message.orEmpty()
    }

    @Test
    fun `single pages, ranges and mixed lists resolve to sorted distinct pages`() {
        assertEquals(listOf(7), PdfPageSelection.parse("7", 10).getOrThrow())
        assertEquals(listOf(2, 3, 4), PdfPageSelection.parse("2-4", 10).getOrThrow())
        assertEquals(listOf(1, 2, 3, 7, 9, 10), PdfPageSelection.parse("1-3, 7,9-10", 10).getOrThrow())
        assertEquals(listOf(3, 5), PdfPageSelection.parse("5,3,5", 10).getOrThrow())
    }

    @Test
    fun `whitespace around a dash is accepted`() {
        assertEquals(listOf(4, 5, 6), PdfPageSelection.parse(" 4 - 6 ", 10).getOrThrow())
    }

    @Test
    fun `out of range, backwards and zero pages are refused by name`() {
        assertTrue(failure("11").contains("outside 1..10"))
        assertTrue(failure("9-11").contains("page 11 is outside"))
        assertTrue(failure("5-3").contains("backwards"))
        assertTrue(failure("0").contains("outside 1..10"))
        assertTrue(failure("0-2").contains("start at 1"))
    }

    @Test
    fun `empty tokens and non numeric tokens are refused instead of skipped`() {
        assertTrue(failure("").contains("at least one page"))
        assertTrue(failure("   ").contains("at least one page"))
        assertTrue(failure("1,,2").contains("empty page number"))
        assertTrue(failure("1,").contains("empty page number"))
        assertTrue(failure("all").contains("not a page or range"))
        assertTrue(failure("2-4-6").contains("not a page or range"))
    }

    @Test
    fun `a document with no pages cannot be parsed`() {
        assertTrue(failure("1", pageCount = 0).contains("no pages"))
    }

    @Test
    fun `more than the page ceiling is refused with the actual count`() {
        val message = failure("1-21", pageCount = 30)

        assertTrue(message.contains("at most ${PdfPageSelection.MAX_PAGES}"))
        assertTrue(message.contains("21 were chosen"))
    }

    @Test
    fun `format round-trips the selection into the same grammar`() {
        assertEquals("1-3,7,9-10", PdfPageSelection.format(listOf(3, 2, 1, 7, 9, 10, 1)))
        assertEquals("5", PdfPageSelection.format(listOf(5)))
        assertEquals("", PdfPageSelection.format(emptyList()))
        assertEquals(listOf(1, 2, 3, 7, 9, 10), PdfPageSelection.parse("1-3,7,9-10", 10).getOrThrow())
    }

    @Test
    fun `the default spec is the first page`() {
        assertEquals("1", PdfPageSelection.defaultSpec(12))
        assertEquals("", PdfPageSelection.defaultSpec(0))
    }
}
