package com.eldercare.app.sync

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.health.connect.client.HealthConnectClient
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.HealthDataReader
import com.eldercare.app.health.Sample
import com.eldercare.app.remote.ApiClient
import com.eldercare.app.usage.SystemStatsCollector
import com.eldercare.app.usage.UsageStatsCollector
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * 每 15 分钟（及手动/事件触发立即执行）采集并上报。v2.1 修复：
 * 1. 先采集并更新本地老人端缓存，再判断云端是否已配置 —— 未配网也能在老人本机看到真实手表数据。
 * 2. 新增机身存储(ROM)、运行内存(RAM)及分软件使用时长排行采集。
 * 3. 即使手表未戴、样本为空，只要配置了云端也照常上报设备电量与心跳，确保低电量与断连告警可靠触发。
 * 4. 严格校验 SDK_AVAILABLE，避免未安装 Health Connect 时抛异常。
 */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = ProfileStore(applicationContext)
        val samples = mutableListOf<Sample>()

        // 1) 免权限系统状态：机身存储空间 + 运行内存（RAM）
        val (sysSamples, memorySnap) = SystemStatsCollector(applicationContext).collect()
        samples += sysSamples

        // 2) 零硬件行为数据源：今日分软件时长、总亮屏时长、解锁次数、深夜时长
        val (usageSamples, usageSnap) = UsageStatsCollector(applicationContext).collectFull(store)
        samples += usageSamples

        // 3) Health Connect 穿戴设备指标
        var hcSamples: List<Sample> = emptyList()
        val status = HealthConnectClient.getSdkStatus(applicationContext)
        if (status == HealthConnectClient.SDK_AVAILABLE) {
            try {
                val client = HealthConnectClient.getOrCreate(applicationContext)
                hcSamples = HealthDataReader.readSamples(client)
                samples += hcSamples
            } catch (_: Throwable) {
                // 后台权限未给或被系统收回：跳过 HC，不影响手机使用与存储上报
            }
        }

        // 先刷新本机缓存，老人端首页立刻能读到真实数据（哪怕尚未配云端）
        if (samples.isNotEmpty()) {
            cacheLatestValues(store, samples)
        }

        val base = store.apiBaseUrl
        val token = store.apiToken
        if (!ApiClient.configured(base, token)) {
            store.lastSyncNote = if (hcSamples.isNotEmpty() || usageSnap != null) {
                "本地已读取 ${samples.size} 项（尚未配置云端接口地址）"
            } else {
                "尚未配置云端接口地址"
            }
            return Result.success()
        }

        // 4) 采集手机电量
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

        val hcLatestTs = hcSamples.maxOfOrNull { it.ts }

        val uploaded = ApiClient.upload(
            baseUrl = base,
            token = token,
            subjectId = store.subjectId,
            samples = samples,
            name = store.subjectName,
            birthYear = store.birthYear,
            conditions = store.conditions,
            customConditions = store.customConditions,
            customMeds = store.customMeds,
            homeMetrics = store.homeMetrics,
            familyPhone = store.familyPhone,
            profileUpdatedAt = store.profileUpdatedAt,
            batteryPct = batteryPct,
            charging = charging,
            hcLatestTs = hcLatestTs,
            memory = memorySnap,
            appUsage = usageSnap
        )
        return uploaded.fold(
            onSuccess = { saved ->
                store.lastSyncAt = System.currentTimeMillis()
                val appCount = usageSnap?.apps?.size ?: 0
                store.lastSyncNote = "成功 · 新增 $saved 条 / 样本 ${samples.size} 项" +
                    if (appCount > 0) " / 应用 $appCount 个" else ""
                Result.success()
            },
            onFailure = { e ->
                if (e is ApiClient.ApiException && (e.httpCode == 401 || e.httpCode == 403)) {
                    store.lastSyncNote = "鉴权失败(HTTP ${e.httpCode})：请在档案页核对 token"
                    Result.success()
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
                val tsMs = try { Instant.parse(s.ts).toEpochMilli() } catch (_: Throwable) { continue }
                val prev = root.optJSONObject(s.metric)
                if (prev == null || tsMs >= prev.optLong("ts", 0L)) {
                    root.put(s.metric, JSONObject().put("v", s.value).put("ts", tsMs))
                }
            }
            store.lastValuesJson = root.toString()
        } catch (_: Throwable) {
        }
    }
}

object SyncScheduler {

    /** 注册 15 分钟周期同步（无需强制联网约束，以便无网时也能刷新老人本机手表缓存） */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.NONE)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            "eldercare_sync",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /** 授权完成、保存配置或点击"立即同步"时立刻跑一次，无需干等 15 分钟 */
    fun triggerOnce(context: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>().build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "eldercare_sync_immediate",
            ExistingWorkPolicy.REPLACE,
            req
        )
    }
}
