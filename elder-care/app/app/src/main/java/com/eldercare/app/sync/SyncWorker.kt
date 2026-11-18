package com.eldercare.app.sync

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.health.connect.client.HealthConnectClient
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.HealthDataReader
import com.eldercare.app.health.Sample
import com.eldercare.app.remote.ApiClient
import com.eldercare.app.usage.UsageStatsCollector
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * 每 15 分钟采集并上报。v2 修复：
 * 1. 手机使用统计独立于 Health Connect —— 没手表/没装HC也能上报行为数据（零硬件兜底）。
 * 2. 携带采集手机电量 → 云端 L0 低电量提醒。
 * 3. token 错误(401/403)不再无限重试（旧版任何失败都 retry，错 token 会白烧电）。
 * 4. 最新数值缓存进 ProfileStore → 老人端首页显示真实数据而非写死的 72/96/1240。
 */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = ProfileStore(applicationContext)
        val base = store.apiBaseUrl
        val token = store.apiToken

        if (!ApiClient.configured(base, token)) return Result.success()

        val samples = mutableListOf<Sample>()

        // 1) 零硬件数据源：使用统计（无权限时返回空，不报错）
        samples += UsageStatsCollector(applicationContext).collect()

        // 2) Health Connect（不可用/没权限就跳过，不影响使用统计上报）
        val status = HealthConnectClient.getSdkStatus(applicationContext)
        if (status != HealthConnectClient.SDK_UNAVAILABLE) {
            try {
                val client = HealthConnectClient.getOrCreate(applicationContext)
                samples += HealthDataReader.readSamples(client)
            } catch (e: Throwable) {
                // 权限被收回等：跳过 HC，继续上报其余数据
            }
        }

        // 3) 采集手机电量
        val battery = applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryPct = battery?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) level * 100 / scale else null
        }
        val charging = battery?.let {
            val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        }

        if (samples.isEmpty()) {
            store.lastSyncAt = System.currentTimeMillis()
            store.lastSyncNote = "暂无数据（手表未佩戴 / 使用统计未授权）"
            return Result.success()
        }

        cacheLatestValues(store, samples)

        val uploaded = ApiClient.upload(
            baseUrl = base,
            token = token,
            subjectId = store.subjectId,
            samples = samples,
            name = store.subjectName,
            birthYear = store.birthYear,
            conditions = store.conditions,
            batteryPct = batteryPct,
            charging = charging
        )
        return uploaded.fold(
            onSuccess = { saved ->
                store.lastSyncAt = System.currentTimeMillis()
                store.lastSyncNote = "成功 · 新增 $saved 条 / 读取 ${samples.size} 项"
                Result.success()
            },
            onFailure = { e ->
                if (e is ApiClient.ApiException && (e.httpCode == 401 || e.httpCode == 403)) {
                    store.lastSyncNote = "鉴权失败(HTTP ${e.httpCode})：请在档案页核对 token"
                    Result.success() // 配置错误重试也没用，停止重试
                } else {
                    store.lastSyncNote = "上报失败，将自动重试：${e.message}"
                    Result.retry()
                }
            }
        )
    }

    /** 每指标取 ts 最新的一条，与已有缓存合并（新值覆盖旧值） */
    private fun cacheLatestValues(store: ProfileStore, samples: List<Sample>) {
        try {
            val root = if (store.lastValuesJson.isBlank()) JSONObject() else JSONObject(store.lastValuesJson)
            for (s in samples) {
                val tsMs = try { Instant.parse(s.ts).toEpochMilli() } catch (e: Throwable) { continue }
                val prev = root.optJSONObject(s.metric)
                if (prev == null || tsMs >= prev.optLong("ts", 0L)) {
                    root.put(s.metric, JSONObject().put("v", s.value).put("ts", tsMs))
                }
            }
            store.lastValuesJson = root.toString()
        } catch (e: Throwable) {
            // 缓存失败不影响上报
        }
    }
}

object SyncScheduler {

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            "eldercare_sync",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
