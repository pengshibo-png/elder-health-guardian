package com.eldercare.app.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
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
 * 把 Health Connect 里的记录读成数值样本。v2 修复：
 *
 * 1. 分页：旧版 pageSize=200 不翻页，心率记录多时"最新值"其实是几天前的。
 *    现在循环 pageToken（封顶 MAX_PAGES，防止极端数据量烧资源点）。
 * 2. 步数按"本地日"聚合：旧版取最新一个桶的 count（比如最近1小时300步），
 *    当成日步数上报是错的。现在每日累计 = 当日所有桶之和；
 *    今天的快照随时间增长，ts 取当日最后一条记录的 endTime，
 *    后端按日取 MAX（累计快照语义），不会重复累加。
 * 3. 上传时间序列而非单点：心率近24h、点测指标近7天、静息心率近14天、
 *    睡眠全部会话——后端规则引擎的"持续性/复测/连续N天"判定才有原料。
 * 4. 血压只读一次，同时产出收缩压/舒张压两条样本。
 *
 * 幂等由后端确定性 _id 保证；单项没权限/不支持就跳过，不影响其余指标。
 */
object HealthDataReader {

    /** 本读取器产出的指标 id（契约测试用：必须都在 MetricCatalog 里） */
    val metricIds = listOf(
        "steps", "heart_rate", "resting_heart_rate", "spo2", "respiratory_rate",
        "body_temperature", "sleep_duration", "weight", "distance",
        "blood_pressure_systolic", "blood_pressure_diastolic", "blood_glucose"
    )

    private const val MAX_PAGES = 10
    private const val PAGE_SIZE = 200
    private const val HR_POINT_CAP = 500

    suspend fun readSamples(client: HealthConnectClient, now: Instant = Instant.now()): List<Sample> {
        val out = mutableListOf<Sample>()
        val zone = ZoneId.systemDefault()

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
            } catch (e: Throwable) {
                // 单项没权限/不支持就跳过
            }
        }

        // 步数：近7天，按本地日聚合（当日累计快照）
        add {
            val byDay = read(StepsRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                val total = recs.sumOf { it.count }
                val lastEnd = recs.maxOf { it.endTime }
                out += Sample("steps", lastEnd.toString(), total.toDouble())
            }
        }

        // 心率：近24h全部采样点（封顶500），供"持续≥10min"判定
        add {
            val pts = read(HeartRateRecord::class, 1).flatMap { it.samples }.sortedBy { it.time }
            val capped = if (pts.size > HR_POINT_CAP) pts.takeLast(HR_POINT_CAP) else pts
            for (p in capped) out += Sample("heart_rate", p.time.toString(), p.beatsPerMinute.toDouble())
        }

        // 静息心率：近14天每日点，供基线漂移判定
        add {
            for (r in read(RestingHeartRateRecord::class, 14)) {
                out += Sample("resting_heart_rate", r.time.toString(), r.beatsPerMinute.toDouble())
            }
        }

        // 点测指标：近7天全部记录，供"24h内复测/反复"判定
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

        // 睡眠：近7天全部会话（后端按日聚合，供"连续3晚<5h"判定）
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

        // 距离：近7天按日聚合（展示用）
        add {
            val byDay = read(DistanceRecord::class, 7).groupBy { it.endTime.atZone(zone).toLocalDate() }
            for ((_, recs) in byDay) {
                val total = recs.sumOf { it.distance.inKilometers }
                val lastEnd = recs.maxOf { it.endTime }
                out += Sample("distance", lastEnd.toString(), total)
            }
        }

        return out
    }
}
