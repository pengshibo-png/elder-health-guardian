package com.eldercare.probe

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

/**
 * T-01 探针核心：把 Health Connect 里能读到的东西，全量导出成一张 CSV。
 *
 * 输出列：metric,count,latest_utc,latency_min,latest_value
 * - count      : 近 N 天内读到的记录条数（心率按采样点计）
 * - latest_utc : 该指标最新一条数据的时间戳（UTC）
 * - latency_min: 当前时间 - latest_utc，用于评估厂商写入延迟
 * - count = -1 : 该类型读取失败（权限缺失或设备不支持）
 */
object HealthReader {

    /**
     * 这里必须与 AndroidManifest.xml 里的 uses-permission 一一对应。
     * 多加一项而清单没声明，申请权限时会直接抛异常。
     */
    val READ_PERMISSIONS: Set<String> = setOf(
        HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND,
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(BodyTemperatureRecord::class),
        HealthPermission.getReadPermission(BloodPressureRecord::class),
    )

    suspend fun collect(client: HealthConnectClient, days: Long = 7L): String {
        val end: Instant = Instant.now()
        val start: Instant = end.minus(days, ChronoUnit.DAYS)

        val sb = StringBuilder()
        sb.appendLine("metric,count,latest_utc,latency_min,latest_value")

        fun row(metric: String, count: Int, latest: Instant?, value: String) {
            val latency = latest?.let { Duration.between(it, Instant.now()).toMinutes().toString() } ?: ""
            val ts = latest?.toString() ?: ""
            val safeValue = value.replace("\"", "'").replace("\n", " ")
            sb.appendLine("$metric,$count,$ts,$latency,\"$safeValue\"")
        }

        suspend fun <T : Record> read(clazz: KClass<T>): List<T> =
            client.readRecords(
                ReadRecordsRequest(
                    recordType = clazz,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageSize = 1000,
                )
            ).records

        // 单个类型失败不应拖垮整轮探查，出错就记一行 ERROR
        suspend fun each(metric: String, block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                row(metric, -1, null, "ERROR: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        each("steps") {
            val list = read(StepsRecord::class).sortedBy { it.endTime }
            row("steps", list.size, list.lastOrNull()?.endTime, "total=${list.sumOf { it.count }}")
        }

        each("distance") {
            val list = read(DistanceRecord::class).sortedBy { it.endTime }
            row("distance", list.size, list.lastOrNull()?.endTime, "total_km=${list.sumOf { it.distance.inKilometers }}")
        }

        each("total_calories") {
            val list = read(TotalCaloriesBurnedRecord::class).sortedBy { it.endTime }
            row("total_calories", list.size, list.lastOrNull()?.endTime, "total_kcal=${list.sumOf { it.energy.inKilocalories }}")
        }

        each("heart_rate") {
            val samples = read(HeartRateRecord::class).flatMap { it.samples }.sortedBy { it.time }
            val last = samples.lastOrNull()
            row("heart_rate", samples.size, last?.time, last?.let { "bpm=${it.beatsPerMinute}" } ?: "")
        }

        each("resting_heart_rate") {
            val list = read(RestingHeartRateRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row("resting_heart_rate", list.size, last?.time, last?.let { "bpm=${it.beatsPerMinute}" } ?: "")
        }

        each("hrv_rmssd") {
            val list = read(HeartRateVariabilityRmssdRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row("hrv_rmssd", list.size, last?.time, last?.let { "ms=${it.heartRateVariabilityMillis}" } ?: "")
        }

        each("spo2") {
            val list = read(OxygenSaturationRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row("spo2", list.size, last?.time, last?.let { "percent=${it.percentage.value}" } ?: "")
        }

        each("respiratory_rate") {
            val list = read(RespiratoryRateRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row("respiratory_rate", list.size, last?.time, last?.let { "rpm=${it.rate}" } ?: "")
        }

        each("sleep_session") {
            val list = read(SleepSessionRecord::class).sortedBy { it.endTime }
            val last = list.lastOrNull()
            row(
                "sleep_session", list.size, last?.endTime,
                last?.let { "from=${it.startTime} to=${it.endTime} stages=${it.stages.size}" } ?: ""
            )
        }

        each("body_temperature") {
            val list = read(BodyTemperatureRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row("body_temperature", list.size, last?.time, last?.let { "celsius=${it.temperature.inCelsius}" } ?: "")
        }

        each("blood_pressure") {
            val list = read(BloodPressureRecord::class).sortedBy { it.time }
            val last = list.lastOrNull()
            row(
                "blood_pressure", list.size, last?.time,
                last?.let { "sys=${it.systolic.inMillimetersOfMercury} dia=${it.diastolic.inMillimetersOfMercury}" } ?: ""
            )
        }

        return sb.toString()
    }
}
