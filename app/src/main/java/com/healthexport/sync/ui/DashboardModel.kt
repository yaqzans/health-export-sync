package com.healthexport.sync.ui

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * The app's dashboard, read from the same summary tabs the sheet shows (engine/phone.js hesDashboard), so the two
 * never disagree. Nothing here knows about brands: a metric shows up only if some app wrote data for it.
 */
data class DayPoint(val date: LocalDate, val value: Double)

/** Which part of the app a metric belongs to. Anything unknown goes under OTHER, so new metrics still show. */
enum class Kind(val title: String) { ACTIVITY("Activity"), SLEEP("Sleep"), HEART("Heart and vitals"), BODY("Body and food"), OTHER("Other") }

/** This week against the person's own normal. */
enum class Trend { USUAL, BETTER, WORSE, CHANGED, LEARNING, NO_RECENT }

data class MetricCard(
    val label: String,
    val unit: String,
    val lastDay: String,
    val lastDate: String,
    val avg7: String,
    val normal: String,
    val status: String,
    val today: String,
    /** Last 30 complete days, oldest first; empty when the metric is not a plain number (e.g. bedtime). */
    val series: List<Double>,
    /** Up to 90 complete days, oldest first; clock times as minutes after noon (Format.clockToAxis). */
    val points: List<DayPoint> = emptyList(),
    val avg30: String = ""
) {
    val unusual get() = status.startsWith("UNUSUAL")
    val kind get() = KINDS[label] ?: Kind.OTHER
    val trend
        get() = when {
            unusual && status.contains("good direction") -> Trend.BETTER
            unusual && status.contains("worse direction") -> Trend.WORSE
            unusual -> Trend.CHANGED
            status.startsWith("within") -> Trend.USUAL
            status.startsWith("still learning") -> Trend.LEARNING
            else -> Trend.NO_RECENT
        }

    /** "UNUSUAL: higher than your normal (+12%, in the good direction)" -> "12% higher than usual" */
    val trendText: String
        get() = when (trend) {
            Trend.USUAL -> "Within your usual range"
            Trend.LEARNING -> "Learning your usual range"
            Trend.NO_RECENT -> "Not enough recent data"
            else -> {
                val word = Regex("""UNUSUAL:?\s*(\w+) than""").find(status)?.groupValues?.get(1) ?: "different"
                val amount = Regex("""\(([^,)]+)""").find(status)?.groupValues?.get(1)?.trim()?.trimStart('+', '-').orEmpty()
                if (word == "different") "Different from usual" else "$amount $word than usual".trim().replaceFirstChar { it.uppercase() }
            }
        }

    private companion object {
        val KINDS = buildMap {
            listOf("Steps", "Distance", "Active calories", "Total calories burned", "Logged exercise", "Active Zone Minutes").forEach { put(it, Kind.ACTIVITY) }
            listOf("Sleep", "Bedtime", "Wake time", "Sleep efficiency", "Sleep score", "Deep sleep", "REM sleep").forEach { put(it, Kind.SLEEP) }
            listOf(
                "Resting heart rate", "Average heart rate", "HRV (RMSSD)", "Blood oxygen (SpO2)", "Breathing rate (sleep)",
                "Skin temperature (night)", "Readiness score", "Stress management score"
            ).forEach { put(it, Kind.HEART) }
            listOf("Weight", "Body fat", "Food logged", "Water logged").forEach { put(it, Kind.BODY) }
        }
    }
}

/** The latest night with sleep data. Stage minutes are null when the watch does not record them. */
data class Night(
    val date: String, val hours: Double, val bedtime: String, val wake: String,
    val deepMin: Double?, val remMin: Double?, val awakeMin: Double?
) {
    val lightMin get() = if (deepMin == null && remMin == null) null else (hours * 60 - (deepMin ?: 0.0) - (remMin ?: 0.0)).coerceAtLeast(0.0)
}

data class SourceInfo(val label: String, val pkg: String, val kinds: List<String>, val daysSince: Int?, val lastRecord: String) {
    val imported get() = pkg.startsWith("takeout", true)
    val isPhone get() = pkg.startsWith(PHONE_PREFIX)
    /** Old imports, replaced phones and watches no longer worn. */
    val inactive get() = imported || (daysSince ?: 0) > 30
    /** What goes in Trust_first: every phone writes under its own long code, so they share one entry. */
    val trustKey get() = if (isPhone) PHONE_PREFIX else pkg

