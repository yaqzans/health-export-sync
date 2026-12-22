package com.healthexport.sync.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object SyncScheduler {
    private const val PERIODIC_WORK_NAME = "health_connect_auto_sync"
    private const val CHARGING_WORK_NAME = "catch_up_while_charging"
    const val FULL_HISTORY_WORK_NAME = "full_history"
    private const val MANUAL_WORK_NAME = "sync_now"

    /**
     * Runs Full History as a background job. KEEP means tapping again while one is queued or running does
     * nothing. If the system stops it, WorkManager runs it again and the saved cursor resumes it.
     */
    fun startFullHistory(context: Context) {
        val request = OneTimeWorkRequestBuilder<HealthSyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(workDataOf(HealthSyncWorker.KEY_FULL_HISTORY to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            FULL_HISTORY_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /** A sync right now, as a job (keeps going if the app is closed). Shows as "manual", so it reads in the foreground rules. */
    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<HealthSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(HealthSyncWorker.TAG_MANUAL)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MANUAL_WORK_NAME,
            // A sync in progress finishes first; an earlier tap waiting to retry is replaced, so this one runs now
            if (com.healthexport.sync.data.SyncEngine.isSyncRunning()) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun applySchedule(
        context: Context,
        enabled: Boolean,
        intervalHours: Long,
        replaceExisting: Boolean = false
    ) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
            workManager.cancelUniqueWork(CHARGING_WORK_NAME)
            return
        }

        // Extra catch-up run while charging on Wi-Fi: phones that hold back background work usually let it
        // run then, so a sync missed during the day still happens overnight.
        val charging = PeriodicWorkRequestBuilder<HealthSyncWorker>(12, TimeUnit.HOURS)
            .setInitialDelay(3, TimeUnit.HOURS) // not on top of the first sync
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresCharging(true)
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .build()
            )
            .build()
        workManager.enqueueUniquePeriodicWork(CHARGING_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, charging)

        val safeHours = intervalHours.coerceAtLeast(1L)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<HealthSyncWorker>(safeHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            // "Sync now" covers the start; the schedule begins after it
            .setInitialDelay(minOf(safeHours, 1L), TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()

        // Use KEEP on app launch so opening MainActivity never cancels a running worker or resets the timer.
        val policy = if (replaceExisting) {
            ExistingPeriodicWorkPolicy.UPDATE
        } else {
            ExistingPeriodicWorkPolicy.KEEP
        }

        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            policy,
            request
        )
    }
}
