package com.eldercare.app.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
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
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

/**
 * 能力探测（对应需求 2）。
 *
 * 核心思路：**不假设用户买了什么设备**。
 * App 启动时对每个可能的指标走一遍：有权限吗 → 能读到吗 → 读到的条数。
 * 三种结果区分开，因为处理方式完全不同：
 *   PERMISSION_MISSING  → 引导用户去授权
 *   SUPPORTED_NO_DATA   → 设备不支持，或用户没戴（看数据新鲜度区分）
 *   DATA_AVAILABLE      → 这个指标就是可用数据列
 *
 * 探测结果落库，前端据此动态生成指标列——所以"手表和戒指能测什么"不需要用户填。
 */
data class Capability(
    val metricId: String,
    val state: State,
    val sampleCount: Int,
    val detail: String,
    val latestTs: Instant? = null
) {
    enum class State {
        /** 读到数据，指标列可展示 */
        DATA_AVAILABLE,
        /** 有权限但没数据：设备不支持，或未佩戴 */
        SUPPORTED_NO_DATA,
        /** 没授权，无法判断设备是否支持 */
        PERMISSION_MISSING,
        /** 读取报错，判定为不支持 */
        UNSUPPORTED
    }
}

object CapabilityProbe {

    /** 需要向系统申请的权限集合，必须与 AndroidManifest 一致 */
    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getReadPermission(BodyTemperatureRecord::class),
        HealthPermission.getReadPermission(BloodPressureRecord::class),
        HealthPermission.getReadPermission(BloodGlucoseRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(FloorsClimbedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class),
        HealthPermission.getReadPermission(BoneMassRecord::class),
        HealthPermission.getReadPermission(Vo2MaxRecord::class),
    )

    suspend fun probe(client: HealthConnectClient, days: Long = 7L): List<Capability> {
        val end: Instant = Instant.now()
        val start: Instant = end.minus(days, ChronoUnit.DAYS)
        val granted = client.permissionController.getGrantedPermissions()

        val out = mutableListOf<Capability>()

        suspend fun <T : Record> read(clazz: KClass<T>): List<T> =
            client.readRecords(
                ReadRecordsRequest(
                    recordType = clazz,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageSize = 500
                )
            ).records

        suspend fun check(metricId: String, permission: String, block: suspend () -> Int) {
            if (!granted.contains(permission)) {
                out += Capability(metricId, Capability.State.PERMISSION_MISSING, 0, "未授权")
                return
            }
            try {
                val n = block()
                out += Capability(
                    metricId,
                    if (n > 0) Capability.State.DATA_AVAILABLE else Capability.State.SUPPORTED_NO_DATA,
                    n,
                    if (n > 0) "读到 $n 条" else "设备未写入该类数据"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                out += Capability(metricId, Capability.State.UNSUPPORTED, 0, e.javaClass.simpleName)
            }
        }

        check("heart_rate", HealthPermission.getReadPermission(HeartRateRecord::class)) {
            read(HeartRateRecord::class).sumOf { it.samples.size }
        }
        check("resting_heart_rate", HealthPermission.getReadPermission(RestingHeartRateRecord::class)) {
            read(RestingHeartRateRecord::class).size
        }
        check("hrv_rmssd", HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class)) {
            read(HeartRateVariabilityRmssdRecord::class).size
        }
        check("spo2", HealthPermission.getReadPermission(OxygenSaturationRecord::class)) {
            read(OxygenSaturationRecord::class).size
        }
        check("respiratory_rate", HealthPermission.getReadPermission(RespiratoryRateRecord::class)) {
            read(RespiratoryRateRecord::class).size
        }
        check("body_temperature", HealthPermission.getReadPermission(BodyTemperatureRecord::class)) {
            read(BodyTemperatureRecord::class).size
        }
        check("blood_pressure_systolic", HealthPermission.getReadPermission(BloodPressureRecord::class)) {
            read(BloodPressureRecord::class).size
        }
        check("blood_glucose", HealthPermission.getReadPermission(BloodGlucoseRecord::class)) {
            read(BloodGlucoseRecord::class).size
        }
        check("steps", HealthPermission.getReadPermission(StepsRecord::class)) {
            read(StepsRecord::class).size
        }
        check("distance", HealthPermission.getReadPermission(DistanceRecord::class)) {
            read(DistanceRecord::class).size
        }
        check("floors_climbed", HealthPermission.getReadPermission(FloorsClimbedRecord::class)) {
            read(FloorsClimbedRecord::class).size
        }
        check("total_calories", HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class)) {
            read(TotalCaloriesBurnedRecord::class).size
        }
        check("exercise_session", HealthPermission.getReadPermission(ExerciseSessionRecord::class)) {
            read(ExerciseSessionRecord::class).size
        }
        check("sleep_duration", HealthPermission.getReadPermission(SleepSessionRecord::class)) {
            read(SleepSessionRecord::class).size
        }
        check("weight", HealthPermission.getReadPermission(WeightRecord::class)) {
            read(WeightRecord::class).size
        }
        check("body_fat", HealthPermission.getReadPermission(BodyFatRecord::class)) {
            read(BodyFatRecord::class).size
        }
        check("bone_mass", HealthPermission.getReadPermission(BoneMassRecord::class)) {
            read(BoneMassRecord::class).size
        }
        check("vo2_max", HealthPermission.getReadPermission(Vo2MaxRecord::class)) {
            read(Vo2MaxRecord::class).size
        }

        return out
    }

    /** 给前端用：本轮探测到底能显示几列 */
    fun availableCount(caps: List<Capability>): Int =
        caps.count { it.state == Capability.State.DATA_AVAILABLE }
}
