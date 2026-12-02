package org.zero.browser

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.BackoffPolicy
import java.util.concurrent.TimeUnit

class FilterUpdateWorker(
    context: Context,
    parameters: WorkerParameters
) : Worker(context, parameters) {

    override fun doWork(): Result {
        return try {
            val result = FilterListUpdater.update(applicationContext)

            android.util.Log.i(
                "ZeroBrowser",
                "Filter update successful: ${result.ruleCount} rules from ${result.sourceCount} sources"
            )

            Result.success()
        } catch (error: Exception) {
            android.util.Log.e(
                "ZeroBrowser",
                "Filter update failed; existing active list preserved",
                error
            )

            Result.retry()
        }
    }
}

object FilterUpdateScheduler {

    private const val PERIODIC_WORK_NAME = "zero-filter-list-periodic-update"
    private const val INITIAL_WORK_NAME = "zero-filter-list-initial-update"

    fun schedule(context: Context) {
        val periodicConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val initialConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val periodicRequest =
            PeriodicWorkRequestBuilder<FilterUpdateWorker>(
                24, TimeUnit.HOURS
            )
                .setConstraints(periodicConstraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .addTag("zero-filter-update")
                .build()

        val workManager = WorkManager.getInstance(context)

        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest
        )

        val initialRequest =
            OneTimeWorkRequestBuilder<FilterUpdateWorker>()
                .setConstraints(initialConstraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .addTag("zero-filter-update")
                .build()

        workManager.enqueueUniqueWork(
            INITIAL_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            initialRequest
        )
    }
}
