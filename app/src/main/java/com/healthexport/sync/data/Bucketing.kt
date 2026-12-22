package com.healthexport.sync.data

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

// Pure bucketing logic, kept free of Health Connect types so it can be unit tested on the JVM.

internal const val HR_BUCKET_SEC = 600L
internal const val MAX_BUCKETED_ACTIVITY_MS = 2L * 3600_000L

internal data class HrPoint(
    val timeMs: Long,
    val bpm: Long,
    val offset: ZoneOffset?,
    val source: String
)

internal data class CumInterval(
    val id: String,
    val metric: String,
    val unit: String,
    val startMs: Long,
    val endMs: Long,
    val value: Double,
    val offset: ZoneOffset?,
    val source: String
)

private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
private val isoFormatter: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

/**
 * Heart rate samples go into fixed 600 s UTC buckets per source. A bucket is emitted only when its start
 * instant lies in [startMs, endMs), so adjacent windows never emit the same bucket twice.
 */
internal fun bucketHeartRate(
    points: List<HrPoint>,
    startMs: Long,
    endMs: Long,
    zone: ZoneId
): List<HealthRow> {
    val bucketMs = HR_BUCKET_SEC * 1000L
    val grouped = points.groupBy { p -> Pair(p.source, Math.floorDiv(p.timeMs, bucketMs)) }
    val out = mutableListOf<HealthRow>()
    for ((key, group) in grouped.entries.sortedBy { it.key.second }) {
        val (source, idx) = key
        val bucketStart = idx * bucketMs
        if (bucketStart < startMs || bucketStart >= endMs) continue
        val start = Instant.ofEpochMilli(group.minOf { it.timeMs })
        val end = Instant.ofEpochMilli(group.maxOf { it.timeMs })
        val offset = group.first().offset
        val avg = group.map { it.bpm }.average().roundToInt()
        out.add(
            HealthRow(
                id = "hr|$HR_BUCKET_SEC|$idx|$source",
                category = "Vitals",
                date = fmtDateIn(start, offset, zone),
                startTime = fmtInstantIn(start, offset, zone),
                endTime = fmtInstantIn(end, offset, zone),
                metric = "HeartRate",
                value = avg.toString(),
                unit = "bpm",
                details = "min=${group.minOf { it.bpm }}; max=${group.maxOf { it.bpm }}; n=${group.size}",
                source = source
            )
        )
    }
    return out
}

/**
 * Cumulative activity (steps, distance, calories). Records of 2 h or shorter are summed into local-hour
 * buckets keyed by the record's start hour (record offset, else [zone]). A bucket is emitted only when the
 * start instant of its local hour lies in [startMs, endMs). Longer records keep their raw id and are emitted
 * only when the record starts in [startMs, endMs).
 */
internal fun bucketActivity(
    intervals: List<CumInterval>,
    startMs: Long,
    endMs: Long,
    zone: ZoneId
): List<HealthRow> {
    val out = mutableListOf<HealthRow>()
    val short = mutableListOf<CumInterval>()

    for (item in intervals) {
        if (item.endMs - item.startMs > MAX_BUCKETED_ACTIVITY_MS) {
            if (item.startMs < startMs || item.startMs >= endMs) continue
            val start = Instant.ofEpochMilli(item.startMs)
            val end = Instant.ofEpochMilli(item.endMs)
            out.add(
                HealthRow(
                    id = item.id,
                    category = "Activity",
                    date = fmtDateIn(start, item.offset, zone),
                    startTime = fmtInstantIn(start, item.offset, zone),
                    endTime = fmtInstantIn(end, item.offset, zone),
                    metric = item.metric,
                    value = fmtActivityValue(item.metric, item.value),
                    unit = item.unit,
                    details = "",
                    source = item.source
                )
            )
        } else {
            short.add(item)
        }
    }

    data class HourKey(val source: String, val metric: String, val unit: String, val date: String, val hour: Int)

    val buckets = short.groupBy { item ->
        val zdt = Instant.ofEpochMilli(item.startMs).atZone(item.offset ?: zone)
        HourKey(item.source, item.metric, item.unit, dateFormatter.format(zdt.toLocalDate()), zdt.hour)
    }

    for ((key, list) in buckets) {
        val bucketStartMs = list.minOf { item ->
            Instant.ofEpochMilli(item.startMs).atZone(item.offset ?: zone)
                .truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
        }
        if (bucketStartMs < startMs || bucketStartMs >= endMs) continue
        val total = sumWithOverlap(list)
        if (total <= 0.0) continue
        val start = Instant.ofEpochMilli(list.minOf { it.startMs })
        val end = Instant.ofEpochMilli(list.maxOf { it.endMs })
        val offset = list.first().offset
        out.add(
            HealthRow(
                id = "act|${key.metric}|${key.date}|h${key.hour}|${key.source}",
                category = "Activity",
                date = key.date,
                startTime = fmtInstantIn(start, offset, zone),
                endTime = fmtInstantIn(end, offset, zone),
                metric = key.metric,
                value = fmtActivityValue(key.metric, total),
                unit = key.unit,
                details = "n=${list.size}",
                source = key.source
            )
        )
    }
    return out
}

/**
 * Sums interval values, discounting the part of each interval already covered by a longer one
 * (longest first), so nested or overlapping records from one source are not double counted.
 */
internal fun sumWithOverlap(records: List<CumInterval>): Double {
    val sorted = records.sortedByDescending { (it.endMs - it.startMs).coerceAtLeast(0L) }
    val covered = mutableListOf<LongArray>()
    var sum = 0.0
    for (r in sorted) {
        val dur = r.endMs - r.startMs
        val factor = if (dur <= 0L) {
            1.0
        } else {
            var overlap = 0L
            for (c in covered) {
                val ov = minOf(r.endMs, c[1]) - maxOf(r.startMs, c[0])
                if (ov > 0L) overlap += ov
            }
            (1.0 - overlap.toDouble() / dur.toDouble()).coerceAtLeast(0.0)
        }
        sum += r.value * factor
        if (dur > 0L) {
            addInterval(covered, r.startMs, r.endMs)
        }
    }
    return sum
}

private fun addInterval(list: MutableList<LongArray>, start: Long, end: Long) {
    var s = start
    var e = end
    for (i in list.indices.reversed()) {
        val c = list[i]
        if (c[0] <= e && c[1] >= s) {
            s = minOf(s, c[0])
            e = maxOf(e, c[1])
            list.removeAt(i)
        }
    }
    list.add(longArrayOf(s, e))
}

private fun fmtActivityValue(metric: String, v: Double): String =
    if (metric == "Steps") v.roundToInt().toString()
    else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

internal fun fmtInstantIn(instant: Instant, offset: ZoneOffset?, zone: ZoneId): String =
    isoFormatter.format(instant.atZone(offset ?: zone))

internal fun fmtDateIn(instant: Instant, offset: ZoneOffset?, zone: ZoneId): String =
    dateFormatter.format(instant.atZone(offset ?: zone).toLocalDate())
