package com.dotpmm.stocker.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dotpmm.stocker.StockerApp
import java.util.concurrent.TimeUnit

/** Background refresh: the same pipeline as the manual refresh button. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        StockerApp.instance.store.refresh()
        return Result.success()
    }
}

object RefreshScheduler {
    private const val NAME = "stocker-refresh"
    /** Name used before the interval became a setting. */
    private const val OLD_NAME = "stocker-refresh-12h"

    /** Applies the background-refresh settings. Safe to call repeatedly: an unchanged schedule keeps its timing. */
    fun schedule(context: Context, enabled: Boolean, hours: Int) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(OLD_NAME)
        if (!enabled) {
            manager.cancelUniqueWork(NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
