package com.lagradost.quicknovel.reader.chapters

import java.util.BitSet

enum class ChapterFilter { All, Unread, Read, Bookmarked, Downloaded }

data class ChapterQuery(
    val filters: Set<ChapterFilter> = setOf(ChapterFilter.All),
    val text: String = "",
)

/** Maps a position inside the opened book to the provider chapter index the state is stored at. */
fun providerIndex(offset: Int, bookIndex: Int): Int = offset + bookIndex

/**
 * Builds the rows shown for a book. [isAvailable] and both bitsets are read in provider index
 * space, matching [ChapterRow.index]; selecting several filters keeps a row that matches any of
 * them, and [ChapterFilter.Downloaded] matches a row whose text is already local. [canFetch]
 * only decides whether a row without local text can still be opened.
 */
fun buildChapterRows(
    titles: List<String>,
    chapterCount: Int,
    offset: Int,
    isAvailable: (Int) -> Boolean,
    read: BitSet,
    bookmarked: BitSet,
    query: ChapterQuery,
    canFetch: Boolean = false,
): List<ChapterRow> {
    val text = query.text.trim()
    val filters = query.filters
    val rows = ArrayList<ChapterRow>(chapterCount.coerceAtLeast(0))

    for (bookIndex in 0 until chapterCount) {
        val index = providerIndex(offset, bookIndex)
        val available = isAvailable(index)
        val row = ChapterRow(
            index = index,
            title = titles.getOrElse(bookIndex) { "" },
            read = read.get(index),
            bookmarked = bookmarked.get(index),
            available = available,
            openable = available || canFetch,
        )
        if (matches(row, filters, text)) rows.add(row)
    }

    return rows
}

private fun matches(row: ChapterRow, filters: Set<ChapterFilter>, text: String): Boolean {
    if (text.isNotEmpty() && !row.title.contains(text, ignoreCase = true)) return false
    if (filters.isEmpty() || ChapterFilter.All in filters) return true
    return filters.any { filter ->
        when (filter) {
            ChapterFilter.All -> true
            ChapterFilter.Unread -> !row.read
            ChapterFilter.Read -> row.read
            ChapterFilter.Bookmarked -> row.bookmarked
            ChapterFilter.Downloaded -> row.available
        }
    }
}
