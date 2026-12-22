package com.healthexport.sync.data

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/**
 * Test builds only (the write permissions exist only in the debug manifest): writes [days] days of made-up but
 * realistic records, so the whole pipeline can be checked on a phone without a watch. Fixed client ids, so
 * running it twice replaces instead of doubling.
 */
object SampleData {
    val writePermissions = setOf(
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(RestingHeartRateRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(WeightRecord::class),
        HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class)
    )

    suspend fun write(client: HealthConnectClient, days: Int = 21): Int {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val records = mutableListOf<Record>()
        for (d in days downTo 0) {
            val date = today.minusDays(d.toLong())
            val rnd = Random(date.toEpochDay())
            val mid = date.atStartOfDay(zone)
            val off = mid.offset
            fun meta(kind: String, i: Int = 0) = Metadata(clientRecordId = "sample-$kind-$date-$i")
            val lastHour = if (d == 0) java.time.LocalTime.now(zone).hour else 22
            for (h in 7 until lastHour) {
                val s = mid.plusHours(h.toLong()).toInstant()
                records += StepsRecord(s, off, s.plus(Duration.ofHours(1)), off, 200L + rnd.nextLong(700), meta("steps", h))
                records += ActiveCaloriesBurnedRecord(s, off, s.plus(Duration.ofHours(1)), off,
                    Energy.kilocalories(15.0 + rnd.nextInt(25)), meta("kcal", h))
            }
            // heart rate: one record per hour with a sample every 5 minutes
            for (h in 0 until if (d == 0) java.time.LocalTime.now(zone).hour else 24) {
                val s = mid.plusHours(h.toLong()).toInstant()
                val base = if (h < 7) 56 else if (h in 17..18 && d % 2 == 0) 125 else 72
                val samples = (0 until 12).map { HeartRateRecord.Sample(s.plus(Duration.ofMinutes(5L * it)), (base + rnd.nextInt(-6, 9)).toLong()) }
                records += HeartRateRecord(s, off, s.plus(Duration.ofMinutes(59)), off, samples, meta("hr", h))
            }
            if (d > 0) {
                val bed = mid.minusMinutes(50L + rnd.nextInt(60)).toInstant()
                val wake = mid.plusMinutes(390L + rnd.nextInt(60)).toInstant()
                val stages = mutableListOf<SleepSessionRecord.Stage>()
                var t = bed
                var k = 0
                while (t.isBefore(wake)) {
                    val len = Duration.ofMinutes(20L + rnd.nextInt(40))
                    val end = minOf(t.plus(len), wake)
                    val type = listOf(SleepSessionRecord.STAGE_TYPE_LIGHT, SleepSessionRecord.STAGE_TYPE_DEEP,
                        SleepSessionRecord.STAGE_TYPE_LIGHT, SleepSessionRecord.STAGE_TYPE_REM, SleepSessionRecord.STAGE_TYPE_AWAKE)[k++ % 5]
                    stages += SleepSessionRecord.Stage(t, end, type)
                    t = end
                }
                records += SleepSessionRecord(bed, off, wake, off, "Sleep", null, stages, meta("sleep"))
                records += RestingHeartRateRecord(mid.plusHours(8).toInstant(), off, (54 + rnd.nextInt(6)).toLong(), meta("rhr"))
                if (d % 2 == 0) {
                    val s = mid.plusHours(17).toInstant()
                    records += ExerciseSessionRecord(s, off, s.plus(Duration.ofMinutes(40L + rnd.nextInt(20))), off,
                        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, "Evening run", null, meta("run"))
                }
                if (d % 3 == 0) records += WeightRecord(mid.plusHours(7).toInstant(), off, Mass.kilograms(72.0 - d * 0.03), meta("weight"))
            }
        }
        records.chunked(500).forEach { client.insertRecords(it) }
        return records.size
    }
}
