package com.lagradost.quicknovel.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFindMatchesTest {

    @Test
    fun emptyQueryYieldsNoMatches() {
        assertEquals(emptyList<IntRange>(), findMatches("anything here", SearchQuery("")))
    }

    @Test
    fun whitespaceOnlyQueryYieldsNoMatches() {
        assertEquals(emptyList<IntRange>(), findMatches("anything here", SearchQuery("   ")))
    }

    @Test
    fun paddedQueryMatchesTheTrimmedRange() {
        assertEquals(listOf(5..10), findMatches("find needle", SearchQuery("  needle  ")))
    }

    @Test
    fun queryLongerThanTheTextYieldsNoMatches() {
        assertEquals(emptyList<IntRange>(), findMatches("abc", SearchQuery("abcd")))
    }

    @Test
    fun queryEqualToTheWholeTextMatchesAtZero() {
        assertEquals(listOf(0..2), findMatches("abc", SearchQuery("ABC")))
    }

    @Test
    fun queryAbsentFromTheTextYieldsNoMatches() {
        assertEquals(emptyList<IntRange>(), findMatches("nothing to see", SearchQuery("absent")))
    }

    @Test
    fun matchAtOffsetZeroIsReported() {
        assertEquals(listOf(0..5), findMatches("needle at the start", SearchQuery("NEEDLE")))
    }

    @Test
    fun matchAtTheEndOfTheTextIsReported() {
        assertEquals(listOf(10..15), findMatches("ends with needle", SearchQuery("needle")))
    }

    @Test
    fun lowerCaseQueryMatchesMixedCaseText() {
        assertEquals(listOf(0..4), findMatches("MiXeD CaSe", SearchQuery("mixed")))
    }

    @Test
    fun upperCaseQueryMatchesMixedCaseText() {
        assertEquals(listOf(5..10), findMatches("find Needle", SearchQuery("NEEDLE")))
    }

    @Test
    fun matchesAreNonOverlappingFromLeftToRight() {
        assertEquals(listOf(0..1, 2..3), findMatches("aaaa", SearchQuery("aa")))
    }

    @Test
    fun adjacentMatchesDoNotOverlap() {
        assertEquals(listOf(0..1, 2..3), findMatches("abab", SearchQuery("ab")))
    }

    @Test
    fun repeatedMatchesAreAllReported() {
        assertEquals(
            listOf(0..2, 15..17),
            findMatches("the cat sat on the mat", SearchQuery("the"))
        )
    }

    @Test
    fun singleCharacterQueryMatchesEveryPosition() {
        assertEquals(
            listOf(0..0, 1..1, 2..2, 3..3, 4..4),
            findMatches("EeEeE", SearchQuery("e"))
        )
    }

    @Test
    fun matchesAreAscending() {
        assertEquals(
            listOf(1..2, 5..6, 9..10),
            findMatches("aba aba aba", SearchQuery("ba"))
        )
    }

    @Test
    fun everyRangeCoversTheWholeQuery() {
        val query = SearchQuery("needle")
        val matches = findMatches("a needle and another needle", query)

        assertTrue(matches.all { it.last - it.first + 1 == query.normalized.length })
    }

    @Test
    fun noMatchRangeIsEmpty() {
        val matches = findMatches("a needle and another needle", SearchQuery("needle"))

        assertTrue(matches.all { it.first <= it.last })
    }

    @Test
    fun offsetsAreRelativeToTheGivenSequence() {
        assertEquals(listOf(3..8), findMatches(StringBuilder("xx needle yy"), SearchQuery("needle")))
    }

    @Test
    fun phraseWithInnerSpaceMatchesTheWholePhrase() {
        assertEquals(listOf(0..8), findMatches("two words here", SearchQuery("two words")))
    }

    @Test
    fun phraseMatchRejectsTextWithTwoSpaces() {
        assertEquals(emptyList<IntRange>(), findMatches("two  words here", SearchQuery("two words")))
    }
}
