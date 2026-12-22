package com.lagradost.quicknovel.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryNormalizationTest {

    @Test
    fun normalizedQueryIsTheRawQueryWithoutSurroundingWhitespace() {
        assertEquals("needle", SearchQuery("  needle  ").normalized)
    }

    @Test
    fun rawQueryKeepsItsPadding() {
        assertEquals("  needle  ", SearchQuery("  needle  ").raw)
    }

    @Test
    fun paddedQueryIsNotEmpty() {
        assertFalse(SearchQuery("\t needle \n").isEmpty)
    }

    @Test
    fun innerSpacesAreKeptInTheNormalizedQuery() {
        assertEquals("two words", SearchQuery(" two words ").normalized)
    }

    @Test
    fun emptyQueryIsEmptyAndNormalizesToNothing() {
        val query = SearchQuery("")

        assertEquals("", query.normalized)
        assertTrue(query.isEmpty)
    }

    @Test
    fun queryOfSpacesTabsAndNewlinesIsEmpty() {
        val query = SearchQuery(" \t\n ")

        assertEquals("", query.normalized)
        assertTrue(query.isEmpty)
    }

    @Test
    fun singleSpaceQueryIsEmpty() {
        assertTrue(SearchQuery(" ").isEmpty)
    }
}
