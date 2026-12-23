package com.healthexport.sync.google

import android.content.Context
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.engine.LocalFiles
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** First sign-in: find the app's sheet (after a reinstall) or make a new one, and switch the app to it. */
object GoogleSetup {
    const val SHEET_TITLE = "Health Export Sync"
    private const val FIRST_TAB = "START_HERE_for_AI"

    private val connecting = Mutex()

    /**
     * [forceNew]: make a fresh sheet even if one exists (used after "sheet full" or "sheet missing").
     * Returns true when it carries on with a sheet the user already had.
     */
    suspend fun connect(context: Context, token: String, email: String?, forceNew: Boolean = false): Boolean = connecting.withLock {
        val prefs = SyncPrefs(context)
        val api = SheetsApi { token }
        val current = prefs.sheetId.takeIf { it.isNotBlank() && prefs.mode == SyncPrefs.MODE_GOOGLE }
        val existing = if (forceNew) null else existingSheet(api, current)
        val sheetId: String
        val url: String
        if (existing != null) {
            sheetId = existing
            url = if (existing == current) prefs.sheetUrl else "https://docs.google.com/spreadsheets/d/$existing/edit"
        } else {
            val made = api.createSpreadsheet(SHEET_TITLE, ZoneId.systemDefault().id, FIRST_TAB)
            sheetId = made.first
            url = made.second
        }
        if (sheetId != prefs.sheetId || prefs.mode != SyncPrefs.MODE_GOOGLE) {
            // A different sheet: start its sync position from scratch and drop the old local copy
            LocalFiles(context).clear()
            prefs.syncedThroughMs = 0L
            prefs.lastSyncEpochMs = 0L
            prefs.fullHistoryCursorMs = 0L
            prefs.needsFinalize = false
            prefs.connectedSinceMs = System.currentTimeMillis()
            // Back after a long break: carry on from the sheet's last sync, so the days in between are filled in
            if (existing != null) prefs.syncedThroughMs = resumeFrom(runCatching { lastSync(api, sheetId) }.getOrNull(), Instant.now())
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
        existing != null
    }

    /**
     * The sheet to carry on with: the one in use, else the newest one the app made in this Google account.
     * Only a definite "it is gone" or "it is in the bin" rules a sheet out. A network or Google error is passed on,
     * because guessing "no sheet" would leave the user with a second one.
     */
    internal suspend fun existingSheet(api: SheetsApi, current: String?): String? {
        suspend fun usable(id: String) = try {
            // The API still opens a sheet in the bin, but the user cannot see it
            if (api.isTrashed(id)) false else { api.meta(id); true }
        } catch (_: SheetMissingException) {
            false
        }
        if (current != null && usable(current)) return current
        return api.ownSpreadsheets().firstOrNull { it != current && usable(it) }
    }

    /** "Last sync received" from the sheet's Data_Health tab. */
    internal suspend fun lastSync(api: SheetsApi, sheetId: String): Instant? {
        val rows = api.readRanges(sheetId, listOf("Data_Health!A1:B300")).firstOrNull() ?: return null
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            if (row.optString(0) != "Last sync received") continue
            return LocalDateTime.parse(row.optString(1).trim(), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                .atZone(ZoneId.systemDefault()).toInstant()
        }
        return null
    }

    /** Never less than the usual 30 days, never more than a year. */
    internal fun resumeFrom(lastSync: Instant?, now: Instant): Long {
        val month = now.minus(Duration.ofDays(30))
        val year = now.minus(Duration.ofDays(365))
        return (lastSync ?: month).coerceIn(year, month).toEpochMilli()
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
