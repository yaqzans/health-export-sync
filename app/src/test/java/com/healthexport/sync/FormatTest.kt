package com.healthexport.sync

import com.healthexport.sync.ui.DashboardModel
import com.healthexport.sync.ui.Format
import com.healthexport.sync.ui.Trend
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class FormatTest {
    private fun t(raw: String, unit: String) = Format.reading(raw, unit).text

    @Test fun readings() {
        assertEquals("8,435 steps", t("8435", "steps/day"))
        assertEquals("7h 12m", t("7.2", "h/night"))
        assertEquals("7h", t("7", "h/night"))
        assertEquals("8h", t("7.999", "h/night"))
        assertEquals("45 min", t("45", "min"))
        assertEquals("1h 20m", t("80", "min"))
        assertEquals("1.4 L", t("1400", "mL/day"))
        assertEquals("93.3%", t("93.3", "%"))
        assertEquals("72.3 kg", t("72.3", "kg"))
        assertEquals("No data", t("", "kg"))
        assertEquals("odd text", t("odd text", "kg"))
    }

    @Test fun clocks() {
        assertEquals("12:05 am", Format.clock("00:05"))
        assertEquals("12:00 pm", Format.clock("12:00"))
        assertEquals("11:10 pm", t("23:10", "time"))
        for (c in listOf("00:00", "11:59", "12:00", "23:59")) assertEquals(Format.clock(c), Format.axis(Format.clockToAxis(c)!!, "time"))
        assertEquals(20.0, Format.clockToAxis("00:10")!! - Format.clockToAxis("23:50")!!, 0.0)
        assertEquals("[AUTO] 2026-12-22 8:53 pm: 3 read", Format.clocksIn("[AUTO] 2026-12-22 20:53: 3 read"))
    }

    @Test fun ranges() {
        assertEquals("8,252 to 8,695 steps", Format.range("8252 to 8695", "steps/day"))
        assertEquals("55 min to 1h 10m", Format.range("55 to 70", "min"))
        assertEquals("about 7h", Format.range("7 to 7", "h/night"))
        assertEquals("", Format.range("", "kg"))
    }

    @Test fun workoutNames() {
        assertEquals("Evening run", Format.workoutName("type=RUNNING; title=Evening run"))
        assertEquals("Strength training", Format.workoutName("STRENGTH_TRAINING"))
        assertEquals("Workout", Format.workoutName("ExerciseType_99"))
        assertEquals("Yoga", Format.workoutName("Yoga"))
    }

    private fun model(status: String): DashboardModel {
        val state = JSONArray().put(JSONArray(listOf("Metric", "Unit", "Avg_7d", "Status_This_Week")))
            .put(JSONArray(listOf("Logged exercise", "min/day", "20", status)))
        val daily = JSONArray().put(JSONArray(listOf("Date", "Status", "Exercise_min", "Asleep_hrs", "Bedtime", "DeepSleep_min")))
        // Today is partial; 8 full days before it with 10 minutes each
        daily.put(JSONArray(listOf("2026-03-15", "partial (today)", 99, 7.5, "23:10", 60)))
        for (i in 1..8) daily.put(JSONArray(listOf(LocalDate.of(2026, 3, 15).minusDays(i.toLong()).toString(), "complete", 10, 6, "23:00", "")))
        val start = JSONArray().put(JSONArray(listOf("Personal patterns (x):"))).put(JSONArray(listOf("  - A goes with B. (r=0.45, 20 days)"))).put(JSONArray(listOf("Other")))
        return DashboardModel.parse(JSONObject().put("currentState", state).put("daily", daily).put("startHere", start).toString(), LocalDate.of(2026, 3, 15))!!
    }

    @Test fun weekNightAndPatterns() {
        val m = model("within your normal range")
        assertEquals(70.0, m.exerciseWeekMin!!, 0.0)
        assertEquals("2026-03-15", m.night!!.date)
        assertEquals(390.0, m.night!!.lightMin!!, 0.0)
        assertEquals(listOf("A goes with B."), m.patterns)
        assertEquals(8, m.metrics[0].points.size)
        assertEquals(LocalDate.of(2026, 3, 14), m.metrics[0].points.last().date)
    }

    @Test fun trendWording() {
        fun one(s: String) = model(s).metrics[0]
        assertEquals("12% higher than usual", one("UNUSUAL: higher than your normal (+12%, in the good direction)").trendText)
        assertEquals(Trend.BETTER, one("UNUSUAL: higher than your normal (+12%, in the good direction)").trend)
        assertEquals("8% lower than usual", one("UNUSUAL: lower than your normal (-8%, in the worse direction)").trendText)
        assertEquals("24 min later than usual", one("UNUSUAL: later than your normal (24 min)").trendText)
        assertEquals(Trend.CHANGED, one("UNUSUAL: later than your normal (24 min)").trend)
        assertEquals(Trend.LEARNING, one("still learning your normal (need ~3 weeks of history)").trend)
        assertEquals(Trend.NO_RECENT, one("no data in the last 7 days").trend)
    }

    @Test fun nothingInNothingOut() {
        val m = DashboardModel.parse("{}")!!
        assertNull(m.night)
        assertNull(m.exerciseWeekMin)
    }
}
