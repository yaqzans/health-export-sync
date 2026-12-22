package com.healthexport.sync.ui

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Turns the sheet's raw values ("7.2" "h/night", "23:10" "time") into what a person expects to read. */
object Format {
    /** A number and its unit, kept apart so the screen can draw the unit smaller. */
    data class Reading(val number: String, val unit: String) {
        val text get() = if (unit.isEmpty()) number else if (unit == "%") "$number%" else "$number $unit"
    }

    fun isClock(unit: String) = unit == "time" || unit == "clock"

    fun reading(raw: String, unit: String): Reading {
        if (raw.isBlank()) return Reading("No data", "")
        if (isClock(unit)) return Reading(clock(raw), "")
        val v = raw.toDoubleOrNull() ?: return Reading(raw, "")
        val u = unit.removeSuffix("/day").removeSuffix("/night")
        return when {
            u == "h" -> Reading(hours(v), "")
            u == "min" && v >= 60 -> Reading(hours(v / 60), "")
            u == "mL" && v >= 1000 -> Reading(number(v / 1000, 1), "L")
            u == "steps" || u == "kcal" || u == "mL" || u == "min" -> Reading(number(v, 0), u)
            u == "breaths/min" -> Reading(number(v, 1), "/min")
            u == "/100" -> Reading(number(v, 0), "/ 100")
            else -> Reading(number(v, 2), u)
        }
    }

    /** "8252 to 8695" -> "8,252 to 8,695 steps" */
    fun range(raw: String, unit: String): String {
        val parts = raw.split(" to ")
        if (parts.size != 2) return raw
        val a = reading(parts[0], unit)
        val b = reading(parts[1], unit)
        if (a.text == b.text) return "about ${a.text}"
        return if (a.unit == b.unit) "${a.number} to ${b.text}" else "${a.text} to ${b.text}"
    }

    /** 7.2 -> "7h 12m" */
    fun hours(h: Double): String {
        val total = Math.round(h * 60)
        return when {
            total < 60 -> "${total}m"
            total % 60 == 0L -> "${total / 60}h"
            else -> "${total / 60}h ${total % 60}m"
        }
    }

    /** "23:10" -> "11:10 pm" */
    fun clock(hhmm: String): String {
        val m = Regex("""^(\d{1,2}):(\d{2})""").find(hhmm) ?: return hhmm
        val h = m.groupValues[1].toInt()
        return "${if (h % 12 == 0) 12 else h % 12}:${m.groupValues[2]} ${if (h % 24 < 12) "am" else "pm"}"
    }

    /** Every 24-hour time inside a line of text, for the sync log. */
    fun clocksIn(text: String): String = Regex("""\b([01]\d|2[0-3]):[0-5]\d\b""").replace(text) { clock(it.value) }

    /** Clock times are charted as minutes after noon, so 11:50 pm and 12:10 am sit next to each other. */
    fun clockToAxis(hhmm: String): Double? {
        val m = Regex("""^(\d{1,2}):(\d{2})""").find(hhmm) ?: return null
        return ((m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() + 720) % 1440).toDouble()
    }

    /** A chart value back to text. */
    fun axis(v: Double, unit: String): String {
        if (!isClock(unit)) return reading(v.toString(), unit).text
        val t = (Math.round(v).toInt() + 720).mod(1440)
        return clock("%02d:%02d".format(Locale.US, t / 60, t % 60))
    }

    fun number(v: Double, maxDecimals: Int): String {
        val s = String.format(Locale.US, "%,.${maxDecimals}f", v)
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    fun day(date: String, today: LocalDate): String {
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
        return when (ChronoUnit.DAYS.between(d, today)) {
            0L -> "Today"
            1L -> "Yesterday"
            in 2L..6L -> d.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))
            else -> shortDay(d)
        }
    }

    fun shortDay(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))

    /** "type=RUNNING; title=Evening run" -> "Evening run"; "STRENGTH_TRAINING" -> "Strength training" */
    fun workoutName(raw: String): String {
        val fields = raw.split(";").map { it.trim() }.filter { it.contains("=") }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
        val name = fields["title"]?.takeIf { it.isNotBlank() } ?: fields["type"] ?: raw
        if (name.isBlank() || name.startsWith("ExerciseType_")) return "Workout"
        return if (name == name.uppercase() || name.contains('_')) {
            name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        } else name
    }
}
