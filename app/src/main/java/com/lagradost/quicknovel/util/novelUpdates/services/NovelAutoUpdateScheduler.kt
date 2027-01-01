package com.lagradost.quicknovel.util.novelUpdates.services

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object NovelAutoUpdateScheduler {
    private const val WORK_TAG = "novel_updates_periodic_work"
    fun apply(context: Context, enabled: Boolean, interval: Long) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) wm.cancelUniqueWork(WORK_TAG)
        else wm.enqueueUniquePeriodicWork(
            WORK_TAG,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<NovelUpdatesWorker>(interval, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag(WORK_TAG)
                .build()
        )
    }
}