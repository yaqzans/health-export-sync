package com.healthexport.sync.data

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import com.healthexport.sync.google.DirectTarget
import com.healthexport.sync.status.SyncProblem
import com.healthexport.sync.status.SyncProblemException
import com.healthexport.sync.status.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.ChangesTokenRequest
import kotlin.reflect.KClass
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class SyncSummary(
    val fetchedRows: Int,
    val newlyInsertedRows: Int,
    val message: String,
    val updatedRows: Int = 0
)

class SyncEngine(private val context: Context) {

    private val prefs = SyncPrefs(context)

    suspend fun syncIncremental(
        isBackground: Boolean = false,
        onProgress: ((String) -> Unit)? = null
    ): SyncSummary {
        val now = Instant.now()
        val syncedThrough = prefs.syncedThroughMs
        val lastMs = prefs.lastSyncEpochMs
        val base = when {
            syncedThrough > 0L -> Instant.ofEpochMilli(syncedThrough)
            lastMs > 0L -> Instant.ofEpochMilli(lastMs)
            else -> now.minus(Duration.ofDays(30))
        }
        // 3 day overlap catches a watch that syncs to Health Connect late; the sheet upserts by ID.
        val start = base.minus(OVERLAP)
        return runSyncWindow(
            startTime = start,
            endTime = now,
            isBackground = isBackground,
            modeTag = if (isBackground) "AUTO" else "MANUAL",
            onProgress = onProgress
        )
    }

    /**
     * Reads the last [daysBack] days. The position is saved after every chunk, so a run that is stopped
     * (app closed, worker killed) carries on where it left off next time.
     */
    suspend fun syncFullHistory(
        daysBack: Long = 365L,
        isBackground: Boolean = false,
        onProgress: ((String) -> Unit)? = null
    ): SyncSummary {
        val now = Instant.now()
        val cursorMs = prefs.fullHistoryCursorMs
        val start = if (cursorMs > 0L && cursorMs < now.toEpochMilli()) {
            Instant.ofEpochMilli(cursorMs)
        } else {
            now.minus(Duration.ofDays(daysBack))
        }
        return runSyncWindow(
            startTime = start,
            endTime = now,
            isBackground = isBackground,
            modeTag = "FULL",
            onProgress = onProgress
        )
    }

