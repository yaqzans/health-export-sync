package com.healthexport.sync.engine

import java.time.Instant
import java.time.ZoneId

/**
 * UTC offsets of one time zone as a JSON object for engine/sheet-mock.js (tableZones):
 * {"base": offsetMinutes, "starts": [epochMs...], "offsets": [minutes...]}.
 * QuickJS has no Intl, so the app hands the script its zone rules from java.time.
 */
object TzTable {
    fun json(zone: ZoneId, fromMs: Long, toMs: Long): String {
        val rules = zone.rules
        val base = rules.getOffset(Instant.ofEpochMilli(fromMs)).totalSeconds / 60
        val starts = StringBuilder()
        val offsets = StringBuilder()
        var t = rules.nextTransition(Instant.ofEpochMilli(fromMs))
        while (t != null && t.instant.toEpochMilli() <= toMs) {
            if (starts.isNotEmpty()) {
                starts.append(',')
                offsets.append(',')
            }
            starts.append(t.instant.toEpochMilli())
            offsets.append(t.offsetAfter.totalSeconds / 60)
            t = rules.nextTransition(t.instant)
        }
        return "{\"base\":$base,\"starts\":[$starts],\"offsets\":[$offsets]}"
    }

    /** {"<zone id>": table} covering 1990 to ten years from now. */
    fun zonesJson(zone: ZoneId, nowMs: Long = System.currentTimeMillis()): String {
        val from = 631152000000L // 1990-01-01
        val to = nowMs + 10L * 365 * 86400000L
        return "{${quote(zone.id)}:${json(zone, from, to)}}"
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
