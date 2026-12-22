package com.healthexport.sync.data

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.reflect.KClass

object HealthRecordMapper {

    // Health Connect does not document whether a range read returns records that only partly overlap it,
    // so read 3 h either side: any bucketed record (2 h or shorter) that touches the window is fully read.
    private val READ_PADDING: Duration = Duration.ofHours(3)

    /** Safety net: 200 pages of 5000 records per type and window is far beyond any real phone. */
    private const val MAX_PAGES = 200

    val allRecordClasses: List<KClass<out Record>> = listOf(
        // Activity
        StepsRecord::class,
        DistanceRecord::class,
        ActiveCaloriesBurnedRecord::class,
        TotalCaloriesBurnedRecord::class,
        ExerciseSessionRecord::class,
        ElevationGainedRecord::class,
        FloorsClimbedRecord::class,
        PowerRecord::class,
        SpeedRecord::class,
        Vo2MaxRecord::class,
        WheelchairPushesRecord::class,
        // Body Measurements
        WeightRecord::class,
        HeightRecord::class,
        BodyFatRecord::class,
        BoneMassRecord::class,
        LeanBodyMassRecord::class,
        BasalMetabolicRateRecord::class,
        BodyWaterMassRecord::class,
        // Sleep
        SleepSessionRecord::class,
        // Vitals
        HeartRateRecord::class,
        RestingHeartRateRecord::class,
        HeartRateVariabilityRmssdRecord::class,
        BloodPressureRecord::class,
        BloodGlucoseRecord::class,
        BodyTemperatureRecord::class,
        BasalBodyTemperatureRecord::class,
        OxygenSaturationRecord::class,
        RespiratoryRateRecord::class,
        // Nutrition
        NutritionRecord::class,
        HydrationRecord::class,
        // Cycle Tracking
        MenstruationPeriodRecord::class,
        MenstruationFlowRecord::class,
        OvulationTestRecord::class,
        CervicalMucusRecord::class,
        IntermenstrualBleedingRecord::class,
        SexualActivityRecord::class
    )

    val allReadPermissions: Set<String> = allRecordClasses
        .map { HealthPermission.getReadPermission(it) }
        .toSet()

    /**
     * Reads [startTime, endTime) with 3 h padding on both sides. Buckets are emitted only when their start
     * instant lies in [startTime, endTime); raw records only when they start in it. So adjacent windows never
     * emit the same row twice, and every emitted bucket is complete as of read time.
     */
    suspend fun readAllGrantedRecords(
        client: HealthConnectClient,
        grantedPermissions: Set<String>,
        startTime: Instant,
        endTime: Instant
    ): List<HealthRow> {
        val rows = mutableListOf<HealthRow>()
        val hrPoints = mutableListOf<HrPoint>()
        val cumIntervals = mutableListOf<CumInterval>()
        val filter = TimeRangeFilter.between(
            startTime.minus(READ_PADDING),
            endTime.plus(READ_PADDING)
        )
        val startMs = startTime.toEpochMilli()
        val endMs = endTime.toEpochMilli()

        for (kClass in allRecordClasses) {
            val perm = HealthPermission.getReadPermission(kClass)
            if (perm !in grantedPermissions) continue
            readPaginated(client, kClass, filter, startMs, endMs, rows, hrPoints, cumIntervals)
        }

        val zone = ZoneId.systemDefault()
        rows.addAll(bucketHeartRate(hrPoints, startMs, endMs, zone))
        rows.addAll(bucketActivity(cumIntervals, startMs, endMs, zone))

        return rows
    }

    // Start instant of a mapped row (startTime is always the record's start or time, ISO with offset).
    private fun rowStartMs(row: HealthRow): Long? =
        runCatching { OffsetDateTime.parse(row.startTime).toInstant().toEpochMilli() }.getOrNull()

