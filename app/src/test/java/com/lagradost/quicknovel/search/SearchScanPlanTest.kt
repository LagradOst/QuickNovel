package com.lagradost.quicknovel.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScanPlanTest {

    @Test
    fun planStartsAtTheStartChapterThenGoesForward() {
        assertEquals(listOf(1, 2, 3, 0), planScan(4, 1) { true })
    }

    @Test
    fun planWrapsAroundToTheStartOfTheBook() {
        assertEquals(listOf(2, 3, 4, 0, 1), planScan(5, 2) { true })
    }

    @Test
    fun negativeStartChapterIsClampedToTheFirstChapter() {
        assertEquals(listOf(0, 1, 2, 3), planScan(4, -3) { true })
    }

    @Test
    fun startChapterPastTheEndIsClampedToTheLastChapter() {
        assertEquals(listOf(3, 0, 1, 2), planScan(4, 99) { true })
    }

    @Test
    fun singleChapterBookPlansOnlyThatChapter() {
        assertEquals(listOf(0), planScan(1, 0) { true })
    }

    @Test
    fun singleChapterBookClampsAnyStartChapterToZero() {
        assertEquals(listOf(0), planScan(1, 7) { true })
    }

    @Test
    fun zeroChapterCountYieldsAnEmptyPlan() {
        assertEquals(emptyList<Int>(), planScan(0, 0) { true })
    }

    @Test
    fun negativeChapterCountYieldsAnEmptyPlan() {
        assertEquals(emptyList<Int>(), planScan(-5, 2) { true })
    }

    @Test
    fun nonPositiveChapterCountNeverAsksThePredicate() {
        val asked = ArrayList<Int>()

        planScan(0, 0) { chapter ->
            asked += chapter
            true
        }

        assertTrue(asked.isEmpty())
    }

    @Test
    fun chaptersThatAreNotLocalAreLeftOut() {
        assertEquals(listOf(0, 2, 4), planScan(6, 0) { it % 2 == 0 })
    }

    @Test
    fun localityFilterKeepsPlanOrderAcrossTheWrap() {
        assertEquals(listOf(4, 0, 2), planScan(6, 3) { it % 2 == 0 })
    }

    @Test
    fun nonLocalChaptersNeverAppearInThePlan() {
        val plan = planScan(20, 7) { it % 3 == 0 }

        assertTrue(plan.all { it % 3 == 0 })
    }

    @Test
    fun predicateIsNeverAskedAboutAnOutOfRangeIndex() {
        val asked = ArrayList<Int>()

        planScan(7, 5) { chapter ->
            asked += chapter
            true
        }

        assertTrue(asked.none { it < 0 || it >= 7 })
    }

    @Test
    fun fullScanAsksAboutEachChapterExactlyOnce() {
        val asked = ArrayList<Int>()

        planScan(7, 5) { chapter ->
            asked += chapter
            true
        }

        assertEquals(7, asked.size)
        assertEquals(7, asked.toSet().size)
    }
}
