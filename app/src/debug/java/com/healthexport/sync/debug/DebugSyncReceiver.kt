package com.healthexport.sync.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.healthexport.sync.worker.HealthSyncWorker

/**
 * Test builds only. Starts the same job the 6-hour schedule runs (an automatic, background sync), so it can be
 * tested with the app closed: adb shell am broadcast -a com.healthexport.sync.DEBUG_AUTO_SYNC -p com.healthexport.sync
 */
class DebugSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val delay = intent.getLongExtra("delaySeconds", 0L)
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<HealthSyncWorker>().setInitialDelay(delay, java.util.concurrent.TimeUnit.SECONDS).build()
        )
    }
}
