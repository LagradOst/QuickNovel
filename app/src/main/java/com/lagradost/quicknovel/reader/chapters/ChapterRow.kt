package com.lagradost.quicknovel.reader.chapters

/**
 * One entry of a book's chapter list.
 *
 * [index] is the provider chapter index, so the book's offset is already applied and the
 * same chapter of the same novel carries the same [index] whatever offset the book was
 * opened with.
 */
data class ChapterRow(
    val index: Int,
    val title: String,
    val read: Boolean,
    val bookmarked: Boolean,
    val available: Boolean,
)
