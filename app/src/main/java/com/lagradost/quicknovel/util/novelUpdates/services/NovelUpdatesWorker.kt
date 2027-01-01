package com.lagradost.quicknovel.util.novelUpdates.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lagradost.quicknovel.util.novelUpdates.data.UpdatesManager
import com.lagradost.quicknovel.util.novelUpdates.util.UpdatesNotificationHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
class NovelUpdatesWorker(
    private val ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        return try {
            val watchList = UpdatesManager.getWatchList().takeIf { it.isNotEmpty() } ?: return Result.success()
            val updatedEntries = coroutineScope {
                watchList.map { entry ->
                    async {
                        UpdatesManager.checkForUpdate(entry, ctx)
                    }
                }.awaitAll()
            }

            // Post one notification per novel that has new chapters
            updatedEntries.forEach { (oldTotalChapters, entry) ->
                val last = entry.lastTotalChapters ?: oldTotalChapters
                if (entry.totalChapters > last && entry.totalChapters > oldTotalChapters) {
                    UpdatesNotificationHelper.postEntryNotification(entry, ctx)
                }
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}