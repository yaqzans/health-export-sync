package com.healthexport.sync.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.healthexport.sync.MainActivity
import com.healthexport.sync.data.SyncEngine
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.status.Light
import com.healthexport.sync.status.StatusWidget
import com.healthexport.sync.status.SyncStatus

/**
 * Keeps the notification and the home screen widget in step with the status light.
 * Red or amber: one notification with the reason (posted once per problem). Green or grey: it goes away.
 */
object SyncNotifier {
    private const val CHANNEL_ID = "sync_status"
    private const val STATUS_ID = 1001

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(CHANNEL_ID, "Sync status", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Tells you when syncing to your Google Sheet stops working."
        }
        manager.createNotificationChannel(channel)
    }

    /** Call after every sync attempt, on phone start, and from the widget's own periodic update (the watchdog). */
    fun refresh(context: Context) {
        val prefs = SyncPrefs(context)
        val status = SyncStatus.compute(context, prefs, running = SyncEngine.isSyncRunning())
        StatusWidget.updateAll(context, status)
        val alarming = status.light == Light.RED || status.light == Light.AMBER
        if (!alarming) {
            NotificationManagerCompat.from(context).cancel(STATUS_ID)
            prefs.notifiedStatus = ""
            return
        }
        if (prefs.notifiedStatus == status.key) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = status.detail + (status.fixLabel?.let { "\nTap to open the app: $it." } ?: "")
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (status.light == Light.RED) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_warning)
            .setContentTitle("Health sync: ${status.title}")
            .setContentText(status.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(STATUS_ID, n)
            prefs.notifiedStatus = status.key
        } catch (_: SecurityException) {
            // Notifications are off; the app and widget still show the status.
        }
    }
}
