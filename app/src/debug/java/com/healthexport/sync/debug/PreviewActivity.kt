package com.healthexport.sync.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import com.healthexport.sync.status.Light
import com.healthexport.sync.status.StatusView
import com.healthexport.sync.ui.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.sin
import kotlin.random.Random

/**
 * Test builds only: the Today and Trends screens filled with made-up numbers. Reads and writes nothing.
 * Extras: --es tab TRENDS, --es metric "Steps" (opens its detail), --ez dark true, --ez sparse true (a phone that only counts steps).
 */
class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = intent.getBooleanExtra("dark", false)
        val bars = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
        enableEdgeToEdge(bars, bars)
        super.onCreate(savedInstanceState)
        val model = DashboardModel.parse(demo(intent.getBooleanExtra("sparse", false)))!!
        setContent {
            AppTheme(dark = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    var tab by remember { mutableStateOf(Tab.valueOf(intent.getStringExtra("tab") ?: "TODAY")) }
                    var metric by remember { mutableStateOf(intent.getStringExtra("metric")) }
                    AppShell(tab, { tab = it }, StatusView(Light.GREEN, "Synced 5 min ago", "", null, null), true) {
                        when (tab) {
                            Tab.TODAY -> TodayTab(model)
                            Tab.TRENDS -> TrendsTab(model)
                            Tab.SYNC -> SourcesPanel(model) { }
                        }
                        MetricSheet(metric?.let { model.metric(it) }, LocalDate.now()) { metric = null }
                    }
                }
            }
        }
    }

    private fun demo(sparse: Boolean): String {
        val rnd = Random(7)
        val today = LocalDate.now()
        val head = listOf(
            "Date", "Status", "Steps", "Distance_km", "ActiveCalories_kcal", "Exercise_min", "Asleep_hrs", "Bedtime", "WakeTime",
            "DeepSleep_min", "REMSleep_min", "Awake_min", "RestingHR_bpm", "AvgHR_bpm", "HRV_ms", "SpO2_pct", "Weight_kg"
        )
        val daily = JSONArray().put(JSONArray(head))
        for (i in 0 until 90) {
            val steps = (if (i == 0) 5240 else (8200 + 2600 * sin(i / 3.0) + rnd.nextInt(-1500, 1500)).toInt())
            val sleep = 7.1 + 0.7 * sin(i / 5.0) + rnd.nextDouble(-0.4, 0.4)
            val row = mutableListOf<Any>(
                today.minusDays(i.toLong()).toString(), if (i == 0) "partial (today)" else "complete", steps, steps / 1350.0, steps / 21,
                if (i % 3 == 1) 40 else 0, sleep, listOf("23:20", "23:55", "00:15", "22:50")[i % 4], listOf("07:05", "07:20", "06:50")[i % 3],
                70 + rnd.nextInt(25), 85 + rnd.nextInt(30), 15 + rnd.nextInt(20), 57 + (2 * sin(i / 6.0)).toInt() + rnd.nextInt(3),
                71 + rnd.nextInt(5), 48 + rnd.nextInt(12), 96 + rnd.nextInt(3), if (i % 5 == 0) 72.0 + i / 60.0 else ""
            )
            if (sparse) for (k in 3 until row.size) row[k] = ""
            daily.put(JSONArray(row))
        }
        val y = today.minusDays(1).toString()
        fun cs(m: String, u: String, last: String, avg: String, range: String, status: String, now: String = "") =
            JSONArray(listOf(m, u, last, y, avg, avg, avg, avg, range, status, 30, now))
        val usual = "within your normal range"
        val state = JSONArray().put(
            JSONArray(
                listOf(
                    "Metric", "Unit", "Last_Full_Day", "Last_Full_Day_Date", "Avg_7d", "Avg_30d", "Avg_90d", "Avg_365d",
                    "Your_Normal_Range", "Status_This_Week", "Days_With_Data_30d", "Today_So_Far"
                )
            )
        )
        state.put(cs("Steps", "steps/day", "9120", "9340", "5100 to 11200", "UNUSUAL: higher than your normal (+14%, in the good direction)", "5240"))
        if (!sparse) {
            state.put(cs("Distance", "km/day", "6.75", "6.9", "3.8 to 8.3", usual, "3.88"))
            state.put(cs("Active calories", "kcal/day", "434", "445", "243 to 533", usual, "249"))
            state.put(cs("Logged exercise", "min/day", "40", "17", "0 to 40", usual))
            state.put(cs("Sleep", "h/night", "7.2", "6.9", "6.2 to 8.1", usual))
            state.put(cs("Bedtime", "time", "23:55", "23:48", "22:50 to 00:15", "UNUSUAL: later than your normal (24 min)"))
            state.put(cs("Wake time", "time", "07:05", "07:05", "06:50 to 07:20", usual))
            state.put(cs("Deep sleep", "min", "82", "80", "70 to 94", usual))
            state.put(cs("Resting heart rate", "bpm", "58", "60", "55 to 60", "UNUSUAL: higher than your normal (+5%, in the worse direction)"))
            state.put(cs("Average heart rate", "bpm", "72", "73", "71 to 75", usual))
            state.put(cs("HRV (RMSSD)", "ms", "52", "53.4", "48 to 59", usual))
            state.put(cs("Blood oxygen (SpO2)", "%", "97", "97.2", "96 to 98", usual))
            state.put(cs("Weight", "kg", "72.1", "72.1", "72 to 73.4", "too few recent days to judge"))
        }
        val workouts = JSONArray().put(JSONArray(listOf("Date", "Start", "Type", "Duration_min", "Avg_HR_bpm")))
        if (!sparse) for ((d, t) in listOf(1L to "type=RUNNING; title=Evening run", 4L to "STRENGTH_TRAINING", 7L to "Cycling", 10L to "Evening run")) {
            workouts.put(JSONArray(listOf(today.minusDays(d).toString(), "18:10", t, 40, 138)))
        }
        val sources = JSONArray().put(JSONArray(listOf("Tab", "Source", "Rows", "Days_Since_Last", "Last_Timed_Record")))
            .put(JSONArray(listOf("Activity", "com.xiaomi.wearable", 900, 0, "")))
        val start = JSONArray()
        if (!sparse) for (l in listOf("Personal patterns (last 6 months):", "  - When you exercised more, you tended to sleep longer that night. (r=0.41, 60 days)")) start.put(JSONArray(listOf(l)))
        return JSONObject().put("daily", daily).put("currentState", state).put("workouts", workouts).put("dataHealth", sources).put("startHere", start).toString()
    }
}
