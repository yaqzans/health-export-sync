package com.healthexport.sync.google

import android.content.Context
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.engine.LocalFiles
import java.time.ZoneId

/** First sign-in: find the app's sheet (after a reinstall) or make a new one, and switch the app to it. */
object GoogleSetup {
    const val SHEET_TITLE = "Health Export Sync"
    private const val FIRST_TAB = "START_HERE_for_AI"

    /** [forceNew]: make a fresh sheet even if one exists (used after "sheet full" or "sheet missing"). */
    suspend fun connect(context: Context, token: String, email: String?, forceNew: Boolean = false): String {
        val prefs = SyncPrefs(context)
        val api = SheetsApi { token }
        var id: String? = null
        var url = ""
        if (!forceNew) {
            val current = prefs.sheetId.takeIf { it.isNotBlank() && prefs.mode == SyncPrefs.MODE_GOOGLE }
            // A sheet in the Drive bin does not count: the API still opens it, but the user cannot see it
            suspend fun usable(id: String) = runCatching { api.meta(id) }.isSuccess && !runCatching { api.isTrashed(id) }.getOrDefault(false)
            if (current != null && usable(current)) {
                id = current
                url = prefs.sheetUrl
            }
            if (id == null) {
                api.findOwnSpreadsheet()?.let { (foundId, _) ->
                    if (usable(foundId)) {
                        id = foundId
                        url = "https://docs.google.com/spreadsheets/d/$foundId/edit"
                    }
                }
            }
        }
        if (id == null) {
            val (newId, newUrl) = api.createSpreadsheet(SHEET_TITLE, ZoneId.systemDefault().id, FIRST_TAB)
            id = newId
            url = newUrl
        }
        val sheetId = id!!
        if (sheetId != prefs.sheetId || prefs.mode != SyncPrefs.MODE_GOOGLE) {
            // A different sheet: start its sync position from scratch and drop the old local copy
            LocalFiles(context).clear()
            prefs.syncedThroughMs = 0L
            prefs.lastSyncEpochMs = 0L
            prefs.fullHistoryCursorMs = 0L
            prefs.needsFinalize = false
            prefs.connectedSinceMs = System.currentTimeMillis()
        }
        prefs.mode = SyncPrefs.MODE_GOOGLE
        prefs.sheetId = sheetId
        prefs.sheetUrl = url
        val who = email?.takeIf { it.isNotBlank() } ?: runCatching { api.userEmail() }.getOrNull()
        // The email pins background sign-in to this account, so a phone with two Google accounts never asks
        if (!who.isNullOrBlank()) prefs.googleEmail = who
        prefs.problem = ""
        prefs.problemDetail = ""
        prefs.failuresInARow = 0
        return url
    }

    /** Back to "not set up": the sheet stays in the user's Drive, the app forgets it. */
    suspend fun disconnect(context: Context) {
        val prefs = SyncPrefs(context)
        if (prefs.googleEmail.isNotBlank()) GoogleAuth.revoke(context, prefs.googleEmail)
        LocalFiles(context).clear()
        prefs.mode = ""
        prefs.sheetId = ""
        prefs.sheetUrl = ""
        prefs.googleEmail = ""
        prefs.syncedThroughMs = 0L
        prefs.lastSyncEpochMs = 0L
        prefs.connectedSinceMs = 0L
        prefs.problem = ""
    }
}
