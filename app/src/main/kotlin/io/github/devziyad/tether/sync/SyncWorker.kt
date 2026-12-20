// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.devziyad.tether.core.sync.SyncCoordinator
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.UnitResult
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SyncEntryPoint {
    fun coordinator(): SyncCoordinator
}

/**
 * Background sync: the periodic pull and the retry after the network came back. It does nothing without a server, and
 * the coordinator itself skips any runner that is open, so it can never touch a game that is being played.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val coordinator =
            EntryPointAccessors
                .fromApplication(
                    applicationContext,
                    SyncEntryPoint::class.java,
                ).coordinator()
        val trigger = if (tags.contains(TAG_RETRY)) SyncTrigger.NETWORK else SyncTrigger.PERIODIC
        val results = coordinator.syncAll(trigger)
        return if (results.any { it is UnitResult.Failed && it.retryable }) Result.retry() else Result.success()
    }

    companion object {
        private const val PERIODIC_NAME = "tether-sync-periodic"
        private const val RETRY_NAME = "tether-sync-retry"
        private const val TAG_RETRY = "retry"
        private const val PERIOD_MINUTES = 30L
        private const val BACKOFF_MINUTES = 5L
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Idempotent: safe to call every time the app opens. */
        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<SyncWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
                    .setConstraints(online)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
                    .build()
            WorkManager
                .getInstance(
                    context,
                ).enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Sync again as soon as there is a network (after a failure that was not the server's fault). */
        fun retryWhenOnline(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(online)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
                    .addTag(TAG_RETRY)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(RETRY_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
