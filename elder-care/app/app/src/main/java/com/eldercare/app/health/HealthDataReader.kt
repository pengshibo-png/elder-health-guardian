package com.eldercare.app.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

/** 一条可上报的样本，字段名与后端 /ingest 契约一致 */
data class Sample(
    val metric: String,
    val ts: String,
    val value: Double,
    val source: String = "health_connect"
)

/**
 * 把 Health Connect 里的记录读成数值样本。v2.1 修复：
 * 1. 补齐全部 18 种已授权 Health Connect 数据类型（含 hrv_rmssd、爬楼、消耗、体脂、骨量、VO2Max 等），
 *    消除 CapabilityProbe 探测有数据而采集器不读导致规则和面板永久空的 Bug。
 * 2. 步数与距离优先调用 HealthConnectClient.aggregate() 按本地日去重聚合，
 *    解决手机自身计步与手表同时写入 Health Connect 时步数翻倍的问题。
 */
object HealthDataReader {

    /** 本读取器产出的全部指标 id（契约测试用：必须都在 MetricCatalog 里） */
    val metricIds = listOf(
        "steps", "heart_rate", "resting_heart_rate", "hrv_rmssd",
        "spo2", "respiratory_rate", "body_temperature", "sleep_duration",
        "weight", "distance", "floors_climbed", "total_calories", "active_calories", "exercise_session",
        "blood_pressure_systolic", "blood_pressure_diastolic", "blood_glucose",
        "body_fat", "bone_mass", "vo2_max"
    )

    private const val MAX_PAGES = 10
    private const val PAGE_SIZE = 200
    private const val HR_POINT_CAP = 500

    suspend fun readSamples(client: HealthConnectClient, now: Instant = Instant.now()): List<Sample> {
        val out = mutableListOf<Sample>()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)

        suspend fun <T : Record> read(clazz: KClass<T>, days: Long): List<T> {
            val start = now.minus(days, ChronoUnit.DAYS)
            val acc = mutableListOf<T>()
            var pageToken: String? = null
            var pages = 0
            do {
                val resp = client.readRecords(
                    ReadRecordsRequest(
                        recordType = clazz,
                        timeRangeFilter = TimeRangeFilter.between(start, now),
                        pageSize = PAGE_SIZE,
                        pageToken = pageToken
                    )
                )
                acc += resp.records
                pageToken = resp.pageToken
                pages++
            } while (pageToken != null && pages < MAX_PAGES)
            return acc
        }