    private suspend fun runSyncWindow(
        startTime: Instant,
        endTime: Instant,
        isBackground: Boolean,
        modeTag: String,
        onProgress: ((String) -> Unit)?
    ): SyncSummary {
        if (syncMutex.isLocked) {
            onProgress?.invoke("Waiting for the sync that is already running to finish...")
        }
        return syncMutex.withLock {
            val report: (String) -> Unit = { msg ->
                prefs.syncProgress = msg
                onProgress?.invoke(msg)
            }
            SyncStatus.recordAttempt(prefs)
            try {
                runSyncWindowLocked(startTime, endTime, isBackground, modeTag, report).also {
                    SyncStatus.recordSuccess(prefs)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SyncStatus.recordFailure(prefs, t)
                throw t
            } finally {
                prefs.syncProgress = ""
            }
        }
    }

    private suspend fun runSyncWindowLocked(
        startTime: Instant,
        endTime: Instant,
        isBackground: Boolean,
        modeTag: String,
        onProgress: (String) -> Unit
    ): SyncSummary {
        val isFull = modeTag == "FULL"
        fun fail(problem: SyncProblem, msg: String): Nothing {
            prefs.lastSyncStatus = msg
            throw SyncProblemException(problem, msg)
        }
        val target: SheetTarget = when (prefs.mode) {
            SyncPrefs.MODE_GOOGLE -> {
                if (prefs.sheetId.isBlank()) fail(SyncProblem.NOT_SET_UP, "Not connected yet. Open the app and tap Sign in with Google.")
                DirectTarget(context, prefs)
            }
            SyncPrefs.MODE_SCRIPT -> {
                if (!prefs.webhookUrl.startsWith("https://")) fail(SyncProblem.NOT_SET_UP, "Not connected to a Google Sheet yet. Paste your setup code.")
                ScriptTarget(prefs)
            }
            else -> fail(SyncProblem.NOT_SET_UP, "Not set up yet. Open the app and tap Sign in with Google.")
        }
        try {
            return runWithTarget(target, startTime, endTime, isBackground, modeTag, isFull, onProgress)
        } finally {
            target.close()
        }
    }

    private suspend fun runWithTarget(
        target: SheetTarget,
        startTime: Instant,
        endTimeIn: Instant,
        isBackground: Boolean,
        modeTag: String,
        isFull: Boolean,
        onProgress: (String) -> Unit
    ): SyncSummary {
        fun fail(problem: SyncProblem, msg: String): Nothing {
            prefs.lastSyncStatus = msg
            throw SyncProblemException(problem, msg)
        }
        val sdkStatus = HealthConnectClient.getSdkStatus(context)
        if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
            fail(SyncProblem.HC_UNAVAILABLE, "Health Connect is not available on this phone. Install or update it from the Play Store.")
        }

        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()

        if (granted.none { it in HealthRecordMapper.allReadPermissions }) {
            fail(SyncProblem.NO_PERMISSION, "This app is not allowed to read any health data. Open the app and tap Allow health data.")
        }

        if (isBackground &&
            client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE &&
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND !in granted
        ) {
            fail(
                SyncProblem.NO_BACKGROUND,
                "Background syncing is not allowed yet. Open the app, tap Allow health data, and allow access in the background."
            )
        }

        // Full History without "access past data" only sees about the last 30 days.
        val historyLimited = isFull &&
            client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE &&
            HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY !in granted

        // Incremental runs ask Health Connect what changed since the last run, and read only those types from the
        // earliest change on. Nothing changed: no reads at all. This keeps far below Health Connect's read limits.
        val readable = HealthRecordMapper.allRecordClasses.filter { HealthPermission.getReadPermission(it) in granted }
        val typesKey = readable.mapNotNull { it.simpleName }.sorted().joinToString(",")
        var readPermissions = granted
        var windowStart = startTime
        var endTime = endTimeIn
        var newToken: String? = null
        var resumeKey: String? = null
        if (modeTag != "FULL") {
            val typesChanged = prefs.changesTypes.isNotBlank() && prefs.changesTypes != typesKey
            val scan = scanChanges(client, typesKey) // a passing error is thrown, so the old token is kept
            // After the scan, so every change it saw falls inside the window
            endTime = Instant.now()
            if (scan != null) {
                newToken = scan.token
                val changed = scan.types.map { HealthPermission.getReadPermission(it) }.toSet()
                readPermissions = granted.filter { it in changed }.toSet()
                windowStart = scan.earliest?.minus(Duration.ofHours(1))?.let { if (it.isAfter(endTime)) endTime else it } ?: endTime
                if (scan.deletions) {
                    // A deletion says only "something is gone": re-read the last days of every type so totals drop
                    readPermissions = granted
                    val recent = endTime.minus(OVERLAP)
                    if (recent.isBefore(windowStart)) windowStart = recent
                }
                // A long catch-up stopped part way last time (same starting token): carry on from where it got to
                resumeKey = prefs.changesToken
                if (prefs.changesResumeFor == resumeKey && prefs.changesResumeMs > windowStart.toEpochMilli()) {
                    windowStart = Instant.ofEpochMilli(prefs.changesResumeMs).minus(Duration.ofHours(1))
                }
            } else if (typesChanged) {
                // A newly allowed kind of data: read its last 30 days, not just the overlap
                val month = endTime.minus(Duration.ofDays(30))
                if (month.isBefore(windowStart)) windowStart = month
            }
        }
        if (modeTag != "FULL" && newToken == null) {
            // Taken before reading, so nothing written during the read is missed next time
            newToken = runCatching { client.getChangesToken(ChangesTokenRequest(readable.toSet())) }.getOrNull()
        }

        var totalFetched = 0
        var totalInserted = 0
        var totalUpdated = 0
        // 30-day blocks: Health Connect limits how many reads an app may make, and each block reads every type once
        val chunkDays = 30L
        // Chunk edges on whole hours, so buckets line up the same way on every run.
        var cursor = windowStart.truncatedTo(ChronoUnit.HOURS)
        var finalizeNote = ""

        try {
            while (cursor.isBefore(endTime)) {
                val next = cursor.plus(Duration.ofDays(chunkDays)).let {
                    if (it.isAfter(endTime)) endTime else it
                }

                onProgress("Reading ${fmtShortDate(cursor)} to ${fmtShortDate(next)}...")
                val rows = HealthRecordMapper.readAllGrantedRecords(
                    client = client,
                    grantedPermissions = readPermissions,
                    startTime = cursor,
                    endTime = next
                )

                totalFetched += rows.size

                if (rows.isNotEmpty()) {
                    val uploadResult = target.upload(rows) { sent, total ->
                        onProgress(
                            "Uploading ${fmtShortDate(cursor)} to ${fmtShortDate(next)}: $sent of $total rows..."
                        )
                    }
                    totalInserted += uploadResult.insertedCount
                    totalUpdated += uploadResult.updatedCount
                    if (uploadResult.insertedCount + uploadResult.updatedCount > 0) {
                        prefs.needsFinalize = true
                    }
                }

                // Chunk is safely on the sheet: remember it so a stopped run resumes from here.
                if (next.toEpochMilli() > prefs.syncedThroughMs) {
                    prefs.syncedThroughMs = next.toEpochMilli()
                }
                if (isFull) {
                    prefs.fullHistoryCursorMs = next.toEpochMilli()
                }
                if (resumeKey != null) {
                    prefs.changesResumeFor = resumeKey
                    prefs.changesResumeMs = next.toEpochMilli()
                }
                cursor = next
            }
            if (isFull) {
                prefs.fullHistoryCursorMs = 0L
            }

            if (prefs.needsFinalize || target.finalizeEveryRun) {
                onProgress("Updating the summary tabs in your sheet...")
                try {
                    target.finalize(onProgress)
                    prefs.needsFinalize = false
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    // Sign-in route: a failure here is a real failure (status turns red).
                    if (target.finalizeEveryRun) throw err
                    // Script route: data is already on the sheet; the summary is rebuilt on the next sync.
                    finalizeNote = " Summary tabs will update on the next sync."
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            val timeLabel = nowLabel()
            val errMsg = err.message ?: err.javaClass.simpleName
            prefs.lastSyncStatus = "[$modeTag] Failed at $timeLabel: $errMsg"
            prefs.appendSyncHistory("[$modeTag] $timeLabel: FAILED: $errMsg")
            throw err
        }

        val finishedAt = System.currentTimeMillis()
        val timeLabel = nowLabel(finishedAt)
        val counts = "$totalFetched read, $totalInserted new, $totalUpdated updated"
        val historyNote = if (historyLimited) " $HISTORY_LIMIT_MESSAGE" else ""
        val summaryMsg = "Synced at $timeLabel ($counts).$finalizeNote$historyNote"

        if (newToken != null) {
            prefs.changesToken = newToken
            prefs.changesResumeFor = ""
            prefs.changesTypes = typesKey
            if (endTime.toEpochMilli() > prefs.syncedThroughMs) prefs.syncedThroughMs = endTime.toEpochMilli()
        }
        prefs.lastSyncEpochMs = finishedAt
        prefs.lastSyncRowCount = totalFetched
        prefs.lastSyncStatus = summaryMsg
        prefs.appendSyncHistory("[$modeTag] $timeLabel: $counts" + if (historyLimited) " (last 30 days only)" else "")

        return SyncSummary(
            fetchedRows = totalFetched,
            newlyInsertedRows = totalInserted,
            message = summaryMsg,
            updatedRows = totalUpdated
        )
    }

    private class ChangeScan(val token: String, val types: Set<KClass<out Record>>, val earliest: Instant?, val deletions: Boolean)

    /** What changed since the saved token; null means "read the whole window" (no token, expired, types changed). */
    private suspend fun scanChanges(client: HealthConnectClient, typesKey: String): ChangeScan? {
        var token = prefs.changesToken
        if (token.isBlank() || prefs.syncedThroughMs == 0L || prefs.changesTypes != typesKey) return null
        val types = mutableSetOf<KClass<out Record>>()
        var earliest: Instant? = null
        var deletions = false
        return try {
            do {
                val r = client.getChanges(token)
                if (r.changesTokenExpired) return null
                for (c in r.changes) {
                    if (c !is UpsertionChange) {
                        deletions = true
                        continue
                    }
                    val rec = c.record
                    types += rec::class
                    // Every record has a public getStartTime() (interval) or getTime() (instant)
                    val t = runCatching { rec.javaClass.getMethod("getStartTime").invoke(rec) as Instant }
                        .recoverCatching { rec.javaClass.getMethod("getTime").invoke(rec) as Instant }
                        .getOrNull()
                    if (t != null && (earliest == null || t.isBefore(earliest))) earliest = t
                }
                token = r.nextChangesToken
            } while (r.hasMore)
            ChangeScan(token, types, earliest, deletions)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // Only a token Health Connect no longer accepts means "start over"; anything else is passing, and
            // falling back would skip the backlog the old token still holds
            if (e.message.orEmpty().contains("token", ignoreCase = true)) null else throw e
        }
    }

    private fun nowLabel(epochMs: Long = System.currentTimeMillis()): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(epochMs))

    private fun fmtShortDate(instant: Instant): String =
        DateTimeFormatter.ISO_LOCAL_DATE
            .withZone(ZoneId.systemDefault())
            .format(instant)

    companion object {
        private val syncMutex = Mutex()
        private val OVERLAP: Duration = Duration.ofDays(3)

        const val HISTORY_LIMIT_MESSAGE =
            "Only about the last 30 days could be read. To get older data, tap Grant All Health " +
                "Permissions and turn on \"Access past data\" (in Health Connect, under this app's " +
                "permissions), then run Full History again."

        /** True while any sync (screen or background) is running in this process. */
        fun isSyncRunning(): Boolean = syncMutex.isLocked
    }
}
