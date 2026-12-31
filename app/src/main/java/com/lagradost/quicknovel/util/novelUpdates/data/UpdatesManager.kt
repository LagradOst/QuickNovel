package com.lagradost.quicknovel.util.novelUpdates.data

import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.getKeys
import com.lagradost.quicknovel.BaseApplication.Companion.removeKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.RESULT_BOOKMARK
import com.lagradost.quicknovel.downloader.BookState
import com.lagradost.quicknovel.ui.common.ImmutableSearchResponse
import com.lagradost.quicknovel.util.ResultCached
import android.content.Context

object UpdatesManager {
    private const val NOVEL_WATCH_FOLDER: String = "novel_watch_entries"
    fun addToWatchList(id: Int) = setKey(NOVEL_WATCH_FOLDER, id.toString(), true)
    fun removeFromWatchList(novelId: Int) = removeKey(NOVEL_WATCH_FOLDER, novelId.toString())
    fun isWatched(novelId: Int?): Boolean = getKey<Any>(NOVEL_WATCH_FOLDER, novelId.toString()) != null
    fun getWatchList() = getKeys(NOVEL_WATCH_FOLDER)?.mapNotNull { key ->
        val id = key.substringAfterLast('/').toIntOrNull() ?: return@mapNotNull null
        getEntry(id)
    }.orEmpty()
    fun getEntry(novelId: Int): ResultCached? = getKey<ResultCached>(RESULT_BOOKMARK, novelId.toString())
    fun saveEntry(entry: ResultCached) = setKey(RESULT_BOOKMARK, entry.id.toString(), entry)
    fun migrateWatchList(oldId: Int, newId: Int) {
        if (isWatched(oldId)) {
            removeFromWatchList(oldId)
            addToWatchList(newId)
        }
    }
    fun markAsSeen(novelId: Int) {
        val e = getEntry(novelId) ?: return
        val updated = e.copy(lastTotalChapters = e.totalChapters)
        saveEntry(updated)
    }
    suspend fun checkForUpdate(entry: ResultCached, ctx: Context): Pair<Int, ResultCached> {
        val updatedCached = BookState.updateReadingProgress(ImmutableSearchResponse.from(entry), -1, ctx)
        return entry.totalChapters to (updatedCached ?: entry)
    }
}
