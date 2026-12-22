package com.lagradost.quicknovel.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchUnicodeOffsetsTest {

    @Test
    fun matchAfterSharpSKeepsItsExactOffset() {
        assertEquals(listOf(1..4), findMatches("ßword", SearchQuery("word")))
    }

    @Test
    fun matchAfterDottedCapitalIKeepsItsExactOffset() {
        assertEquals(listOf(1..4), findMatches("İword", SearchQuery("word")))
    }

    @Test
    fun matchAfterLigatureKeepsItsExactOffset() {
        assertEquals(listOf(1..4), findMatches("ﬁword", SearchQuery("word")))
    }

    @Test
    fun glyphRunBeforeAMatchDoesNotShiftItsOffset() {
        assertEquals(listOf(4..7), findMatches("ßİﬁ word ﬁİß", SearchQuery("word")))
    }

    @Test
    fun repeatedDottedCapitalsDoNotLengthenTheText() {
        assertEquals(listOf(3..5), findMatches("İİİabc", SearchQuery("abc")))
    }

    @Test
    fun sharpSIsFoundAtItsOwnOffset() {
        assertEquals(listOf(1..1), findMatches("aß", SearchQuery("ß")))
    }

    @Test
    fun sharpSInsideAWordIsFoundAtItsOwnOffset() {
        assertEquals(listOf(4..4), findMatches("straße", SearchQuery("ß")))
    }

    @Test
    fun ligatureIsFoundAtItsOwnOffset() {
        assertEquals(listOf(1..1), findMatches("xﬁy", SearchQuery("ﬁ")))
    }

    @Test
    fun dottedCapitalIIsFoundAtItsOwnOffset() {
        assertEquals(listOf(1..1), findMatches("aİb", SearchQuery("İ")))
    }

    @Test
    fun caseInsensitiveMatchAfterDottedCapitalIKeepsItsExactOffset() {
        assertEquals(listOf(1..4), findMatches("İWORD", SearchQuery("word")))
    }
}
