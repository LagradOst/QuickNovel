package com.lagradost.quicknovel.reader.chapters

/**
 * One entry of a book's chapter list.
 *
 * [index] is the provider chapter index, so the book's offset is already applied and the
 * same chapter of the same novel carries the same [index] whatever offset the book was
 * opened with. [available] only says whether the text is already local; [openable] is the
 * separate question of whether tapping the row can show the chapter.
 */
data class ChapterRow(
    val index: Int,
    val title: String,
    val read: Boolean,
    val bookmarked: Boolean,
    val available: Boolean,
    val openable: Boolean = available,
)
