package com.healthexport.sync.status

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.healthexport.sync.MainActivity
import com.healthexport.sync.R
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.worker.SyncNotifier
import com.healthexport.sync.worker.SyncScheduler

/**
 * Home screen widget: the status light at a glance. Android refreshes it every 30 minutes even when the app is
 * never opened, and each refresh re-checks the status, so a stalled sync is noticed (notification) without
 * waiting for a sync that might never start.
 */
class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        SyncNotifier.refresh(context)
    }

    companion object {
        fun color(light: Light): Int = when (light) {
            Light.GREEN -> 0xFF2E7D32.toInt()
            Light.AMBER -> 0xFFB26A00.toInt()
            Light.RED -> 0xFFC62828.toInt()
            Light.GREY -> 0xFF757575.toInt()
        }

        fun updateAll(context: Context, status: StatusView) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, StatusWidget::class.java))
            if (ids.isEmpty()) return
            val open = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val views = RemoteViews(context.packageName, R.layout.widget_status).apply {
                setTextColor(R.id.widget_dot, color(status.light))
                setTextViewText(R.id.widget_title, status.title)
                setTextViewText(R.id.widget_detail, status.detail)
                setOnClickPendingIntent(R.id.widget_root, open)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}

/** After a restart or an app update: make sure the schedule exists and the status is fresh. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = SyncPrefs(context)
        if (prefs.isConnected) {
            SyncScheduler.applySchedule(context, prefs.autoSyncEnabled, prefs.syncIntervalHours)
        }
        SyncNotifier.refresh(context)
    }
}