    private suspend fun <T : Record> readPaginated(
        client: HealthConnectClient,
        recordType: KClass<T>,
        filter: TimeRangeFilter,
        startMs: Long,
        endMs: Long,
        out: MutableList<HealthRow>,
        hrPoints: MutableList<HrPoint>,
        cumIntervals: MutableList<CumInterval>
    ) {
        var pageToken: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = filter,
                    pageSize = 5000,
                    pageToken = pageToken
                )
            )
            for (record in response.records) {
                when (record) {
                    is HeartRateRecord -> {
                        val src = record.metadata.dataOrigin.packageName
                        for (s in record.samples) {
                            hrPoints.add(
                                HrPoint(
                                    timeMs = s.time.toEpochMilli(),
                                    bpm = s.beatsPerMinute,
                                    offset = record.startZoneOffset,
                                    source = src
                                )
                            )
                        }
                    }
                    is StepsRecord -> cumIntervals.add(
                        CumInterval(
                            id = record.metadata.id,
                            metric = "Steps",
                            unit = "count",
                            startMs = record.startTime.toEpochMilli(),
                            endMs = record.endTime.toEpochMilli(),
                            value = record.count.toDouble(),
                            offset = record.startZoneOffset,
                            source = record.metadata.dataOrigin.packageName
                        )
                    )
                    is DistanceRecord -> cumIntervals.add(
                        CumInterval(
                            id = record.metadata.id,
                            metric = "Distance",
                            unit = "m",
                            startMs = record.startTime.toEpochMilli(),
                            endMs = record.endTime.toEpochMilli(),
                            value = record.distance.inMeters,
                            offset = record.startZoneOffset,
                            source = record.metadata.dataOrigin.packageName
                        )
                    )
                    is ActiveCaloriesBurnedRecord -> cumIntervals.add(
                        CumInterval(
                            id = record.metadata.id,
                            metric = "ActiveCalories",
                            unit = "kcal",
                            startMs = record.startTime.toEpochMilli(),
                            endMs = record.endTime.toEpochMilli(),
                            value = record.energy.inKilocalories,
                            offset = record.startZoneOffset,
                            source = record.metadata.dataOrigin.packageName
                        )
                    )
                    is TotalCaloriesBurnedRecord -> cumIntervals.add(
                        CumInterval(
                            id = record.metadata.id,
                            metric = "TotalCalories",
                            unit = "kcal",
                            startMs = record.startTime.toEpochMilli(),
                            endMs = record.endTime.toEpochMilli(),
                            value = record.energy.inKilocalories,
                            offset = record.startZoneOffset,
                            source = record.metadata.dataOrigin.packageName
                        )
                    )
                    else -> {
                        mapRecord(record)?.let { row ->
                            val rowStart = rowStartMs(row)
                            if (rowStart == null || (rowStart >= startMs && rowStart < endMs)) {
                                out.add(row)
                            }
                        }
                    }
                }
            }
            // Health Connect may return "" (not null) on the last page: treat both as done, or the first page
            // is read again forever and the app burns its whole read allowance.
            pageToken = response.pageToken?.takeIf { it.isNotEmpty() }
            pages++
        } while (pageToken != null && pages < MAX_PAGES)
    }

    private fun fmtInstant(instant: Instant, offset: ZoneOffset?): String =
        fmtInstantIn(instant, offset, ZoneId.systemDefault())

    private fun fmtDate(instant: Instant, offset: ZoneOffset?): String =
        fmtDateIn(instant, offset, ZoneId.systemDefault())

    private fun fmtDouble(v: Double): String =
        String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

    private fun mapRecord(record: Record): HealthRow? {
        val id = record.metadata.id
        val source = record.metadata.dataOrigin.packageName

        return when (record) {
            // --- Activity ---
            is StepsRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "Steps",
                value = record.count.toString(),
                unit = "count",
                details = "",
                source = source
            )
            is DistanceRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "Distance",
                value = fmtDouble(record.distance.inMeters),
                unit = "m",
                details = "",
                source = source
            )
            is ActiveCaloriesBurnedRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "ActiveCalories",
                value = fmtDouble(record.energy.inKilocalories),
                unit = "kcal",
                details = "",
                source = source
            )
            is TotalCaloriesBurnedRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "TotalCalories",
                value = fmtDouble(record.energy.inKilocalories),
                unit = "kcal",
                details = "",
                source = source
            )
            is ExerciseSessionRecord -> {
                val mins = Duration.between(record.startTime, record.endTime).toMinutes()
                val label = record.title?.takeIf { it.isNotBlank() }
                    ?: exerciseTypeName(record.exerciseType)
                HealthRow(
                    id = id,
                    category = "Activity",
                    date = fmtDate(record.startTime, record.startZoneOffset),
                    startTime = fmtInstant(record.startTime, record.startZoneOffset),
                    endTime = fmtInstant(record.endTime, record.endZoneOffset),
                    metric = "ExerciseSession",
                    value = mins.toString(),
                    unit = "min",
                    details = label,
                    source = source
                )
            }
            is ElevationGainedRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "ElevationGained",
                value = fmtDouble(record.elevation.inMeters),
                unit = "m",
                details = "",
                source = source
            )
            is FloorsClimbedRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "FloorsClimbed",
                value = fmtDouble(record.floors),
                unit = "floors",
                details = "",
                source = source
            )
            is PowerRecord -> {
                val avgWatts = record.samples.map { it.power.inWatts }.average()
                if (avgWatts.isNaN()) return null
                HealthRow(
                    id = id,
                    category = "Activity",
                    date = fmtDate(record.startTime, record.startZoneOffset),
                    startTime = fmtInstant(record.startTime, record.startZoneOffset),
                    endTime = fmtInstant(record.endTime, record.endZoneOffset),
                    metric = "PowerAvg",
                    value = fmtDouble(avgWatts),
                    unit = "W",
                    details = "samples=${record.samples.size}",
                    source = source
                )
            }
            is SpeedRecord -> {
                val avgSpeed = record.samples.map { it.speed.inMetersPerSecond }.average()
                if (avgSpeed.isNaN()) return null
                HealthRow(
                    id = id,
                    category = "Activity",
                    date = fmtDate(record.startTime, record.startZoneOffset),
                    startTime = fmtInstant(record.startTime, record.startZoneOffset),
                    endTime = fmtInstant(record.endTime, record.endZoneOffset),
                    metric = "SpeedAvg",
                    value = fmtDouble(avgSpeed),
                    unit = "m/s",
                    details = "samples=${record.samples.size}",
                    source = source
                )
            }
            is Vo2MaxRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "VO2Max",
                value = fmtDouble(record.vo2MillilitersPerMinuteKilogram),
                unit = "mL/kg/min",
                details = "method=${record.measurementMethod}",
                source = source
            )
            is WheelchairPushesRecord -> HealthRow(
                id = id,
                category = "Activity",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "WheelchairPushes",
                value = record.count.toString(),
                unit = "count",
                details = "",
                source = source
            )

            // --- Body Measurements ---
            is WeightRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "Weight",
                value = fmtDouble(record.weight.inKilograms),
                unit = "kg",
                details = "",
                source = source
            )
            is HeightRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "Height",
                value = fmtDouble(record.height.inMeters),
                unit = "m",
                details = "",
                source = source
            )
            is BodyFatRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BodyFat",
                value = fmtDouble(record.percentage.value),
                unit = "%",
                details = "",
                source = source
            )
            is BoneMassRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BoneMass",
                value = fmtDouble(record.mass.inKilograms),
                unit = "kg",
                details = "",
                source = source
            )
            is LeanBodyMassRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "LeanBodyMass",
                value = fmtDouble(record.mass.inKilograms),
                unit = "kg",
                details = "",
                source = source
            )
            is BasalMetabolicRateRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BMR",
                value = fmtDouble(record.basalMetabolicRate.inKilocaloriesPerDay),
                unit = "kcal/day",
                details = "",
                source = source
            )
            is BodyWaterMassRecord -> HealthRow(
                id = id,
                category = "BodyMeasurements",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BodyWaterMass",
                value = fmtDouble(record.mass.inKilograms),
                unit = "kg",
                details = "",
                source = source
            )

            // --- Sleep ---
            is SleepSessionRecord -> {
                val totalMin = Duration.between(record.startTime, record.endTime).toMinutes()
                var deepMin = 0L
                var remMin = 0L
                var lightMin = 0L
                var awakeMin = 0L
                for (stage in record.stages) {
                    val m = Duration.between(stage.startTime, stage.endTime).toMinutes()
                    when (stage.stage) {
                        SleepSessionRecord.STAGE_TYPE_DEEP -> deepMin += m
                        SleepSessionRecord.STAGE_TYPE_REM -> remMin += m
                        SleepSessionRecord.STAGE_TYPE_LIGHT -> lightMin += m
                        SleepSessionRecord.STAGE_TYPE_AWAKE,
                        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> awakeMin += m
                    }
                }
                val asleepMin = (totalMin - awakeMin).coerceAtLeast(0L)
                HealthRow(
                    id = id,
                    category = "Sleep",
                    date = fmtDate(record.endTime, record.endZoneOffset),
                    startTime = fmtInstant(record.startTime, record.startZoneOffset),
                    endTime = fmtInstant(record.endTime, record.endZoneOffset),
                    metric = "SleepSession",
                    value = totalMin.toString(),
                    unit = "min",
                    details = "asleep=${asleepMin}m,deep=${deepMin}m,rem=${remMin}m,light=${lightMin}m,awake=${awakeMin}m",
                    source = source
                )
            }

            // --- Vitals ---
            is RestingHeartRateRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "RestingHeartRate",
                value = record.beatsPerMinute.toString(),
                unit = "bpm",
                details = "",
                source = source
            )
            is HeartRateVariabilityRmssdRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "HRV_RMSSD",
                value = fmtDouble(record.heartRateVariabilityMillis),
                unit = "ms",
                details = "",
                source = source
            )
            is BloodPressureRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BloodPressure",
                value = "${record.systolic.inMillimetersOfMercury.roundToInt()}/${record.diastolic.inMillimetersOfMercury.roundToInt()}",
                unit = "mmHg",
                details = "",
                source = source
            )
            is BloodGlucoseRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BloodGlucose",
                value = fmtDouble(record.level.inMilligramsPerDeciliter),
                unit = "mg/dL",
                details = "relationToMeal=${record.relationToMeal}",
                source = source
            )
            is BodyTemperatureRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BodyTemperature",
                value = fmtDouble(record.temperature.inCelsius),
                unit = "C",
                details = "",
                source = source
            )
            is BasalBodyTemperatureRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "BasalBodyTemperature",
                value = fmtDouble(record.temperature.inCelsius),
                unit = "C",
                details = "",
                source = source
            )
            is OxygenSaturationRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "SpO2",
                value = fmtDouble(record.percentage.value),
                unit = "%",
                details = "",
                source = source
            )
            is RespiratoryRateRecord -> HealthRow(
                id = id,
                category = "Vitals",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "RespiratoryRate",
                value = fmtDouble(record.rate),
                unit = "breaths/min",
                details = "",
                source = source
            )

            // --- Nutrition ---
            is NutritionRecord -> {
                val kcal = record.energy?.inKilocalories ?: 0.0
                val p = record.protein?.inGrams ?: 0.0
                val c = record.totalCarbohydrate?.inGrams ?: 0.0
                val f = record.totalFat?.inGrams ?: 0.0
                HealthRow(
                    id = id,
                    category = "Nutrition",
                    date = fmtDate(record.startTime, record.startZoneOffset),
                    startTime = fmtInstant(record.startTime, record.startZoneOffset),
                    endTime = fmtInstant(record.endTime, record.endZoneOffset),
                    metric = "Nutrition",
                    value = fmtDouble(kcal),
                    unit = "kcal",
                    details = "name=${record.name.orEmpty()},protein=${fmtDouble(p)}g,carbs=${fmtDouble(c)}g,fat=${fmtDouble(f)}g",
                    source = source
                )
            }
            is HydrationRecord -> HealthRow(
                id = id,
                category = "Nutrition",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "Hydration",
                value = fmtDouble(record.volume.inLiters * 1000.0),
                unit = "mL",
                details = "",
                source = source
            )

            // --- Cycle Tracking ---
            is MenstruationPeriodRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.startTime, record.startZoneOffset),
                startTime = fmtInstant(record.startTime, record.startZoneOffset),
                endTime = fmtInstant(record.endTime, record.endZoneOffset),
                metric = "MenstruationPeriod",
                value = Duration.between(record.startTime, record.endTime).toDays().toString(),
                unit = "days",
                details = "",
                source = source
            )
            is MenstruationFlowRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "MenstruationFlow",
                value = record.flow.toString(),
                unit = "level",
                details = "",
                source = source
            )
            is OvulationTestRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "OvulationTest",
                value = record.result.toString(),
                unit = "result",
                details = "",
                source = source
            )
            is CervicalMucusRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "CervicalMucus",
                value = "${record.appearance}/${record.sensation}",
                unit = "code",
                details = "",
                source = source
            )
            is IntermenstrualBleedingRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "IntermenstrualBleeding",
                value = "1",
                unit = "event",
                details = "",
                source = source
            )
            is SexualActivityRecord -> HealthRow(
                id = id,
                category = "CycleTracking",
                date = fmtDate(record.time, record.zoneOffset),
                startTime = fmtInstant(record.time, record.zoneOffset),
                endTime = fmtInstant(record.time, record.zoneOffset),
                metric = "SexualActivity",
                value = "protection=${record.protectionUsed}",
                unit = "event",
                details = "",
                source = source
            )

            else -> null
        }
    }

    private fun exerciseTypeName(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON -> "Badminton"
        ExerciseSessionRecord.EXERCISE_TYPE_BASEBALL -> "Baseball"
        ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL -> "Basketball"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "Cycling"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Stationary Cycling"
        ExerciseSessionRecord.EXERCISE_TYPE_BOOT_CAMP -> "Boot Camp"
        ExerciseSessionRecord.EXERCISE_TYPE_BOXING -> "Boxing"
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "Calisthenics"
        ExerciseSessionRecord.EXERCISE_TYPE_CRICKET -> "Cricket"
        ExerciseSessionRecord.EXERCISE_TYPE_DANCING -> "Dancing"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "Elliptical"
        ExerciseSessionRecord.EXERCISE_TYPE_EXERCISE_CLASS -> "Fitness Class"
        ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AMERICAN -> "American Football"
        ExerciseSessionRecord.EXERCISE_TYPE_GOLF -> "Golf"
        ExerciseSessionRecord.EXERCISE_TYPE_GYMNASTICS -> "Gymnastics"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Hiking"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "Martial Arts"
        ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> "Pilates"
        ExerciseSessionRecord.EXERCISE_TYPE_ROCK_CLIMBING -> "Rock Climbing"
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "Rowing Machine"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "Running"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Treadmill Running"
        ExerciseSessionRecord.EXERCISE_TYPE_SKIING -> "Skiing"
        ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> "Soccer"
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING -> "Stair Climbing"
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE -> "Stair Stepper"
        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING -> "Stretching"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Open Water Swimming"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "Pool Swimming"
        ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS -> "Table Tennis"
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> "Tennis"
        ExerciseSessionRecord.EXERCISE_TYPE_VOLLEYBALL -> "Volleyball"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Walking"
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Weightlifting"
        ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT -> "Workout"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
        else -> "Workout_$type"
    }
}
