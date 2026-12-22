package com.healthexport.sync

import com.healthexport.sync.google.SheetFullException
import com.healthexport.sync.google.SheetMissingException
import com.healthexport.sync.google.SignInNeededException
import com.healthexport.sync.status.Fix
import com.healthexport.sync.status.Light
import com.healthexport.sync.status.StatusFacts
import com.healthexport.sync.status.SyncProblem
import com.healthexport.sync.status.SyncProblemException
import com.healthexport.sync.status.SyncStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SyncStatusTest {
    private val H = 3_600_000L
    private val D = 24 * H
    private val now = 1_000 * D

    private fun facts(
        connected: Boolean = true,
        lastSuccessMs: Long = now - H,
        connectedSinceMs: Long = now - 30 * D,
        intervalHours: Long = 6,
        autoSync: Boolean = true,
        problem: SyncProblem? = null,
        detail: String = "",
        failures: Int = 0,
        restricted: Boolean = false,
        running: Boolean = false
    ) = StatusFacts(now, connected, "google", "me@x.com", lastSuccessMs, connectedSinceMs, intervalHours,
        autoSync, problem, detail, failures, restricted, running)

    @Test fun notConnectedIsGrey() {
        val v = SyncStatus.compute(facts(connected = false, problem = SyncProblem.SIGN_IN))
        assertEquals(Light.GREY, v.light)
        assertEquals(Fix.SIGN_IN, v.fix)
    }

    @Test fun redProblems() {
        val cases = listOf(
            SyncProblem.SIGN_IN to Fix.SIGN_IN,
            SyncProblem.SHEET_MISSING to Fix.SIGN_IN,
            SyncProblem.SHEET_FULL to Fix.SIGN_IN,
            SyncProblem.HC_UNAVAILABLE to Fix.INSTALL_HEALTH_CONNECT,
            SyncProblem.NO_PERMISSION to Fix.OPEN_PERMISSIONS
        )
        for ((p, fix) in cases) {
            val v = SyncStatus.compute(facts(problem = p))
            assertEquals(p.name, Light.RED, v.light)
            assertEquals(p.name, fix, v.fix)
        }
    }

    @Test fun noBackgroundIsAmber() {
        val v = SyncStatus.compute(facts(problem = SyncProblem.NO_BACKGROUND))
        assertEquals(Light.AMBER, v.light)
        assertEquals(Fix.OPEN_PERMISSIONS, v.fix)
    }

    @Test fun networkOneFailureIsGreenWithWarning() {
        val v = SyncStatus.compute(facts(problem = SyncProblem.NETWORK, detail = "timeout", failures = 1))
        assertEquals(Light.GREEN, v.light)
        assertTrue(v.detail.contains("timeout"))
    }

    /** No connection is never the user's fault: amber, and red only via the "sync stopped" age rule. */
    @Test fun networkThreeFailuresIsAmber() {
        val v = SyncStatus.compute(facts(problem = SyncProblem.NETWORK, detail = "timeout", failures = 3))
        assertEquals(Light.AMBER, v.light)
        assertEquals(Fix.SYNC_NOW, v.fix)
    }

    @Test fun otherThreeFailuresIsRed() {
        val v = SyncStatus.compute(facts(problem = SyncProblem.OTHER, detail = "boom", failures = 3))
        assertEquals(Light.RED, v.light)
        assertTrue(v.detail.contains("3"))
    }

    @Test fun networkTwoFailuresStillGreen() {
        assertEquals(Light.GREEN, SyncStatus.compute(facts(problem = SyncProblem.NETWORK, failures = 2)).light)
    }

    @Test fun lateAmberThreshold() {
        // interval 6h: amber when gap > 13h
        assertEquals(Light.GREEN, SyncStatus.compute(facts(lastSuccessMs = now - 13 * H)).light)
        val v = SyncStatus.compute(facts(lastSuccessMs = now - 13 * H - 1))
        assertEquals(Light.AMBER, v.light)
        assertEquals("Sync is late", v.title)
        assertEquals(Fix.SYNC_NOW, v.fix)
    }

    @Test fun lateAmberWithRestrictedOffersBatteryFix() {
        val v = SyncStatus.compute(facts(lastSuccessMs = now - 20 * H, restricted = true))
        assertEquals(Light.AMBER, v.light)
        assertEquals(Fix.BACKGROUND_SETTINGS, v.fix)
    }

    @Test fun lateRedThreshold() {
        // interval 6h: red when gap > max(72h, 24h) = 72h
        assertEquals(Light.AMBER, SyncStatus.compute(facts(lastSuccessMs = now - 72 * H)).light)
        val v = SyncStatus.compute(facts(lastSuccessMs = now - 72 * H - 1))
        assertEquals(Light.RED, v.light)
        assertEquals(Fix.BACKGROUND_SETTINGS, v.fix)
    }

    @Test fun lateRedThresholdUsesFourIntervalsWhenLonger() {
        // interval 48h: 4*interval = 192h > 72h
        assertEquals(Light.AMBER, SyncStatus.compute(facts(intervalHours = 48, lastSuccessMs = now - 192 * H)).light)
        assertEquals(Light.RED, SyncStatus.compute(facts(intervalHours = 48, lastSuccessMs = now - 192 * H - 1)).light)
    }

    @Test fun runningSuppressesLate() {
        val v = SyncStatus.compute(facts(lastSuccessMs = now - 10 * D, running = true))
        assertEquals(Light.GREEN, v.light)
        assertTrue(v.title.startsWith("Syncing"))
    }

    @Test fun autoSyncOffIsAmber() {
        val v = SyncStatus.compute(facts(autoSync = false))
        assertEquals(Light.AMBER, v.light)
        assertEquals(Fix.TURN_ON_AUTO_SYNC, v.fix)
    }

    @Test fun autoSyncOffNeverLateOrRedByGap() {
        val v = SyncStatus.compute(facts(autoSync = false, lastSuccessMs = now - 30 * D))
        assertEquals(Fix.TURN_ON_AUTO_SYNC, v.fix)
    }

    @Test fun backgroundRestrictedIsAmber() {
        val v = SyncStatus.compute(facts(restricted = true))
        assertEquals(Light.AMBER, v.light)
        assertEquals(Fix.BACKGROUND_SETTINGS, v.fix)
    }

    @Test fun firstSyncPendingIsGreen() {
        val v = SyncStatus.compute(facts(lastSuccessMs = 0, connectedSinceMs = now - 5 * 60_000L))
        assertEquals(Light.GREEN, v.light)
        assertTrue(v.title.contains("first sync"))
    }

    @Test fun firstSyncNeverHappenedForDaysIsRed() {
        val v = SyncStatus.compute(facts(lastSuccessMs = 0, connectedSinceMs = now - 5 * D))
        assertEquals(Light.RED, v.light)
        assertTrue(v.detail.contains("No sync yet"))
    }

    @Test fun normalIsGreenSyncedAgo() {
        val v = SyncStatus.compute(facts(lastSuccessMs = now - 2 * H))
        assertEquals(Light.GREEN, v.light)
        assertEquals("Synced 2 h ago", v.title)
        assertNull(v.fix)
    }

    @Test fun justNow() {
        assertEquals("Synced just now", SyncStatus.compute(facts(lastSuccessMs = now - 1000)).title)
    }

    @Test fun keyChangesWithLightAndTitle() {
        val a = SyncStatus.compute(facts()); val b = SyncStatus.compute(facts(autoSync = false))
        assertFalse(a.key == b.key)
    }

    @Test fun classifyExceptions() {
        assertEquals(SyncProblem.NETWORK, SyncStatus.classify(IOException("x")))
        assertEquals(SyncProblem.NO_BACKGROUND, SyncStatus.classify(SecurityException("x")))
        assertEquals(SyncProblem.SIGN_IN, SyncStatus.classify(SignInNeededException("x")))
        assertEquals(SyncProblem.SHEET_MISSING, SyncStatus.classify(SheetMissingException("x")))
        assertEquals(SyncProblem.SHEET_FULL, SyncStatus.classify(SheetFullException("x")))
        assertEquals(SyncProblem.HC_UNAVAILABLE, SyncStatus.classify(SyncProblemException(SyncProblem.HC_UNAVAILABLE, "x")))
        assertEquals(SyncProblem.SIGN_IN, SyncStatus.classify(Exception("HTTP 401 Unauthorized")))
        assertEquals(SyncProblem.SHEET_FULL, SyncStatus.classify(Exception("limit of 10 million cells")))
        assertEquals(SyncProblem.OTHER, SyncStatus.classify(Exception("boom")))
        assertEquals(SyncProblem.OTHER, SyncStatus.classify(RuntimeException()))
    }
}
