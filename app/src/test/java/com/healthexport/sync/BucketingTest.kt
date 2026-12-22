package com.healthexport.sync

import com.healthexport.sync.data.CumInterval
import com.healthexport.sync.data.HealthRow
import com.healthexport.sync.data.HrPoint
import com.healthexport.sync.data.bucketActivity
import com.healthexport.sync.data.bucketHeartRate
import com.healthexport.sync.data.sumWithOverlap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.random.Random

class BucketingTest {

    private val zone: ZoneId = ZoneId.of("Asia/Kolkata") // +05:30, so local hours are not UTC hours
    private val hourMs = 3600_000L
    private val minMs = 60_000L
    private val padMs = hourMs // same padding the mapper reads with

    // t1 is deliberately not on a 10 minute or an hour boundary.
    private val t0 = Instant.parse("2026-11-02T00:00:00Z").toEpochMilli()
    private val t1 = t0 + 24 * hourMs + 7 * minMs + 13_000L
    private val t2 = t1 + 24 * hourMs

    private val sources = listOf("com.watch.one", "com.phone.two")

    private fun hrPoints(): List<HrPoint> {
        val rnd = Random(42)
        val out = mutableListOf<HrPoint>()
        for (src in sources) {
            // Samples run past both edges so the edge filtering is exercised too.
            var t = t0 - 2 * hourMs
            while (t < t2 + 2 * hourMs) {
                out.add(HrPoint(t, 50L + rnd.nextLong(100), null, src))
                t += 5_000L + rnd.nextLong(120_000L)
            }
        }
        return out
    }

    private fun windowHr(all: List<HrPoint>, start: Long, end: Long): List<HealthRow> =
        bucketHeartRate(all.filter { it.timeMs >= start - padMs && it.timeMs < end + padMs }, start, end, zone)

    private fun nOf(row: HealthRow): Int = row.details.substringAfter("; n=").trim().toInt()

    @Test
    fun heartRateAdjacentWindowsAreDisjointAndComplete() {
        val all = hrPoints()
        val rows = windowHr(all, t0, t1) + windowHr(all, t1, t2)

        val ids = rows.map { it.id }
        assertEquals("bucket ids must not repeat across windows", ids.size, ids.toSet().size)

        val bucketMs = 600_000L
        val trueCounts = all
            .filter { Math.floorDiv(it.timeMs, bucketMs) * bucketMs in t0 until t2 }
            .groupingBy { "hr|600|${Math.floorDiv(it.timeMs, bucketMs)}|${it.source}" }
            .eachCount()

        assertEquals(trueCounts.values.sum(), rows.sumOf { nOf(it) })
        assertEquals(trueCounts.keys, ids.toSet())
        for (row in rows) {
            assertEquals("n for ${row.id}", trueCounts[row.id], nOf(row))
        }
        assertTrue(rows.none { it.id.startsWith("hr|live") })
    }

    @Test
    fun heartRateBucketIs600sForOldAndRecentSamples() {
        val now = Instant.now().toEpochMilli()
        val old = now - 100L * 24 * hourMs
        val recent = now - 24 * hourMs
        val points = listOf(
            HrPoint(old, 60, null, "src"),
            HrPoint(recent, 70, null, "src")
        )
        val rows = bucketHeartRate(points, old - hourMs, now, zone)
        assertEquals(2, rows.size)
        for (row in rows) {
            assertTrue(row.id, row.id.startsWith("hr|600|"))
            assertFalse(row.id.startsWith("hr|3600|"))
        }
        assertTrue(rows.any { it.id == "hr|600|${old / 600_000L}|src" })
        assertTrue(rows.any { it.id == "hr|600|${recent / 600_000L}|src" })
    }

