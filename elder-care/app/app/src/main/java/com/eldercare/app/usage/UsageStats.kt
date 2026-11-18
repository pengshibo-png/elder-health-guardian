package com.eldercare.app.usage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.eldercare.app.health.Sample
import java.time.Instant
import java.util.TimeZone

/**
 * 手机使用统计采集 —— 零硬件数据源（不需要手表）。
 * 对应 METRICS.md 3.2：白天连续6h无解锁 / 深夜0–5点使用>30min。
 *
 * 权限是特殊权限 PACKAGE_USAGE_STATS（Manifest 已声明），
 * 需要用户在 设置→应用→特殊访问→使用情况访问 里手动允许。
 */
object UsageWindows {

    private const val DAY_MS = 86_400_000L
    private const val HOUR_MS = 3_600_000L

    /** 本地日的 00:00 对应的 UTC 毫秒 */
    fun dayStart(nowMs: Long, tzOffsetMs: Long): Long {
        val local = nowMs + tzOffsetMs
        return (local / DAY_MS) * DAY_MS - tzOffsetMs
    }

    /** 最近一个**已结束**的 0–5 点窗口；当前若在 0–5 点内，取前一天的 */
    fun lastCompletedNight(nowMs: Long, tzOffsetMs: Long): Pair<Long, Long> {
        val todayStart = dayStart(nowMs, tzOffsetMs)
        val localHour = ((nowMs + tzOffsetMs) % DAY_MS) / HOUR_MS
        val nightEnd = if (localHour < 5) todayStart + 5 * HOUR_MS - DAY_MS else todayStart + 5 * HOUR_MS
        return Pair(nightEnd - 5 * HOUR_MS, nightEnd)
    }

    /** 距上次交互的小时数；无记录返回0（不发"无解锁"样本，避免新装误报），封顶24 */
    fun idleHours(lastInteractiveMs: Long?, nowMs: Long): Double {
        if (lastInteractiveMs == null || lastInteractiveMs <= 0L) return 0.0
        val h = (nowMs - lastInteractiveMs).coerceAtLeast(0L) / HOUR_MS.toDouble()
        return h.coerceAtMost(24.0)
    }
}

class UsageStatsCollector(private val context: Context) {

    fun hasPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 无权限或读取失败返回空列表，绝不抛异常打断同步 */
    fun collect(nowMs: Long = System.currentTimeMillis()): List<Sample> {
        if (!hasPermission()) return emptyList()
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
            val dayStart = UsageWindows.dayStart(nowMs, tzOffsetMs)
            val (nightStart, nightEnd) = UsageWindows.lastCompletedNight(nowMs, tzOffsetMs)
            val out = mutableListOf<Sample>()
            val nowIso = Instant.ofEpochMilli(nowMs).toString()

            // 今日亮屏时长（全部应用前台时间之和，累计快照）
            val todayStats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dayStart, nowMs)
            val screenMs = todayStats?.sumOf { it.totalTimeInForeground } ?: 0L
            out += Sample("phone_screen_minutes", nowIso, screenMs / 60000.0, "usage_stats")

            // 最近已结束的深夜0–5点使用时长
            val nightStats = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, nightStart, nightEnd)
            val nightMs = nightStats?.sumOf { it.totalTimeInForeground } ?: 0L
            out += Sample("phone_night_minutes", Instant.ofEpochMilli(nightEnd).toString(), nightMs / 60000.0, "usage_stats")

            // 解锁次数（今日）与最近一次交互时间（回看48h找最后事件）
            val events = usm.queryEvents(nowMs - 48 * 3600_000L, nowMs)
            var unlocks = 0
            var lastInteractive: Long? = null
            if (events != null) {
                val e = UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    val t = e.timeStamp
                    when (e.eventType) {
                        UsageEvents.Event.KEYGUARD_HIDDEN -> if (t >= dayStart) unlocks++
                        UsageEvents.Event.SCREEN_INTERACTIVE, UsageEvents.Event.MOVE_TO_FOREGROUND ->
                            if (lastInteractive == null || t > lastInteractive!!) lastInteractive = t
                    }
                }
            }
            out += Sample("phone_unlock_count", nowIso, unlocks.toDouble(), "usage_stats")
            if (lastInteractive != null) {
                out += Sample("phone_idle_hours", nowIso, UsageWindows.idleHours(lastInteractive, nowMs), "usage_stats")
            }
            out
        } catch (e: Throwable) {
            emptyList()
        }
    }
}
