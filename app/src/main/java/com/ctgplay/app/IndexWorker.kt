package com.ctgplay.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Re-indexes the servers about once a day in the background, even when the app is closed.
 * WorkManager keeps the schedule across reboots, so no separate boot receiver is needed.
 * It starts from the saved index and only replaces it when the new crawl finds something.
 */
class IndexWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        Device.detect(applicationContext)
        Indexer.load()
        if (!Indexer.isStale()) return Result.success()
        val ok = Indexer.rebuildAndWait(if (Device.tv) 2 else 4)
        // retry later with backoff if it failed; the previous index stays in place meanwhile
        return if (ok || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<IndexWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("daily-index", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
