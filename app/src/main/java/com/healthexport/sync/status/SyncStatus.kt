package com.healthexport.sync.status

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.google.AuthException
import com.healthexport.sync.google.SheetFullException
import com.healthexport.sync.google.SheetMissingException
import com.healthexport.sync.google.SignInNeededException
import java.io.IOException

/** Why the last sync failed, in a form the status light understands. */
enum class SyncProblem { RATE_LIMITED, NOT_SET_UP, SIGN_IN, SHEET_MISSING, SHEET_FULL, HC_UNAVAILABLE, NO_PERMISSION, NO_BACKGROUND, NETWORK, OTHER }

/** Thrown by the sync for problems the user has to fix. */
class SyncProblemException(val problem: SyncProblem, message: String) : Exception(message)

enum class Light { GREEN, AMBER, RED, GREY }

/** What a tap on the status should do. */
enum class Fix { SIGN_IN, OPEN_PERMISSIONS, INSTALL_HEALTH_CONNECT, BACKGROUND_SETTINGS, SYNC_NOW, TURN_ON_AUTO_SYNC, OPEN_SHEET }

data class StatusView(val light: Light, val title: String, val detail: String, val fix: Fix?, val fixLabel: String?) {
    /** Changes only when the user should hear about it again. */
    val key get() = "$light|$title"
}

/** Facts the status is worked out from (pure, so it can be tested). */
data class StatusFacts(
    val nowMs: Long,
    val connected: Boolean,
    val mode: String,
    val accountLabel: String,
    val lastSuccessMs: Long,
    val connectedSinceMs: Long,
    val intervalHours: Long,
    val autoSync: Boolean,
    val problem: SyncProblem?,
    val problemDetail: String,
    val failuresInARow: Int,
    val backgroundRestricted: Boolean,
    val running: Boolean
)

object SyncStatus {
    fun classify(t: Throwable): SyncProblem = when (t) {
        is SyncProblemException -> t.problem
        is SignInNeededException, is AuthException, is com.healthexport.sync.google.MissingPermissionException -> SyncProblem.SIGN_IN
        is SheetMissingException -> SyncProblem.SHEET_MISSING
        is SheetFullException -> SyncProblem.SHEET_FULL
        is SecurityException -> SyncProblem.NO_BACKGROUND
        is IOException -> SyncProblem.NETWORK
        else -> {
            val m = t.message.orEmpty()
            when {
                // Health Connect's read allowance ("Rate limited request quota has been exceeded")
                m.contains("rate limit", true) || m.contains("quota", true) -> SyncProblem.RATE_LIMITED
                m.contains("Unauthorized") || m.contains("Not set up") -> SyncProblem.SIGN_IN
                m.contains("10 million") || m.contains("almost full") -> SyncProblem.SHEET_FULL
                else -> SyncProblem.OTHER
            }
        }
    }

    fun recordAttempt(prefs: SyncPrefs) {
        prefs.lastAttemptMs = System.currentTimeMillis()
    }

    fun recordSuccess(prefs: SyncPrefs) {
        prefs.problem = ""
        prefs.problemDetail = ""
        prefs.failuresInARow = 0
    }

    fun recordFailure(prefs: SyncPrefs, t: Throwable) {
        prefs.problem = classify(t).name
        prefs.problemDetail = t.message ?: t.javaClass.simpleName
        prefs.failuresInARow = prefs.failuresInARow + 1
    }

    fun facts(context: Context, prefs: SyncPrefs, running: Boolean, nowMs: Long = System.currentTimeMillis()): StatusFacts {
        val restricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val hardRestricted = context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
            // Android's standby groups: in "rare" or "restricted" the schedule may run only about once a day.
            // Seen on a Xiaomi phone straight after install; lifting the battery limit moves the app out of it.
            val bucket = runCatching {
                context.getSystemService(android.app.usage.UsageStatsManager::class.java)?.appStandbyBucket ?: 0
            }.getOrDefault(0)
            val exempt = context.getSystemService(android.os.PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
            hardRestricted || (!exempt && bucket >= android.app.usage.UsageStatsManager.STANDBY_BUCKET_RARE)
        } else false
        val account = when (prefs.mode) {
            SyncPrefs.MODE_GOOGLE -> prefs.googleEmail.ifBlank { "your Google account" }
            else -> "your sheet (setup code)"
        }
        return StatusFacts(
            nowMs = nowMs,
            connected = prefs.isConnected,
            mode = prefs.mode,
            accountLabel = account,
            lastSuccessMs = prefs.lastSyncEpochMs,
            connectedSinceMs = prefs.connectedSinceMs,
            intervalHours = prefs.syncIntervalHours,
            autoSync = prefs.autoSyncEnabled,
            problem = prefs.problem.takeIf { it.isNotBlank() }?.let { runCatching { SyncProblem.valueOf(it) }.getOrNull() },
            problemDetail = prefs.problemDetail,
            failuresInARow = prefs.failuresInARow,
            backgroundRestricted = restricted,
            running = running
        )
    }

    fun compute(context: Context, prefs: SyncPrefs, running: Boolean): StatusView = compute(facts(context, prefs, running))

