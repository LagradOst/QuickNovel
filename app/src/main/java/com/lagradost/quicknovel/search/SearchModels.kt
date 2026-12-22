package com.lagradost.quicknovel.search

data class SearchQuery(val raw: String) {
    val normalized: String = raw.trim()
    val isEmpty: Boolean = normalized.isEmpty()
}

data class SearchHit(
    val chapterIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val innerIndex: Int,
    val snippet: String,
)

data class SearchOutcome(
    val query: String,
    val hits: List<SearchHit>,
    val activeHit: Int,
    val scannedChapters: Int,
    val skippedChapters: Int,
    val truncated: Boolean,
)

const val MAX_SCAN_CHAPTERS = 300
