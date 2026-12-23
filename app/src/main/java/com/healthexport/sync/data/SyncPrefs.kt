package com.healthexport.sync.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

class SyncPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("health_export_sync_prefs", Context.MODE_PRIVATE)

    var webhookUrl: String
        get() = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEBHOOK_URL, value.trim()).apply()

    var secretToken: String
        get() = prefs.getString(KEY_SECRET_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SECRET_TOKEN, value.trim()).apply()

    var autoSyncEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SYNC_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SYNC_ENABLED, value).apply()

    var syncIntervalHours: Long
        get() = prefs.getLong(KEY_SYNC_INTERVAL_HOURS, 6L).coerceAtLeast(1L)
        set(value) = prefs.edit().putLong(KEY_SYNC_INTERVAL_HOURS, value.coerceAtLeast(1L)).apply()

    var lastSyncEpochMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC_EPOCH_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNC_EPOCH_MS, value).apply()

    var lastSyncStatus: String
        get() = prefs.getString(KEY_LAST_SYNC_STATUS, "Never synced") ?: "Never synced"
        set(value) = prefs.edit().putString(KEY_LAST_SYNC_STATUS, value).apply()

    var lastSyncRowCount: Int
        get() = prefs.getInt(KEY_LAST_SYNC_ROW_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_LAST_SYNC_ROW_COUNT, value).apply()

    /** End of the last chunk that uploaded successfully; incremental sync resumes from here. */
    var syncedThroughMs: Long
        get() = prefs.getLong(KEY_SYNCED_THROUGH_MS, 0L)
        set(value) {
            val e = prefs.edit().putLong(KEY_SYNCED_THROUGH_MS, value)
            // Starting over (new sheet, disconnect): the changes token belongs to the old position too
            if (value == 0L) e.putString("changes_token", "").putString("changes_types", "").putString("changes_resume_for", "")
            e.apply()
        }

    /** Where a running Full History sync has got to; 0 when none is in progress. */
    var fullHistoryCursorMs: Long
        get() = prefs.getLong(KEY_FULL_HISTORY_CURSOR_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_FULL_HISTORY_CURSOR_MS, value).apply()

    /** True when rows changed on the sheet but its summary tabs have not been rebuilt yet. */
    var needsFinalize: Boolean
        get() = prefs.getBoolean(KEY_NEEDS_FINALIZE, false)
        set(value) = prefs.edit().putBoolean(KEY_NEEDS_FINALIZE, value).apply()

    /** Live progress text of a running sync, empty when idle. */
    /** Newest released version seen on GitHub, and when the app last looked. */
    var latestVersion: String
        get() = prefs.getString(KEY_LATEST_VERSION, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LATEST_VERSION, value).apply()
    var updateCheckedMs: Long
        get() = prefs.getLong(KEY_UPDATE_CHECKED, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_CHECKED, value).apply()

    var syncProgress: String
        get() = prefs.getString(KEY_SYNC_PROGRESS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SYNC_PROGRESS, value).apply()

    var setupCode: String
        get() = prefs.getString(KEY_SETUP_CODE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SETUP_CODE, value).apply()

    var sheetConnected: Boolean
        // Users upgrading from 1.0.0 already have a working address saved: treat them as connected.
        get() = prefs.getBoolean(KEY_SHEET_CONNECTED, webhookUrl.startsWith("https://"))
        set(value) = prefs.edit().putBoolean(KEY_SHEET_CONNECTED, value).apply()

    /** How the app reaches the sheet: MODE_GOOGLE (sign-in, the default for new users) or MODE_SCRIPT (setup code). */
    var mode: String
        get() = prefs.getString(KEY_MODE, null) ?: if (webhookUrl.startsWith("https://")) MODE_SCRIPT else ""
        set(value) = prefs.edit().putString(KEY_MODE, value).apply()

    var googleEmail: String
        get() = prefs.getString(KEY_GOOGLE_EMAIL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_GOOGLE_EMAIL, value).apply()

    var sheetId: String
        get() = prefs.getString(KEY_SHEET_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SHEET_ID, value).apply()

    var sheetUrl: String
        get() = prefs.getString(KEY_SHEET_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SHEET_URL, value).apply()

    /** Last problem, for the status light: one of SyncProblem names, "" when the last run worked. */
    var problem: String
        get() = prefs.getString(KEY_PROBLEM, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PROBLEM, value).apply()

    var problemDetail: String
        get() = prefs.getString(KEY_PROBLEM_DETAIL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PROBLEM_DETAIL, value).apply()

    var failuresInARow: Int
        get() = prefs.getInt(KEY_FAILURES, 0)
        set(value) = prefs.edit().putInt(KEY_FAILURES, value).apply()

    var lastAttemptMs: Long
        get() = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_ATTEMPT, value).apply()

    /** When the app first got connected; "late" is measured from here until the first sync. */
    var connectedSinceMs: Long
        get() = prefs.getLong(KEY_CONNECTED_SINCE, 0L)
        set(value) = prefs.edit().putLong(KEY_CONNECTED_SINCE, value).apply()

    /** Status last shown in a notification, so the same problem is not announced twice. */
    var notifiedStatus: String
        get() = prefs.getString(KEY_NOTIFIED, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NOTIFIED, value).apply()

    /** Health Connect changes token: lets a sync ask "what changed?" instead of re-reading everything. */
    var changesToken: String
        get() = prefs.getString("changes_token", "") ?: ""
        set(value) = prefs.edit().putString("changes_token", value).apply()

    /** The data types the token covers; a newly allowed type needs one full read. */
    var changesTypes: String
        get() = prefs.getString("changes_types", "") ?: ""
        set(value) = prefs.edit().putString("changes_types", value).apply()

    /** A changes-based catch-up that stopped part way: which starting token it was for, and how far it got. */
    var changesResumeFor: String
        get() = prefs.getString("changes_resume_for", "") ?: ""
        set(value) = prefs.edit().putString("changes_resume_for", value).apply()

    var changesResumeMs: Long
        get() = prefs.getLong("changes_resume_ms", 0L)
        set(value) = prefs.edit().putLong("changes_resume_ms", value).apply()

    val isConnected: Boolean
        get() = when (mode) {
            MODE_GOOGLE -> sheetId.isNotBlank()
            MODE_SCRIPT -> webhookUrl.startsWith("https://") && sheetConnected
            else -> false
        }

    fun getSyncHistory(): List<String> {
        val raw = prefs.getString(KEY_SYNC_HISTORY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            list.add(arr.optString(i))
        }
        return list
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun appendSyncHistory(entry: String) {
        val current = getSyncHistory().toMutableList()
        current.add(0, entry)
        val trimmed = current.take(10)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs.edit().putString(KEY_SYNC_HISTORY, arr.toString()).apply()
    }

    companion object {
        const val MODE_GOOGLE = "google"
        const val MODE_SCRIPT = "script"
        private const val KEY_MODE = "mode"
        private const val KEY_GOOGLE_EMAIL = "google_email"
        private const val KEY_SHEET_ID = "sheet_id"
        private const val KEY_SHEET_URL = "sheet_url"
        const val KEY_PROBLEM = "problem"
        private const val KEY_PROBLEM_DETAIL = "problem_detail"
        private const val KEY_FAILURES = "failures_in_a_row"
        private const val KEY_LAST_ATTEMPT = "last_attempt_ms"
        private const val KEY_CONNECTED_SINCE = "connected_since_ms"
        private const val KEY_NOTIFIED = "notified_status"
        private const val KEY_WEBHOOK_URL = "webhook_url"
        private const val KEY_SECRET_TOKEN = "secret_token"
        private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
        private const val KEY_SYNC_INTERVAL_HOURS = "sync_interval_hours"
        private const val KEY_LAST_SYNC_EPOCH_MS = "last_sync_epoch_ms"
        private const val KEY_LAST_SYNC_STATUS = "last_sync_status"
        private const val KEY_LAST_SYNC_ROW_COUNT = "last_sync_row_count"
        private const val KEY_SYNC_HISTORY = "sync_history_log"
        private const val KEY_SYNCED_THROUGH_MS = "synced_through_ms"
        private const val KEY_FULL_HISTORY_CURSOR_MS = "full_history_cursor_ms"
        private const val KEY_NEEDS_FINALIZE = "needs_finalize"
        const val KEY_SYNC_PROGRESS = "sync_progress"
        private const val KEY_LATEST_VERSION = "latest_version"
        private const val KEY_UPDATE_CHECKED = "update_checked_ms"
        private const val KEY_SETUP_CODE = "setup_code"
        private const val KEY_SHEET_CONNECTED = "sheet_connected"
    }
}
