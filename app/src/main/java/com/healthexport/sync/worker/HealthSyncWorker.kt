package com.healthexport.sync.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.healthexport.sync.data.SyncEngine
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.status.SyncProblem
import com.healthexport.sync.status.SyncStatus
import kotlinx.coroutines.CancellationException

class HealthSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = SyncPrefs(applicationContext)
        val isFullHistory = inputData.getBoolean(KEY_FULL_HISTORY, false)
        if (!isFullHistory && !prefs.autoSyncEnabled && !tags.contains(TAG_MANUAL)) {
            SyncNotifier.refresh(applicationContext)
            return Result.success()
        }

        // Another job is already syncing (e.g. the charging catch-up fired at the same time): it covers this one.
        if (!isFullHistory && SyncEngine.isSyncRunning()) return Result.success()

        return try {
            val engine = SyncEngine(applicationContext)
            if (isFullHistory) {
                engine.syncFullHistory(isBackground = true)
            } else {
                engine.syncIncremental(isBackground = !tags.contains(TAG_MANUAL))
            }
            Result.success()
        } catch (ce: CancellationException) {
            // Stopped by the system; WorkManager runs it again later and the saved position resumes it.
            throw ce
        } catch (e: Throwable) {
            prefs.lastSyncStatus = "Sync error: ${e.message ?: e.javaClass.simpleName}"
            when (SyncStatus.classify(e)) {
                // Temporary: try again soon (WorkManager backs off), the periodic job carries on regardless.
                SyncProblem.NETWORK, SyncProblem.OTHER, SyncProblem.RATE_LIMITED ->
                    if (runAttemptCount < 3) Result.retry() else Result.failure()
                // Needs the user: retrying would not help. The notification says what to do.
                else -> Result.failure()
            }
        } finally {
            SyncNotifier.refresh(applicationContext)
        }
    }

    companion object {
        const val TAG_MANUAL = "manual_sync"
        const val KEY_FULL_HISTORY = "full_history"
    }
}
