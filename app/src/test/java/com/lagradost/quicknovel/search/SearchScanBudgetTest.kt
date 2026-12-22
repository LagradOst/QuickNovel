package com.lagradost.quicknovel.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScanBudgetTest {

    @Test
    fun scanCapIsThreeHundredChapters() {
        assertEquals(300, MAX_SCAN_CHAPTERS)
    }

    @Test
    fun thousandLocalChaptersYieldAtMostTheCap() {
        val plan = planScan(1000, 0) { true }

        assertTrue(plan.size <= MAX_SCAN_CHAPTERS)
    }

    @Test
    fun thousandLocalChaptersFillTheCapExactly() {
        assertEquals(MAX_SCAN_CHAPTERS, planScan(1000, 0) { true }.size)
    }

    @Test
    fun truncatedPlanStillStartsAtTheStartChapter() {
        assertEquals(500, planScan(1000, 500) { true }.first())
    }

    @Test
    fun truncatedPlanEndsOneCapShortOfTheStartChapter() {
        assertEquals(799, planScan(1000, 500) { true }.last())
    }

    @Test
    fun truncatedPlanDoesNotRunPastTheCap() {
        assertEquals(MAX_SCAN_CHAPTERS, planScan(1000, 500) { true }.size)
    }

    @Test
    fun midBookPlanStartsAtTheStartChapter() {
        assertEquals(251, planScan(1000, 251) { true }.first())
    }

    @Test
    fun midBookPlanDoesNotExceedTheCap() {
        assertTrue(planScan(1000, 251) { true }.size <= MAX_SCAN_CHAPTERS)
    }

    @Test
    fun lastChapterAsStartStillDoesNotExceedTheCap() {
        assertTrue(planScan(1000, 999) { true }.size <= MAX_SCAN_CHAPTERS)
    }

    @Test
    fun wrappedPlanStartsAtTheLastChapter() {
        assertEquals(999, planScan(1000, 999) { true }.first())
    }

    @Test
    fun wrappedPlanStopsAtTheCap() {
        assertEquals(MAX_SCAN_CHAPTERS, planScan(1000, 999) { true }.size)
    }

    @Test
    fun wrappedPlanNeverRevisitsTheStartChapter() {
        assertEquals(1, planScan(1000, 999) { true }.count { it == 999 })
    }

    @Test
    fun scanWithoutLocalChaptersKeepsNothing() {
        assertEquals(emptyList<Int>(), planScan(1000, 0) { false })
    }

    @Test
    fun capCountsKeptChaptersNotVisitedOnes() {
        assertEquals((0 until 10).toList(), planScan(1000, 500) { it < 10 })
    }
}
