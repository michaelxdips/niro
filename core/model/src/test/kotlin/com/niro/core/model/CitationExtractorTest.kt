package com.niro.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CitationExtractorTest {

    private val one = Citation(1, "First", "https://one.test", "one snippet")
    private val two = Citation(2, "Second", "https://two.test", "two snippet")
    private val three = Citation(3, "Third", "https://three.test", "three snippet")

    @Test
    fun `orders citations by first appearance in the answer`() {
        val cited = CitationExtractor.extract("Uses [2] before [1], then [3].", listOf(one, two, three))
        assertEquals(listOf(2, 1, 3), cited.map { it.index })
    }

    @Test
    fun `dedupes a repeated marker and keeps the first position`() {
        val cited = CitationExtractor.extract("[2] and [1] and [2] again [1]", listOf(one, two, three))
        assertEquals(listOf(2, 1), cited.map { it.index })
    }

    @Test
    fun `drops a marker that has no matching source`() {
        val cited = CitationExtractor.extract("Grounded [1] and invented [9]", listOf(one, two))
        assertEquals(listOf(one), cited)
    }

    @Test
    fun `drops sources the answer never cited`() {
        val cited = CitationExtractor.extract("Only [3].", listOf(one, two, three))
        assertEquals(listOf(three), cited)
    }

    @Test
    fun `preserves title url and snippet of the cited source`() {
        val cited = CitationExtractor.extract("see [2]", listOf(one, two))
        assertEquals("Second", cited.single().title)
        assertEquals("https://two.test", cited.single().url)
        assertEquals("two snippet", cited.single().snippet)
    }

    @Test
    fun `returns nothing without markers or without sources`() {
        assertEquals(emptyList<Citation>(), CitationExtractor.extract("no markers here", listOf(one)))
        assertEquals(emptyList<Citation>(), CitationExtractor.extract("[1]", emptyList()))
    }
}
