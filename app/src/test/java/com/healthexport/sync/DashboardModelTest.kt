package com.healthexport.sync

import com.healthexport.sync.ui.DashboardModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardModelTest {
    private val csHead = listOf("Metric", "Unit", "Last_Full_Day", "Last_Full_Day_Date", "Avg_7d", "Avg_30d", "Avg_90d",
        "Avg_365d", "Your_Normal_Range", "Status_This_Week", "Days_With_Data_30d", "Today_So_Far")
    private val dhHead = listOf("Tab", "Source", "Rows", "Days_With_Data", "First_Date", "Last_Date", "Days_Since_Last", "Last_Timed_Record")

    private fun arr(vararg rows: List<Any?>) = JSONArray().also { a -> rows.forEach { a.put(JSONArray(it)) } }

    private fun cs(metric: String, unit: String = "", last: Any = 1, status: String = "normal", today: String = "") =
        listOf(metric, unit, last, "2026-03-14", 100, 100, 100, 100, "80 to 120", status, 30, today)

    private fun dh(tab: String, src: String, rows: Int, since: Any?, rec: String = "") =
        listOf(tab, src, rows, 30, "2026-01-01", "2026-03-14", since, rec)

    private fun json(
        currentState: List<List<Any?>> = emptyList(),
        daily: JSONArray = JSONArray(),
        dataHealth: JSONArray = JSONArray(),
        startHere: JSONArray = JSONArray(),
        workouts: JSONArray = JSONArray()
    ): String = JSONObject()
        .put("tz", "Asia/Dhaka").put("lastSyncAt", 1_773_577_800_000L)
        .put("currentState", JSONArray().put(JSONArray(csHead)).also { a -> currentState.forEach { a.put(JSONArray(it)) } })
        .put("daily", daily).put("weekly", JSONArray()).put("workouts", workouts).put("insights", JSONArray())
        .put("dataHealth", dataHealth).put("startHere", startHere).toString()

    private fun daily(head: List<String>, vararg rows: List<Any?>) =
        JSONArray().put(JSONArray(head)).also { a -> rows.forEach { a.put(JSONArray(it)) } }

    @Test fun garbageReturnsNull() {
        assertNull(DashboardModel.parse(null))
        assertNull(DashboardModel.parse(""))
        assertNull(DashboardModel.parse("   "))
        assertNull(DashboardModel.parse("not json"))
        assertNull(DashboardModel.parse("[1,2"))
    }

    @Test fun emptyObjectIsEmptyModel() {
        val m = DashboardModel.parse("{}")
        assertNotNull(m)
        assertTrue(m!!.isEmpty)
        assertTrue(m.hints.isEmpty())
        assertTrue(m.sources.isEmpty())
    }

    @Test fun stepsOnlyGivesHintsAndNoCrash() {
        val m = DashboardModel.parse(json(listOf(cs("Steps", "steps", 8000, today = "3000"))))!!
        assertFalse(m.isEmpty)
        assertEquals(1, m.metrics.size)
        assertTrue(m.hints.any { it.contains("sleep", true) })
        assertTrue(m.hints.any { it.contains("heart", true) })
        assertFalse(m.hints.any { it.contains("step", true) })
        assertEquals(listOf("Steps"), m.today.map { it.label })
        assertEquals("8000", m.metrics[0].lastDay)
    }

    @Test fun heartRateOnlyHintsSleepAndSteps() {
        val m = DashboardModel.parse(json(listOf(cs("Resting heart rate", "bpm", 58))))!!
        assertTrue(m.hints.any { it.contains("sleep", true) })
        assertTrue(m.hints.any { it.contains("step", true) })
        assertFalse(m.hints.any { it.contains("heart-rate", true) })
    }

    @Test fun sleepWithoutStages() {
        val m = DashboardModel.parse(json(listOf(cs("Sleep", "h", 7.5)),
            daily = daily(listOf("Date", "Status", "Asleep_hrs"),
                listOf("2026-03-14", "complete", 7.5), listOf("2026-03-13", "complete", 6.0), listOf("2026-03-12", "complete", 7.0))))!!
        assertFalse(m.hints.any { it.contains("sleep", true) })
        assertEquals(listOf(7.0, 6.0, 7.5), m.metrics[0].series)
        assertEquals("7.5", m.metrics[0].lastDay)
    }

    @Test fun noHintsWhenEverythingPresent() {
        val m = DashboardModel.parse(json(listOf(cs("Steps"), cs("Sleep"), cs("Resting heart rate"))))!!
        assertTrue(m.hints.isEmpty())
    }

    @Test fun chineseBrandSources() {
        val dhArr = arr(dhHead,
            dh("Steps", "com.xiaomi.wearable", 10, 0),
            dh("Sleep", "com.huawei.health", 10, 1),
            dh("Steps", "com.unknown.thing", 10, 2))
        val m = DashboardModel.parse(json(listOf(cs("Steps")), dataHealth = dhArr))!!
        val byPkg = m.sources.associateBy { it.pkg }
        assertEquals("Mi Fitness", byPkg["com.xiaomi.wearable"]!!.label)
        assertEquals("Huawei Health", byPkg["com.huawei.health"]!!.label)
        assertEquals("com.unknown.thing", byPkg["com.unknown.thing"]!!.label)
        assertEquals(3, m.sources.size)
    }

    @Test fun twoAppsWritingStepsSortedByFreshness() {
        val dhArr = arr(dhHead,
            dh("Steps", "com.google.android.apps.fitness", 10, 2, "2026-03-12 10:00"),
            dh("Steps", "com.xiaomi.wearable", 10, 0, "2026-03-14 09:00"))
        val m = DashboardModel.parse(json(listOf(cs("Steps")), dataHealth = dhArr))!!
        assertEquals(listOf("Mi Fitness", "Google Fit"), m.sources.map { it.label })
        assertEquals("2026-03-14 09:00", m.sources[0].lastRecord)
        assertEquals(listOf("Steps"), m.sources[0].kinds)
    }

    @Test fun sameSourceAcrossTabsIsMerged() {
        val dhArr = arr(dhHead, dh("Steps", "com.huawei.health", 5, 4), dh("Sleep", "com.huawei.health", 5, 1))
        val m = DashboardModel.parse(json(dataHealth = dhArr))!!
        assertEquals(1, m.sources.size)
        assertEquals(listOf("Steps", "Sleep"), m.sources[0].kinds)
        assertEquals(1, m.sources[0].daysSince)
    }

    @Test fun summaryLinesAreNotSources() {
        val dhArr = arr(dhHead,
            dh("Steps", "com.huawei.health", 5, 0),
            listOf("", "", "", "", "", "", "", ""),
            listOf("Last sync received", "2026-03-15 12:30", "", "", "", "", "", ""),
            listOf("Sources seen", "2", "", "", "", "", "", ""))
        val m = DashboardModel.parse(json(dataHealth = dhArr))!!
        assertEquals(listOf("com.huawei.health"), m.sources.map { it.pkg })
    }

    @Test fun staleSourceProducesHint() {
        val dhArr = arr(dhHead, dh("Steps", "com.huawei.health", 5, 3), dh("Sleep", "com.xiaomi.wearable", 5, 2))
        val m = DashboardModel.parse(json(listOf(cs("Steps"), cs("Sleep"), cs("Resting heart rate")), dataHealth = dhArr))!!
        val stale = m.hints.filter { it.contains("sent nothing") }
        assertEquals(1, stale.size)
        assertTrue(stale[0].startsWith("Huawei Health"))
        assertTrue(stale[0].contains("3 days"))
    }

    @Test fun staleHintWithDecimalDays() {
        val dhArr = arr(dhHead, dh("Steps", "com.huawei.health", 5, 5.0))
        val m = DashboardModel.parse(json(dataHealth = dhArr))!!
        assertEquals(5, m.sources[0].daysSince)
        assertTrue(m.hints.any { it.contains("5 days") })
    }

    @Test fun oldImportedAndPhoneSourcesDoNotNag() {
        val dhArr = arr(dhHead, dh("Steps", "com.casio.wac_app", 5, 98), dh("Steps", "takeout:Fitbit Air", 5, 17),
            dh("Steps", "com.android.healthconnect.phone.jde5e24", 5, 27), dh("Steps", "com.fitbit.FitbitMobile", 5, 0))
        val m = DashboardModel.parse(json(listOf(cs("Steps"), cs("Sleep"), cs("Resting heart rate")), dataHealth = dhArr))!!
        assertTrue(m.hints.toString(), m.hints.isEmpty())
        val by = m.sources.associateBy { it.pkg }
        assertEquals("Casio Watches", by["com.casio.wac_app"]!!.label)
        assertEquals("Fitbit Air (imported)", by["takeout:Fitbit Air"]!!.label)
        assertEquals("Phone's own step counter", by["com.android.healthconnect.phone.jde5e24"]!!.label)
        assertEquals(listOf("com.fitbit.FitbitMobile", "com.android.healthconnect.phone.jde5e24"), m.sources.filter { !it.inactive }.map { it.pkg })
        assertEquals("com.android.healthconnect.phone", by["com.android.healthconnect.phone.jde5e24"]!!.trustKey)
    }

    @Test fun unknownDaysSinceSortsLastNoHint() {
        val dhArr = arr(dhHead, dh("Steps", "a.b", 5, ""), dh("Steps", "c.d", 5, 1))
        val m = DashboardModel.parse(json(dataHealth = dhArr))!!
        assertEquals(listOf("c.d", "a.b"), m.sources.map { it.pkg })
        assertNull(m.sources[1].daysSince)
        assertTrue(m.hints.isEmpty())
    }

    @Test fun seriesOnlyCompleteDaysOldestFirst() {
        val d = daily(listOf("Date", "Status", "Steps"),
            listOf("2026-03-15", "partial (today)", 999),
            listOf("2026-03-14", "complete", 4000),
            listOf("2026-03-13", "complete", 3000),
            listOf("2026-03-12", "complete", 2000),
            listOf("2026-03-11", "complete", 1000))
        val m = DashboardModel.parse(json(listOf(cs("Steps")), daily = d))!!
        assertEquals(listOf(1000.0, 2000.0, 3000.0, 4000.0), m.metrics[0].series)
    }

    @Test fun seriesEmptyWithFewerThanThreeNumbers() {
        val two = daily(listOf("Date", "Status", "Steps"), listOf("2026-03-14", "complete", 1), listOf("2026-03-13", "complete", 2))
        assertTrue(DashboardModel.parse(json(listOf(cs("Steps")), daily = two))!!.metrics[0].series.isEmpty())
        val three = daily(listOf("Date", "Status", "Steps"), listOf("2026-03-14", "complete", 1), listOf("2026-03-13", "complete", 2), listOf("2026-03-12", "complete", 3))
        assertEquals(3, DashboardModel.parse(json(listOf(cs("Steps")), daily = three))!!.metrics[0].series.size)
    }

    @Test fun seriesSkipsBlankAndTextCells() {
        val d = daily(listOf("Date", "Status", "Steps"),
            listOf("2026-03-14", "complete", 1), listOf("2026-03-13", "complete", ""), listOf("2026-03-12", "complete", "n/a"),
            listOf("2026-03-11", "complete", 2))
        assertTrue(DashboardModel.parse(json(listOf(cs("Steps")), daily = d))!!.metrics[0].series.isEmpty())
    }

    @Test fun seriesCapsAt30Newest() {
        val rows = (0 until 40).map { listOf("d$it", "complete", it) }
        val d = daily(listOf("Date", "Status", "Steps"), *rows.toTypedArray())
        val s = DashboardModel.parse(json(listOf(cs("Steps")), daily = d))!!.metrics[0].series
        assertEquals(30, s.size)
        assertEquals(29.0, s.first(), 0.0) // oldest of the newest 30
        assertEquals(0.0, s.last(), 0.0)
    }

    @Test fun metricWithoutSeriesColumnHasEmptySeries() {
        val d = daily(listOf("Date", "Status", "Steps"), listOf("a", "complete", 1), listOf("b", "complete", 2), listOf("c", "complete", 3))
        assertTrue(DashboardModel.parse(json(listOf(cs("Bedtime")), daily = d))!!.metrics[0].series.isEmpty())
    }

    @Test fun unusualStatus() {
        val m = DashboardModel.parse(json(listOf(cs("Steps", status = "UNUSUAL (low)"), cs("Sleep", status = "normal"))))!!
        assertTrue(m.metrics[0].unusual)
        assertFalse(m.metrics[1].unusual)
    }

    @Test fun quickBriefStopsAtBlankLine() {
        val sh = arr(listOf("Intro"), listOf("QUICK BRIEF (last 7 days)"), listOf("Steps are up"), listOf("Sleep is steady"), listOf(""), listOf("Other text"))
        val m = DashboardModel.parse(json(startHere = sh))!!
        assertEquals(listOf("Steps are up", "Sleep is steady"), m.brief)
    }

    @Test fun noQuickBriefIsEmpty() {
        assertTrue(DashboardModel.parse(json(startHere = arr(listOf("hello"))))!!.brief.isEmpty())
    }

    @Test fun workoutsParsedAndCappedAtTen() {
        val head = listOf("Date", "Start", "Type", "Duration_min", "Avg_HR_bpm")
        val rows = (1..12).map { listOf("2026-03-$it", "07:00", "Run", 30, 140) }
        val w = JSONArray().put(JSONArray(head)).also { a -> rows.forEach { a.put(JSONArray(it)) } }
        val m = DashboardModel.parse(json(workouts = w))!!
        assertEquals(10, m.workouts.size)
        assertEquals("Run", m.workouts[0].type)
        assertEquals("30", m.workouts[0].minutes)
    }

    @Test fun lastSyncAtRead() {
        assertEquals(1_773_577_800_000L, DashboardModel.parse(json())!!.lastSyncAt)
    }

    @Test fun blankMetricRowsDropped() {
        val m = DashboardModel.parse(json(listOf(cs(""), cs("Steps"))))!!
        assertEquals(1, m.metrics.size)
    }
}
