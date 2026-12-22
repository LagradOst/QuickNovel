package com.lagradost.quicknovel.reader.chapters

import java.util.BitSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterIdentityTest {
    private val fullTitles = (1..20).map { position -> "Chapter $position" }

    private fun rows(
        offset: Int,
        chapterCount: Int,
        titles: List<String>,
        read: BitSet = BitSet(),
        bookmarked: BitSet = BitSet(),
        isAvailable: (Int) -> Boolean = { false },
    ): List<ChapterRow> = buildChapterRows(
        titles = titles,
        chapterCount = chapterCount,
        offset = offset,
        isAvailable = isAvailable,
        read = read,
        bookmarked = bookmarked,
        query = ChapterQuery(),
    )

    private fun List<ChapterRow>.chapter(index: Int): ChapterRow = single { it.index == index }

    @Test
    fun theSameChapterKeepsItsProviderIndexFromEitherOffset() {
        assertEquals(7, providerIndex(0, 7))
        assertEquals(7, providerIndex(7, 0))
        assertEquals(12, providerIndex(5, 7))
    }

    @Test
    fun rowsBuiltAtOffsetZeroAndAtOffsetNAgreeOnTheSameProviderChapter() {
        val offset = 6
        val whole = rows(0, fullTitles.size, fullTitles)
        val slice = rows(offset, 10, fullTitles.subList(offset, offset + 10))

        assertEquals(whole.chapter(9), slice.chapter(9))
        assertEquals(whole.chapter(15), slice.chapter(15))
    }

    @Test
    fun readAndBookmarkStateReachesTheSameProviderChapterFromEitherOffset() {
        val offset = 6
        val read = BitSet().apply { set(9) }
        val bookmarked = BitSet().apply { set(11) }
        val whole = rows(0, fullTitles.size, fullTitles, read, bookmarked)
        val slice = rows(offset, 10, fullTitles.subList(offset, offset + 10), read, bookmarked)

        assertTrue(whole.chapter(9).read)
        assertTrue(slice.chapter(9).read)
        assertEquals(whole.chapter(9), slice.chapter(9))

        assertTrue(whole.chapter(11).bookmarked)
        assertTrue(slice.chapter(11).bookmarked)
        assertEquals(whole.chapter(11), slice.chapter(11))
    }

    @Test
    fun availabilityIsAskedForTheProviderChapterNotThePositionInTheBook() {
        val asked = mutableListOf<Int>()

        val slice = rows(
            offset = 6,
            chapterCount = 4,
            titles = fullTitles.subList(6, 10),
            isAvailable = { index ->
                asked.add(index)
                index == 7
            },
        )

        assertEquals(listOf(6, 7, 8, 9), asked)
        assertEquals(listOf(7), slice.filter { it.available }.map { it.index })
    }
}