    companion object {
        const val PHONE_PREFIX = "com.android.healthconnect.phone"
    }
}

data class WorkoutRow(val date: String, val start: String, val type: String, val minutes: String, val avgHr: String)

data class DashboardModel(
    val lastSyncAt: Long,
    val metrics: List<MetricCard>,
    val brief: List<String>,
    val sources: List<SourceInfo>,
    val workouts: List<WorkoutRow>,
    val hints: List<String>,
    val night: Night? = null,
    /** Logged exercise over the last 7 full days; null when no app logs exercise. */
    val exerciseWeekMin: Double? = null,
    val patterns: List<String> = emptyList(),
    /** The sheet's LLM_Packet cell: everything an AI needs, as text. Blank until the first sync after an update. */
    val aiText: String = "",
    /** Apps to believe first when several record the same thing (My_Notes, Trust_first); empty = the one with the most data. */
    val trustFirst: List<String> = emptyList()
) {
    fun metric(label: String) = metrics.firstOrNull { it.label == label }
    val today get() = metrics.filter { it.today.isNotBlank() }
    val isEmpty get() = metrics.isEmpty()

    companion object {
        /** Current_State label -> Daily_Summary column, for the small 30-day charts. */
        private val SERIES_COLUMN = mapOf(
            "Steps" to "Steps", "Distance" to "Distance_km", "Active calories" to "ActiveCalories_kcal",
            "Total calories burned" to "TotalCalories_kcal", "Logged exercise" to "Exercise_min",
            "Active Zone Minutes" to "ActiveZone_min", "Sleep" to "Asleep_hrs", "Sleep efficiency" to "SleepEfficiency_pct",
            "Sleep score" to "SleepScore", "Deep sleep" to "DeepSleep_min", "REM sleep" to "REMSleep_min",
            "Resting heart rate" to "RestingHR_bpm", "Average heart rate" to "AvgHR_bpm", "HRV (RMSSD)" to "HRV_ms",
            "Blood oxygen (SpO2)" to "SpO2_pct", "Breathing rate (sleep)" to "BreathingRate",
            "Skin temperature (night)" to "SkinTemp_C", "Readiness score" to "Readiness",
            "Stress management score" to "StressScore", "Weight" to "Weight_kg", "Body fat" to "BodyFat_pct",
            "Food logged" to "Nutrition_kcal", "Water logged" to "Water_mL",
            "Watch wear (hours with HR data)" to "HR_Coverage_hrs"
        )

        private val CLOCK_COLUMN = mapOf("Bedtime" to "Bedtime", "Wake time" to "WakeTime")

        /** Friendly names for common Health Connect writers; anything else shows its package name. */
        private val SOURCE_NAMES = linkedMapOf(
            "com.google.android.apps.fitness" to "Google Fit",
            "com.google.android.apps.healthdata" to "Health Connect",
            "com.fitbit.FitbitMobile" to "Fitbit",
            "com.google.android.apps.wear" to "Pixel Watch",
            "com.sec.android.app.shealth" to "Samsung Health",
            "com.xiaomi.wearable" to "Mi Fitness",
            "com.mi.health" to "Mi Health",
            "com.xiaomi.hm.health" to "Zepp Life",
            "com.huami.watch.hmwatchmanager" to "Zepp (Amazfit)",
            "com.huawei.health" to "Huawei Health",
            "com.hihonor.health" to "Honor Health",
            "com.heytap.health" to "OPPO / OnePlus Health",
            "com.oneplus.health.international" to "OnePlus Health",
            "com.realme.wellbeing" to "realme Link",
            "com.vivo.health" to "vivo Health",
            "com.garmin.android.apps.connectmobile" to "Garmin Connect",
            "com.ouraring.oura" to "Oura",
            "com.withings.wiscale2" to "Withings",
            "fi.polar.polarflow" to "Polar Flow",
            "com.coros.coach" to "COROS",
            "com.suunto.connectivity" to "Suunto",
            "com.whoop.android" to "WHOOP",
            "com.strava" to "Strava",
            "com.myfitnesspal.android" to "MyFitnessPal",
            "com.haylou.fun" to "Haylou Fun",
            "com.yingsheng.hayloufun" to "Haylou Fun",
            "com.casio.wac_app" to "Casio Watches",
            "club.symmetry.application" to "Symmetry",
            "com.qcwireless.qcwatch" to "QWatch Pro",
            "com.yc.gloryfit" to "GloryFit",
            "com.veryfit.multi" to "VeryFit",
            "com.crrepa.band.dafit" to "Da Fit",
            "com.mobvoi.companion" to "Mobvoi Health"
        )

        fun sourceLabel(pkg: String): String = when {
            pkg == "com.healthexport.sync" -> "Sample data (test build)"
            pkg.startsWith(SourceInfo.PHONE_PREFIX, true) -> "Phone's own step counter"
            pkg.equals("takeout", true) -> "Any imported history"
            pkg.startsWith("takeout:", true) -> pkg.substring(8).removeSuffix(" Health Connect").trim().replaceFirstChar { it.uppercase() } + " (imported)"
            else -> SOURCE_NAMES[pkg] ?: pkg.ifBlank { "Unknown app" }
        }

        fun parse(json: String?, today: LocalDate = LocalDate.now()): DashboardModel? {
            if (json.isNullOrBlank()) return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val daily = table(o.optJSONArray("daily"))
            val metrics = table(o.optJSONArray("currentState")).map { r ->
                val label = r["Metric"].orEmpty()
                MetricCard(
                    label = label,
                    unit = r["Unit"].orEmpty(),
                    lastDay = r["Last_Full_Day"].orEmpty(),
                    lastDate = r["Last_Full_Day_Date"].orEmpty(),
                    avg7 = r["Avg_7d"].orEmpty(),
                    normal = r["Your_Normal_Range"].orEmpty(),
                    status = r["Status_This_Week"].orEmpty(),
                    today = r["Today_So_Far"].orEmpty(),
                    series = SERIES_COLUMN[label]?.let { col -> series(daily, col) } ?: emptyList(),
                    points = (SERIES_COLUMN[label] ?: CLOCK_COLUMN[label])?.let { col -> points(daily, col, label in CLOCK_COLUMN) } ?: emptyList(),
                    avg30 = r["Avg_30d"].orEmpty()
                )
            }.filter { it.label.isNotBlank() }

            val sources = mutableMapOf<String, MutableList<Map<String, String>>>()
            for (r in table(o.optJSONArray("dataHealth"))) {
                val tab = r["Tab"].orEmpty()
                val src = r["Source"].orEmpty()
                if (tab.isBlank() || src.isBlank() || r["Rows"].isNullOrBlank()) continue // the summary lines below the table
                sources.getOrPut(src) { mutableListOf() } += r
            }
            val sourceList = sources.map { (pkg, rows) ->
                SourceInfo(
                    label = sourceLabel(pkg),
                    pkg = pkg,
                    kinds = rows.mapNotNull { it["Tab"] }.distinct(),
                    daysSince = rows.mapNotNull { it["Days_Since_Last"]?.toDoubleOrNull()?.toInt() }.minOrNull(),
                    lastRecord = rows.mapNotNull { it["Last_Timed_Record"] }.filter { it.isNotBlank() }.maxOrNull().orEmpty()
                )
            }.sortedWith(compareBy({ it.daysSince ?: Int.MAX_VALUE }, { it.label }))

            val workouts = table(o.optJSONArray("workouts")).take(10).map {
                WorkoutRow(it["Date"].orEmpty(), it["Start"].orEmpty(), it["Type"].orEmpty(), it["Duration_min"].orEmpty(), it["Avg_HR_bpm"].orEmpty())
            }

            val hints = mutableListOf<String>()
            if (metrics.isNotEmpty()) {
                val labels = metrics.map { it.label }.toSet()
                if ("Sleep" !in labels) hints += "No sleep data from any app yet. If your watch or ring tracks sleep, allow its app to write to Health Connect."
                if (labels.none { it == "Resting heart rate" || it == "Average heart rate" }) hints += "No heart-rate data yet. A watch app has to share heart rate with Health Connect."
                if ("Steps" !in labels) hints += "No step data yet. Your phone's fitness app or your watch app can share steps with Health Connect."
            }
            sourceList.filter { (it.daysSince ?: 0) >= 3 && !it.inactive && !it.isPhone }.forEach {
                hints += "${it.label} has sent nothing for ${it.daysSince} days. Open it once so it syncs your watch."
            }

            return DashboardModel(
                lastSyncAt = o.optLong("lastSyncAt"),
                metrics = metrics,
                brief = brief(o.optJSONArray("startHere")),
                sources = sourceList,
                workouts = workouts,
                hints = hints,
                night = night(daily),
                exerciseWeekMin = metrics.firstOrNull { it.label == "Logged exercise" }?.points
                    ?.filter { it.date < today && it.date >= today.minusDays(7) }?.sumOf { it.value },
                patterns = patterns(o.optJSONArray("startHere")),
                aiText = o.optJSONArray("packet")?.optJSONArray(0)?.optString(0).orEmpty(),
                trustFirst = o.optJSONArray("trustFirst")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
            )
        }

        /** Rows as header -> text maps. */
        private fun table(a: JSONArray?): List<Map<String, String>> {
            if (a == null || a.length() < 2) return emptyList()
            val head = a.optJSONArray(0) ?: return emptyList()
            val out = ArrayList<Map<String, String>>()
            for (i in 1 until a.length()) {
                val row = a.optJSONArray(i) ?: continue
                val m = HashMap<String, String>()
                for (j in 0 until head.length()) m[head.optString(j)] = cell(row.opt(j))
                out += m
            }
            return out
        }

        private fun cell(v: Any?): String = when (v) {
            null, JSONObject.NULL -> ""
            is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
            else -> v.toString()
        }

        /** Daily_Summary is newest first; complete days only, oldest first for the chart. */
        private fun series(daily: List<Map<String, String>>, col: String): List<Double> =
            daily.filter { it["Status"] == "complete" }
                .take(30)
                .mapNotNull { it[col]?.toDoubleOrNull() }
                .reversed()
                .let { if (it.size >= 3) it else emptyList() }

        private fun points(daily: List<Map<String, String>>, col: String, clock: Boolean): List<DayPoint> =
            daily.filter { it["Status"] == "complete" }.mapNotNull { r ->
                val date = runCatching { LocalDate.parse(r["Date"].orEmpty()) }.getOrNull() ?: return@mapNotNull null
                val v = r[col].orEmpty().let { if (clock) Format.clockToAxis(it) else it.toDoubleOrNull() } ?: return@mapNotNull null
                DayPoint(date, v)
            }.sortedBy { it.date }

        /** Newest day with sleep, today included: last night's sleep belongs to the day you woke up. */
        private fun night(daily: List<Map<String, String>>): Night? {
            val r = daily.firstOrNull { (it["Asleep_hrs"]?.toDoubleOrNull() ?: 0.0) > 0 } ?: return null
            return Night(
                date = r["Date"].orEmpty(), hours = r["Asleep_hrs"]!!.toDouble(),
                bedtime = r["Bedtime"].orEmpty(), wake = r["WakeTime"].orEmpty(),
                deepMin = r["DeepSleep_min"]?.toDoubleOrNull(), remMin = r["REMSleep_min"]?.toDoubleOrNull(), awakeMin = r["Awake_min"]?.toDoubleOrNull()
            )
        }

        /** "  - When you slept more, ... (r=0.45, 20 days)" -> the sentence alone */
        private fun patterns(a: JSONArray?): List<String> {
            if (a == null) return emptyList()
            val lines = (0 until a.length()).map { a.optJSONArray(it)?.optString(0).orEmpty() }
            val start = lines.indexOfFirst { it.startsWith("Personal patterns") }
            if (start < 0) return emptyList()
            return lines.drop(start + 1).takeWhile { it.startsWith("  - ") }
                .map { it.removePrefix("  - ").replace(Regex("""\s*\(r=[^)]*\)"""), "").trim() }
        }

        /** The QUICK BRIEF block of START_HERE_for_AI: the lines after its heading, up to the first blank line. */
        private fun brief(a: JSONArray?): List<String> {
            if (a == null) return emptyList()
            val lines = (0 until a.length()).map { a.optJSONArray(it)?.optString(0).orEmpty() }
            val start = lines.indexOfFirst { it.startsWith("QUICK BRIEF") }
            if (start < 0) return emptyList()
            // Lines written for an AI ("Person: My_Notes is empty. Ask the user...", data coverage) are left out
            return lines.drop(start + 1).takeWhile { it.isNotBlank() }
                .filterNot { it.startsWith("Person:") || it.startsWith("Data covers") }
        }
    }
}