        suspend fun add(block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 单项没权限/不支持就跳过，不影响其余指标
            }
        }

        // 步数：近7天按本地日用系统 aggregate 去重合并（防止手机+手表重叠计步翻倍）
        add {
            var anyAgg = false
            for (d in 6 downTo 0) {
                val date = today.minusDays(d.toLong())
                val start = date.atStartOfDay(zone).toInstant()
                val end = if (d == 0) now else date.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1)
                if (!end.isAfter(start)) continue
                val agg = client.aggregate(
                    AggregateRequest(
                        metrics = setOf(StepsRecord.COUNT_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(start, end)
                    )
                )
                val total = agg[StepsRecord.COUNT_TOTAL]
                if (total != null && total > 0L) {
                    out += Sample("steps", end.toString(), total.toDouble())
                    anyAgg = true
                }
            }
            if (!anyAgg) {
                val byDay = read(StepsRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
                for ((_, recs) in byDay) {
                    val total = recs.sumOf { it.count }
                    val lastEnd = recs.maxOf { it.endTime }
                    out += Sample("steps", lastEnd.toString(), total.toDouble())
                }
            }
        }

        // 心率：近24h全部采样点（封顶500），供"持续≥10min"判定
        add {
            val pts = read(HeartRateRecord::class, 1).flatMap { it.samples }.sortedBy { it.time }
            val capped = if (pts.size > HR_POINT_CAP) pts.takeLast(HR_POINT_CAP) else pts
            for (p in capped) out += Sample("heart_rate", p.time.toString(), p.beatsPerMinute.toDouble())
        }

        // 静息心率 & 心率变异性（HRV）：近14天每日点，供基线漂移与5日趋势判定
        add {
            for (r in read(RestingHeartRateRecord::class, 14)) {
                out += Sample("resting_heart_rate", r.time.toString(), r.beatsPerMinute.toDouble())
            }
        }
        add {
            for (r in read(HeartRateVariabilityRmssdRecord::class, 14)) {
                out += Sample("hrv_rmssd", r.time.toString(), r.heartRateVariabilityMillis)
            }
        }

        // 点测指标：近7天全部记录
        add {
            for (r in read(OxygenSaturationRecord::class, 7)) {
                out += Sample("spo2", r.time.toString(), r.percentage.value)
            }
        }
        add {
            for (r in read(RespiratoryRateRecord::class, 7)) {
                out += Sample("respiratory_rate", r.time.toString(), r.rate)
            }
        }
        add {
            for (r in read(BodyTemperatureRecord::class, 7)) {
                out += Sample("body_temperature", r.time.toString(), r.temperature.inCelsius)
            }
        }
        add {
            for (r in read(WeightRecord::class, 7)) {
                out += Sample("weight", r.time.toString(), r.weight.inKilograms)
            }
        }
        add {
            for (r in read(BloodGlucoseRecord::class, 7)) {
                out += Sample("blood_glucose", r.time.toString(), r.level.inMillimolesPerLiter)
            }
        }
        add {
            for (r in read(BodyFatRecord::class, 7)) {
                out += Sample("body_fat", r.time.toString(), r.percentage.value)
            }
        }
        add {
            for (r in read(BoneMassRecord::class, 7)) {
                out += Sample("bone_mass", r.time.toString(), r.mass.inKilograms)
            }
        }
        add {
            for (r in read(Vo2MaxRecord::class, 7)) {
                out += Sample("vo2_max", r.time.toString(), r.vo2MillilitersPerMinuteKilogram)
            }
        }

        // 睡眠：近7天全部会话
        add {
            for (r in read(SleepSessionRecord::class, 7)) {
                val hours = (r.endTime.epochSecond - r.startTime.epochSecond) / 3600.0
                if (hours > 0) out += Sample("sleep_duration", r.endTime.toString(), hours)
            }
        }

        // 血压：读一次产出两条
        add {
            for (r in read(BloodPressureRecord::class, 7)) {
                out += Sample("blood_pressure_systolic", r.time.toString(), r.systolic.inMillimetersOfMercury)
                out += Sample("blood_pressure_diastolic", r.time.toString(), r.diastolic.inMillimetersOfMercury)
            }
        }

        // 距离、爬楼、总热量、运动次数：按本地日聚合
        add {
            var anyDist = false
            for (d in 6 downTo 0) {
                val date = today.minusDays(d.toLong())
                val start = date.atStartOfDay(zone).toInstant()
                val end = if (d == 0) now else date.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1)
                if (!end.isAfter(start)) continue
                val agg = client.aggregate(
                    AggregateRequest(
                        metrics = setOf(DistanceRecord.DISTANCE_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(start, end)
                    )
                )
                val dist = agg[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
                if (dist != null && dist > 0.0) {
                    out += Sample("distance", end.toString(), dist)
                    anyDist = true
                }
            }
            if (!anyDist) {
                val byDay = read(DistanceRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
                for ((_, recs) in byDay) {
                    val total = recs.sumOf { it.distance.inKilometers }
                    val lastEnd = recs.maxOf { it.endTime }
                    out += Sample("distance", lastEnd.toString(), total)
                }
            }
        }
        add {
            val byDay = read(FloorsClimbedRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                out += Sample("floors_climbed", recs.maxOf { it.endTime }.toString(), recs.sumOf { it.floors })
            }
        }
        add {
            val byDay = read(TotalCaloriesBurnedRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                out += Sample("total_calories", recs.maxOf { it.endTime }.toString(), recs.sumOf { it.energy.inKilocalories })
            }
        }
        add {
            val byDay = read(ActiveCaloriesBurnedRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                out += Sample("active_calories", recs.maxOf { it.endTime }.toString(), recs.sumOf { it.energy.inKilocalories })
            }
        }
        add {
            val byDay = read(ExerciseSessionRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                out += Sample("exercise_session", recs.maxOf { it.endTime }.toString(), recs.size.toDouble())
            }
        }

        return out
    }
}