    fun compute(f: StatusFacts): StatusView {
        if (!f.connected) {
            return StatusView(Light.GREY, "Not set up yet", "Sign in with Google to make your sheet and start syncing.", Fix.SIGN_IN, "Sign in with Google")
        }
        val ago = if (f.lastSuccessMs > 0) agoText(f.nowMs - f.lastSuccessMs) else null
        when (f.problem) {
            SyncProblem.SIGN_IN -> return red(
                "Signed out of Google",
                "Syncing stopped because Google needs you to sign in again (for example after a password change or if access was removed).",
                Fix.SIGN_IN, "Sign in again"
            )
            SyncProblem.SHEET_MISSING -> return red(
                "Your sheet can't be opened",
                "It was deleted or moved to the Google Drive bin. Restore it from the bin and tap Sync now, or make a new sheet (your health data is still on the phone).",
                Fix.SIGN_IN, "Make a new sheet"
            )
            SyncProblem.SHEET_FULL -> return red(
                "Your sheet is full",
                "Google sheets hold at most 10 million cells. Old heart-rate detail is rolled up daily; if this stays red, start a new sheet.",
                Fix.SIGN_IN, "Start a new sheet"
            )
            SyncProblem.HC_UNAVAILABLE -> return red(
                "Health Connect is missing",
                "Install or update Health Connect from the Play Store.",
                Fix.INSTALL_HEALTH_CONNECT, "Open Play Store"
            )
            SyncProblem.NO_PERMISSION -> return red(
                "No permission to read health data",
                "Health Connect access for this app was turned off.",
                Fix.OPEN_PERMISSIONS, "Allow access"
            )
            SyncProblem.NO_BACKGROUND -> return StatusView(
                Light.AMBER, "Can't sync in the background",
                "Allow \"Access data in the background\" for this app in Health Connect, or syncing only happens when you open the app.",
                Fix.OPEN_PERMISSIONS, "Allow background access"
            )
            else -> Unit
        }
        if (f.problem == SyncProblem.RATE_LIMITED && !f.running) {
            return StatusView(
                Light.AMBER, "Health Connect asked to slow down",
                (if (ago != null) "Last synced $ago. " else "") + "It allows only so many reads at a time. The app tries again by itself in about 15 minutes.",
                null, null
            )
        }
        if (f.problem == SyncProblem.NETWORK && f.failuresInARow >= 3 && !f.running) {
            return StatusView(
                Light.AMBER, "Can't reach Google right now",
                (if (ago != null) "Last synced $ago. " else "") + "It retries by itself once the phone is online.",
                Fix.SYNC_NOW, "Try now"
            )
        }
        if (f.problem != null && f.problem != SyncProblem.NETWORK && f.problem != SyncProblem.RATE_LIMITED && f.failuresInARow >= 3) {
            return red("Sync keeps failing", "Tried ${f.failuresInARow} times. Last error: ${f.problemDetail}".trim(), Fix.SYNC_NOW, "Try now")
        }
        val since = if (f.lastSuccessMs > 0) f.lastSuccessMs else f.connectedSinceMs
        val gap = if (since > 0) f.nowMs - since else 0L
        val intervalMs = f.intervalHours * HOUR
        if (f.autoSync && since > 0 && gap > maxOf(3 * DAY, 4 * intervalMs) && !f.running) {
            return red(
                "Sync stopped",
                (if (ago != null) "Last synced $ago. " else "No sync yet. ") +
                    "Android seems to be stopping this app in the background.",
                Fix.BACKGROUND_SETTINGS, "Fix background settings"
            )
        }
        if (f.autoSync && since > 0 && gap > 2 * intervalMs + HOUR && !f.running) {
            return StatusView(
                Light.AMBER, "Sync is late",
                (if (ago != null) "Last synced $ago. " else "No sync yet. ") +
                    if (f.backgroundRestricted) "Battery settings are holding the app back." else "It should catch up soon; the phone needs to be online.",
                if (f.backgroundRestricted) Fix.BACKGROUND_SETTINGS else Fix.SYNC_NOW,
                if (f.backgroundRestricted) "Fix battery setting" else "Sync now"
            )
        }
        if (f.autoSync && f.backgroundRestricted) {
            return StatusView(Light.AMBER, "Battery setting may stop syncing", "This app is restricted in the battery settings.", Fix.BACKGROUND_SETTINGS, "Fix battery setting")
        }
        if (!f.autoSync) {
            return StatusView(Light.AMBER, "Automatic sync is off", (if (ago != null) "Last synced $ago. " else "") + "Nothing syncs unless you tap Sync now.", Fix.TURN_ON_AUTO_SYNC, "Turn it on")
        }
        if (f.running) {
            return StatusView(Light.GREEN, "Syncing now...", "Connected to ${f.accountLabel}.", null, null)
        }
        if (f.lastSuccessMs <= 0) {
            return StatusView(Light.GREEN, "Connected, first sync coming", "Connected to ${f.accountLabel}. The first sync starts within a few minutes.", null, null)
        }
        val next = maxOf(0L, f.lastSuccessMs + intervalMs - f.nowMs)
        val nextText = if (next < 15 * MINUTE) "soon" else "in about ${durationText(next)}"
        val warn = if (f.problem != null) " The last try failed (${f.problemDetail}); retrying." else ""
        return StatusView(Light.GREEN, "Synced $ago", "Next sync $nextText. Connected to ${f.accountLabel}.$warn", null, null)
    }

    private fun red(title: String, detail: String, fix: Fix, label: String) = StatusView(Light.RED, title, detail, fix, label)

    fun agoText(ms: Long): String = if (ms < MINUTE) "just now" else "${durationText(ms)} ago"

    fun durationText(ms: Long): String = when {
        ms < HOUR -> "${maxOf(1, ms / MINUTE)} min"
        ms < 2 * DAY -> "${ms / HOUR} h"
        else -> "${ms / DAY} days"
    }

    private const val MINUTE = 60_000L
    private const val HOUR = 3_600_000L
    private const val DAY = 86_400_000L
}
