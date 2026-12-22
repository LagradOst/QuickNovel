package com.lagradost.quicknovel.reader.chapters

import java.util.BitSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterFilterTest {
    private val titles = listOf("Prologue", "The Arrival", "Prologue Revisited", "Epilogue")
    private val storedChapters = setOf(1, 3)
    private val readBits = BitSet().apply {
        set(1)
        set(3)
    }
    private val bookmarkBits = BitSet().apply {
        set(2)
        set(3)
    }

    private fun rows(
        filters: Set<ChapterFilter>,
        text: String = "",
        canFetch: Boolean = false,
        read: BitSet = readBits,
    ): List<ChapterRow> = buildChapterRows(
        titles = titles,
        chapterCount = titles.size,
        offset = 0,
        isAvailable = { index -> index in storedChapters },
        read = read,
        bookmarked = bookmarkBits,
        query = ChapterQuery(filters = filters, text = text),
        canFetch = canFetch,
    )

    private fun indices(rows: List<ChapterRow>): List<Int> = rows.map { it.index }

    @Test
    fun theAllFilterShowsEveryChapter() {
        assertEquals(listOf(0, 1, 2, 3), indices(rows(setOf(ChapterFilter.All))))
    }

    @Test
    fun anEmptyFilterSetShowsWhatAllShows() {
        assertEquals(rows(setOf(ChapterFilter.All)), rows(emptySet()))
    }

    @Test
    fun theReadFilterSelectsOnlyTheChaptersAlreadyRead() {
        assertEquals(listOf(1, 3), indices(rows(setOf(ChapterFilter.Read))))
    }

    @Test
    fun theUnreadFilterSelectsOnlyTheChaptersNotYetRead() {
        assertEquals(listOf(0, 2), indices(rows(setOf(ChapterFilter.Unread))))
    }

    @Test
    fun theBookmarkedFilterSelectsOnlyTheBookmarkedChapters() {
        assertEquals(listOf(2, 3), indices(rows(setOf(ChapterFilter.Bookmarked))))
    }

    @Test
    fun theDownloadedFilterSelectsOnlyTheChaptersStoredOnDisk() {
        assertEquals(listOf(1, 3), indices(rows(setOf(ChapterFilter.Downloaded))))
    }

    @Test
    fun severalFiltersKeepAChapterThatMatchesAnyOfThem() {
        assertEquals(
            listOf(1, 2, 3),
            indices(rows(setOf(ChapterFilter.Read, ChapterFilter.Bookmarked))),
        )
    }

    @Test
    fun textMatchesTitlesWhateverTheCase() {
        assertEquals(listOf(0, 2), indices(rows(setOf(ChapterFilter.All), text = "pRoLoGuE")))
    }

    @Test
    fun textNarrowsAStatusFilterInsteadOfWideningIt() {
        assertEquals(
            listOf(2),
            indices(rows(setOf(ChapterFilter.Bookmarked), text = "prologue")),
        )
    }

    @Test
    fun downloadedFollowsStoredTextAndNotOpenability() {
        val fetchable = rows(setOf(ChapterFilter.Downloaded), canFetch = true)

        assertEquals(listOf(1, 3), indices(fetchable))
        assertTrue(rows(setOf(ChapterFilter.All), canFetch = true).all { it.openable })
        assertFalse(rows(setOf(ChapterFilter.All))[0].openable)
    }

    @Test
    fun markingAChapterUnreadMovesItFromReadToUnread() {
        assertEquals(listOf(1, 3), indices(rows(setOf(ChapterFilter.Read))))

        val afterUnread = BitSet().apply {
            or(readBits)
            clear(1)
        }

        assertEquals(listOf(3), indices(rows(setOf(ChapterFilter.Read), read = afterUnread)))
        assertEquals(listOf(0, 1, 2), indices(rows(setOf(ChapterFilter.Unread), read = afterUnread)))
    }
}