    @Test
    fun noLiveHeartRateRowsForCurrentSamples() {
        val now = Instant.now().toEpochMilli()
        val points = (0 until 20).map { HrPoint(now - it * 30_000L, 80, null, "src") }
        val rows = bucketHeartRate(points, now - 2 * hourMs, now + 1, zone)
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.none { it.id.startsWith("hr|live") })
        assertEquals(20, rows.sumOf { nOf(it) })
    }

    private fun activity(): List<CumInterval> {
        val rnd = Random(7)
        val out = mutableListOf<CumInterval>()
        var n = 0
        for (src in sources) {
            // Short records start well inside [t0, t2) so every one of them belongs to some window.
            var t = t0 + hourMs
            while (t < t2 - 3 * hourMs) {
                val len = minMs + rnd.nextLong(30 * minMs)
                val offset = if (rnd.nextBoolean()) ZoneOffset.ofHoursMinutes(5, 30) else null
                out.add(CumInterval("raw${n++}", "Steps", "count", t, t + len, (1 + rnd.nextInt(500)).toDouble(), offset, src))
                t += len + rnd.nextLong(20 * minMs)
            }
        }
        // Long records keep their raw id; one starts in each window.
        out.add(CumInterval("long1", "Steps", "count", t0 + 3 * hourMs, t0 + 6 * hourMs, 1000.0, null, "com.phone.two"))
        out.add(CumInterval("long2", "Steps", "count", t1 + 2 * minMs, t1 + 5 * hourMs, 2000.0, null, "com.phone.two"))
        return out
    }

    private fun windowAct(all: List<CumInterval>, start: Long, end: Long): List<HealthRow> =
        bucketActivity(all.filter { it.endMs > start - padMs && it.startMs < end + padMs }, start, end, zone)

    @Test
    fun activityAdjacentWindowsAreDisjointAndComplete() {
        val all = activity()
        val rows = windowAct(all, t0, t1) + windowAct(all, t1, t2)

        val ids = rows.map { it.id }
        assertEquals("activity ids must not repeat across windows", ids.size, ids.toSet().size)

        val trueTotal = all.sumOf { it.value }
        assertEquals(trueTotal, rows.sumOf { it.value.toDouble() }, 0.0)

        // Each hour bucket holds exactly the records that start in that local hour.
        val trueByKey = all.filter { it.endMs - it.startMs <= 2 * hourMs }.groupBy { item ->
            val zdt = Instant.ofEpochMilli(item.startMs).atZone(item.offset ?: zone)
            "act|Steps|${zdt.toLocalDate()}|h${zdt.hour}|${item.source}"
        }.mapValues { (_, v) -> v.sumOf { it.value } }
        val bucketRows = rows.filter { it.id.startsWith("act|") }
        assertEquals(trueByKey.keys, bucketRows.map { it.id }.toSet())
        for (row in bucketRows) {
            assertEquals(row.id, trueByKey.getValue(row.id), row.value.toDouble(), 0.0)
        }
        assertEquals(1, rows.count { it.id == "long1" })
        assertEquals(1, rows.count { it.id == "long2" })
    }

    @Test
    fun activityBucketKeyedByLocalHourOfRecordOffset() {
        // 23:50 UTC is 05:20 next day at +05:30.
        val start = Instant.parse("2026-11-02T23:50:00Z").toEpochMilli()
        val item = CumInterval("x", "Steps", "count", start, start + 5 * minMs, 12.0, ZoneOffset.ofHoursMinutes(5, 30), "s")
        val rows = bucketActivity(listOf(item), start - hourMs, start + hourMs, ZoneId.of("UTC"))
        assertEquals(listOf("act|Steps|2026-11-03|h5|s"), rows.map { it.id })
        val bucketStart = Instant.ofEpochMilli(start).atZone(ZoneOffset.ofHoursMinutes(5, 30))
            .truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
        // Window that starts just after the bucket start must not emit it.
        assertTrue(bucketActivity(listOf(item), bucketStart + 1, start + hourMs, ZoneId.of("UTC")).isEmpty())
    }

    private fun iv(startMin: Long, endMin: Long, value: Double) =
        CumInterval("i", "Steps", "count", startMin * minMs, endMin * minMs, value, null, "s")

    @Test
    fun sumWithOverlapHandlesNestedAndOverlappingIntervals() {
        // Disjoint: plain sum.
        assertEquals(30.0, sumWithOverlap(listOf(iv(0, 10, 10.0), iv(10, 20, 20.0))), 1e-9)
        // Nested: the inner record is fully covered by the outer one.
        assertEquals(60.0, sumWithOverlap(listOf(iv(10, 20, 10.0), iv(0, 60, 60.0))), 1e-9)
        // Partial overlap: second record keeps the uncovered 2/3.
        assertEquals(50.0, sumWithOverlap(listOf(iv(0, 30, 30.0), iv(20, 50, 30.0))), 1e-9)
        // Two nested inside one outer, plus one sticking out by half.
        assertEquals(
            100.0 + 10.0,
            sumWithOverlap(listOf(iv(0, 100, 100.0), iv(10, 20, 5.0), iv(30, 40, 5.0), iv(90, 110, 20.0))),
            1e-9
        )
        // Zero length record counts in full.
        assertEquals(7.0, sumWithOverlap(listOf(iv(5, 5, 7.0))), 1e-9)
    }
}
