package com.lagradost.quicknovel.search

fun findMatches(text: CharSequence, query: SearchQuery): List<IntRange> {
    if (query.isEmpty) return emptyList()
    val needle = query.normalized
    val lastStart = text.length - needle.length
    if (lastStart < 0) return emptyList()

    val matches = ArrayList<IntRange>()
    var start = 0
    // Compares in place: case-folding a copy would change its length and shift every offset.
    while (start <= lastStart) {
        if (text.regionMatches(start, needle, 0, needle.length, ignoreCase = true)) {
            matches.add(start..(start + needle.length - 1))
            start += needle.length
        } else {
            start++
        }
    }
    return matches
}

fun planScan(chapterCount: Int, startChapter: Int, isLocal: (Int) -> Boolean): List<Int> {
    if (chapterCount <= 0) return emptyList()
    val start = startChapter.coerceIn(0, chapterCount - 1)
    val plan = ArrayList<Int>(minOf(chapterCount, MAX_SCAN_CHAPTERS))

    for (chapterIndex in start until chapterCount) {
        if (plan.size >= MAX_SCAN_CHAPTERS) return plan
        if (isLocal(chapterIndex)) plan.add(chapterIndex)
    }
    for (chapterIndex in 0 until start) {
        if (plan.size >= MAX_SCAN_CHAPTERS) return plan
        if (isLocal(chapterIndex)) plan.add(chapterIndex)
    }
    return plan
}
