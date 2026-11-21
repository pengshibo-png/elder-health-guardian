package com.eldercare.app.usage

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Process
import android.os.StatFs
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.Sample
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlin.math.roundToInt

/** 单款软件今日使用时长明细 */
data class AppUsageItem(
    val pkg: String,
    val name: String,
    val minutes: Double
)

/** 今日手机屏幕使用全景快照（随 /ingest 上报到 device_status） */
data class PhoneUsageSnapshot(
    val date: String,
    val screenMinutes: Double,
    val unlockCount: Int,
    val apps: List<AppUsageItem>
)

/** 手机机身存储（ROM）与运行内存（RAM）快照 */
data class MemorySnapshot(
    val storageTotalGb: Double,
    val storageUsedGb: Double,
    val storageFreeGb: Double,
    val storageUsedPct: Double,
    val ramTotalGb: Double,
    val ramUsedGb: Double,
    val ramAvailGb: Double,
    val ramUsedPct: Double
)

/** 与 Android SDK 解耦的原始事件结构，供 JVM 单测直接验证窗口裁剪算法 */
data class RawUsageEvent(
    val pkg: String,
    val type: Int,
    val tsMs: Long
)

/**
 * 手机使用统计的时间窗口与事件区间裁剪（零 Android 依赖，纯函数可单测）。
 *
 * 修复旧版 Bug：
 * 旧版用 queryUsageStats(INTERVAL_BEST, nightStart, nightEnd) 会拿到与 0–5 点有交集的整天预聚合桶，
 * 把白天 2 小时的亮屏时长全部算进深夜 0–5 点，导致严重误报。
 * 现在统一基于 UsageEvents 前后台状态机精确按 [windowStartMs, windowEndMs] 毫秒级裁剪。
 */
object UsageWindows {

    private const val DAY_MS = 86_400_000L
    private const val HOUR_MS = 3_600_000L

    // 与 android.app.usage.UsageEvents.Event 常量值一致
    const val TYPE_FG = 1               // ACTIVITY_RESUMED / MOVE_TO_FOREGROUND
    const val TYPE_BG = 2               // ACTIVITY_PAUSED / MOVE_TO_BACKGROUND
    const val TYPE_SCREEN_ON = 15       // SCREEN_INTERACTIVE
    const val TYPE_SCREEN_OFF = 16      // SCREEN_NON_INTERACTIVE
    const val TYPE_KEYGUARD_HIDDEN = 18 // KEYGUARD_HIDDEN
    const val TYPE_STOPPED = 23         // ACTIVITY_STOPPED
    const val TYPE_SHUTDOWN = 26        // DEVICE_SHUTDOWN

    /** 本地日的 00:00 对应的 UTC 毫秒（兼容正负 Epoch 偏移） */
    fun dayStart(nowMs: Long, tzOffsetMs: Long): Long {
        val local = nowMs + tzOffsetMs
        val dayIndex = Math.floorDiv(local, DAY_MS)
        return dayIndex * DAY_MS - tzOffsetMs
    }

    /** 最近一个**已结束**的 0–5 点窗口；当前若在 0–5 点内，取前一天的 */
    fun lastCompletedNight(nowMs: Long, tzOffsetMs: Long): Pair<Long, Long> {
        val todayStart = dayStart(nowMs, tzOffsetMs)
        val localHour = Math.floorMod(nowMs + tzOffsetMs, DAY_MS) / HOUR_MS
        val nightEnd = if (localHour < 5) todayStart + 5 * HOUR_MS - DAY_MS else todayStart + 5 * HOUR_MS
        return Pair(nightEnd - 5 * HOUR_MS, nightEnd)
    }

    /** 距上次交互的小时数；无记录返回0（不发"无解锁"样本，避免新装误报），封顶24 */
    fun idleHours(lastInteractiveMs: Long?, nowMs: Long): Double {
        if (lastInteractiveMs == null || lastInteractiveMs <= 0L) return 0.0
        val h = (nowMs - lastInteractiveMs).coerceAtLeast(0L) / HOUR_MS.toDouble()
        return h.coerceAtMost(24.0)
    }

    /**
     * 计算指定时间窗口 [windowStartMs, windowEndMs] 内每个包名的真实前台亮屏毫秒数。
     * - 自动裁剪跨午夜/跨窗口边界的会话
     * - 熄屏（TYPE_SCREEN_OFF）或关机（TYPE_SHUTDOWN）立即截断当前前台计时，杜绝锁屏虚增时长
     */
    fun computeForegroundMsByPkg(
        events: List<RawUsageEvent>,
        windowStartMs: Long,
        windowEndMs: Long,
        excludedPkgs: Set<String> = emptySet()
    ): Map<String, Long> {
        if (windowEndMs <= windowStartMs || events.isEmpty()) return emptyMap()
        val sorted = events.sortedBy { it.tsMs }
        val totals = mutableMapOf<String, Long>()

        var activePkg: String? = null
        var activeSince = 0L
        var screenOn = true

        fun flush(upToMs: Long) {
            val pkg = activePkg
            if (pkg != null && screenOn && pkg !in excludedPkgs) {
                val s = maxOf(activeSince, windowStartMs)
                val e = minOf(upToMs, windowEndMs)
                if (e > s) {
                    totals[pkg] = (totals[pkg] ?: 0L) + (e - s)
                }
            }
            activeSince = upToMs
        }

        for (ev in sorted) {
            if (ev.tsMs > windowEndMs) break
            when (ev.type) {
                TYPE_FG -> {
                    if (activePkg != ev.pkg) {
                        flush(ev.tsMs)
                        activePkg = ev.pkg
                        activeSince = ev.tsMs
                    } else if (!screenOn) {
                        activeSince = ev.tsMs
                    }
                    screenOn = true
                }
                TYPE_BG -> {
                    if (activePkg == ev.pkg) {
                        flush(ev.tsMs)
                        activePkg = null
                    }
                }
                TYPE_SCREEN_OFF, TYPE_SHUTDOWN -> {
                    flush(ev.tsMs)
                    screenOn = false
                    activePkg = null
                }
                TYPE_SCREEN_ON -> {
                    screenOn = true
                    activeSince = ev.tsMs
                }
            }
        }

        if (activePkg != null && screenOn) {
            flush(windowEndMs)
        }
        return totals
    }
}

class UsageStatsCollector(private val context: Context) {

    companion object {
        /** 常见国民应用中文名兜底字典（防止个别机型包可见性受限或应用卸载后只剩英文包名） */
        private val KNOWN_APP_LABELS = mapOf(
            "com.tencent.mm" to "微信",
            "com.tencent.mobileqq" to "QQ",
            "com.ss.android.ugc.aweme" to "抖音",
            "com.ss.android.ugc.aweme.lite" to "抖音极速版",
            "com.smile.gifmaker" to "快手",
            "com.kuaishou.nebula" to "快手极速版",
            "com.ss.android.article.news" to "今日头条",
            "com.ss.android.article.lite" to "今日头条极速版",
            "com.eg.android.AlipayGphone" to "支付宝",
            "com.taobao.taobao" to "淘宝",
            "com.xunmeng.pinduoduo" to "拼多多",
            "com.jingdong.app.mall" to "京东",
            "com.sankuai.meituan" to "美团",
            "com.baidu.searchbox" to "百度",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.qiyi.video" to "爱奇艺",
            "com.tencent.qqlive" to "腾讯视频",
            "com.youku.phone" to "优酷",
            "com.kugou.android" to "酷狗音乐",
            "com.tencent.qqmusic" to "QQ音乐",
            "com.netease.cloudmusic" to "网易云音乐",
            "com.dragon.read" to "番茄免费小说",
            "com.autonavi.minimap" to "高德地图",
            "com.ChinaMobile" to "中国移动",
            "com.sinovatech.unicom.ui" to "中国联通",
            "com.ct.client" to "中国电信",
            "com.android.settings" to "系统设置",
            "com.android.mms" to "短信",
            "com.android.contacts" to "电话/通讯录",
            "com.android.dialer" to "电话",
            "com.android.incallui" to "通话",
            "com.android.camera" to "相机",
            "com.miui.gallery" to "相册",
            "com.huawei.photos" to "图库",
            "com.coloros.gallery3d" to "相册",
            "com.vivo.gallery" to "相册"
        )
    }

    fun hasPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun excludedSystemPackages(): Set<String> {
        val out = mutableSetOf(
            "android",
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.lbe.security.miui",
            context.packageName
        )
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolves = context.packageManager.queryIntentActivities(homeIntent, 0)
            for (ri in resolves) {
                ri.activityInfo?.packageName?.let { out += it }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun resolveAppName(pkg: String): String {
        try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            val label = pm.getApplicationLabel(info).toString().trim()
            if (label.isNotBlank() && label != pkg) return label
        } catch (_: Throwable) {
        }
        return KNOWN_APP_LABELS[pkg] ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    /** 同时返回规则所需的数值样本 + 分软件明细快照；无权限或异常时安全返回空 */
    fun collectFull(
        store: ProfileStore? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<List<Sample>, PhoneUsageSnapshot?> {
        if (!hasPermission()) return emptyList<Sample>() to null
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val tzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
            val dayStart = UsageWindows.dayStart(nowMs, tzOffsetMs)
            val (nightStart, nightEnd) = UsageWindows.lastCompletedNight(nowMs, tzOffsetMs)
            val nowIso = Instant.ofEpochMilli(nowMs).toString()
            val excluded = excludedSystemPackages()

            // 往前多取 72h 事件（既能覆盖最近完结的 0–5 点窗口，也能捕获解锁与最后交互时刻）
            val queryStart = minOf(nightStart - 2 * 3600_000L, nowMs - 72 * 3600_000L)
            val rawEvents = mutableListOf<RawUsageEvent>()
            var keyguardUnlocks = 0
            var screenWakes = 0
            var lastInteractive: Long? = null

            val cursor = usm.queryEvents(queryStart, nowMs)
            if (cursor != null) {
                val e = UsageEvents.Event()
                while (cursor.hasNextEvent()) {
                    cursor.getNextEvent(e)
                    val t = e.timeStamp
                    val pkg = e.packageName ?: ""
                    when (e.eventType) {
                        UsageEvents.Event.ACTIVITY_RESUMED -> {
                            rawEvents += RawUsageEvent(pkg, UsageWindows.TYPE_FG, t)
                            if (lastInteractive == null || t > lastInteractive!!) lastInteractive = t
                        }
                        UsageEvents.Event.ACTIVITY_PAUSED -> {
                            rawEvents += RawUsageEvent(pkg, UsageWindows.TYPE_BG, t)
                        }
                        UsageEvents.Event.SCREEN_INTERACTIVE -> {
                            rawEvents += RawUsageEvent(pkg, UsageWindows.TYPE_SCREEN_ON, t)
                            if (t >= dayStart) screenWakes++
                            if (lastInteractive == null || t > lastInteractive!!) lastInteractive = t
                        }
                        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                            rawEvents += RawUsageEvent(pkg, UsageWindows.TYPE_SCREEN_OFF, t)
                        }
                        UsageEvents.Event.KEYGUARD_HIDDEN -> {
                            if (t >= dayStart) keyguardUnlocks++
                            if (lastInteractive == null || t > lastInteractive!!) lastInteractive = t
                        }
                        UsageEvents.Event.DEVICE_SHUTDOWN -> {
                            rawEvents += RawUsageEvent(pkg, UsageWindows.TYPE_SHUTDOWN, t)
                        }
                    }
                }
            }

            // 部分老人手机未设锁屏（按电源键直接亮屏进桌面，无 KEYGUARD_HIDDEN），此时回退用亮屏次数
            val unlocks = if (keyguardUnlocks > 0) keyguardUnlocks else screenWakes

            // 持久化最新交互时间戳，防止超过 48~72h 未碰手机后事件被系统清理导致断报
            val storedLast = store?.lastInteractiveMs?.takeIf { it > 0L }
            val effectiveLastInteractive = listOfNotNull(lastInteractive, storedLast).maxOrNull()
            if (effectiveLastInteractive != null && store != null && effectiveLastInteractive > store.lastInteractiveMs) {
                store.lastInteractiveMs = effectiveLastInteractive
            }

            // 今日各应用前台亮屏时长（毫秒级精确裁剪，不含系统桌面与 SystemUI）
            var todayByPkg = UsageWindows.computeForegroundMsByPkg(rawEvents, dayStart, nowMs, excluded)

            // 极端 ROM 若事件流为空，兜底读当日 UsageStats（过滤出今日活跃过的应用）
            if (todayByPkg.isEmpty()) {
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dayStart, nowMs)
                if (!stats.isNullOrEmpty()) {
                    todayByPkg = stats
                        .filter { it.packageName !in excluded && it.lastTimeUsed >= dayStart && it.totalTimeInForeground > 0L }
                        .groupBy { it.packageName }
                        .mapValues { (_, list) -> list.maxOf { it.totalTimeInForeground } }
                }
            }

            val totalScreenMin = (todayByPkg.values.sum() / 60_000.0 * 10.0).roundToInt() / 10.0

            // 同名应用合并（如相机多进程），过滤掉 <0.3 分钟（18秒）的瞬时闪过，按时长降序取前 20 个软件
            val appItems = todayByPkg.entries
                .filter { it.value >= 18_000L }
                .map { (pkg, ms) ->
                    AppUsageItem(
                        pkg = pkg,
                        name = resolveAppName(pkg),
                        minutes = (ms / 60_000.0 * 10.0).roundToInt() / 10.0
                    )
                }
                .sortedByDescending { it.minutes }
                .take(20)

            // 深夜 0–5 点使用时长（同样用精确裁剪，彻底杜绝白天时长串入）
            val nightByPkg = UsageWindows.computeForegroundMsByPkg(rawEvents, nightStart, nightEnd, excluded)
            val nightMinutes = (nightByPkg.values.sum() / 60_000.0 * 10.0).roundToInt() / 10.0

            val samples = mutableListOf<Sample>()
            samples += Sample("phone_screen_minutes", nowIso, totalScreenMin, "usage_stats")
            samples += Sample("phone_night_minutes", Instant.ofEpochMilli(nightEnd).toString(), nightMinutes, "usage_stats")
            samples += Sample("phone_unlock_count", nowIso, unlocks.toDouble(), "usage_stats")
            if (effectiveLastInteractive != null) {
                samples += Sample("phone_idle_hours", nowIso, UsageWindows.idleHours(effectiveLastInteractive, nowMs), "usage_stats")
            }

            val dateStr = LocalDate.now(ZoneId.systemDefault()).toString()
            val snapshot = PhoneUsageSnapshot(
                date = dateStr,
                screenMinutes = totalScreenMin,
                unlockCount = unlocks,
                apps = appItems
            )
            samples to snapshot
        } catch (e: Throwable) {
            emptyList<Sample>() to null
        }
    }

    /** 兼容旧调用签名 */
    fun collect(nowMs: Long = System.currentTimeMillis()): List<Sample> = collectFull(null, nowMs).first
}

/**
 * 手机机身存储（ROM）与运行内存（RAM）采集器 —— 免任何权限，100% 机型可用。
 */
class SystemStatsCollector(private val context: Context) {

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0

    fun collect(nowMs: Long = System.currentTimeMillis()): Pair<List<Sample>, MemorySnapshot?> {
        return try {
            val gib = 1024.0 * 1024.0 * 1024.0
            val stat = StatFs(Environment.getDataDirectory().path)
            val stTotal = stat.totalBytes / gib
            val stFree = stat.availableBytes / gib
            val stUsed = (stTotal - stFree).coerceAtLeast(0.0)
            val stPct = if (stTotal > 0) (stUsed / stTotal) * 100.0 else 0.0

            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val ramTotal = mi.totalMem / gib
            val ramAvail = mi.availMem / gib
            val ramUsed = (ramTotal - ramAvail).coerceAtLeast(0.0)
            val ramPct = if (ramTotal > 0) (ramUsed / ramTotal) * 100.0 else 0.0

            val snap = MemorySnapshot(
                storageTotalGb = round1(stTotal),
                storageUsedGb = round1(stUsed),
                storageFreeGb = round1(stFree),
                storageUsedPct = round1(stPct),
                ramTotalGb = round1(ramTotal),
                ramUsedGb = round1(ramUsed),
                ramAvailGb = round1(ramAvail),
                ramUsedPct = round1(ramPct)
            )

            val nowIso = Instant.ofEpochMilli(nowMs).toString()
            val samples = listOf(
                Sample("storage_used_pct", nowIso, snap.storageUsedPct, "system_stats"),
                Sample("storage_free_gb", nowIso, snap.storageFreeGb, "system_stats"),
                Sample("ram_used_pct", nowIso, snap.ramUsedPct, "system_stats")
            )
            samples to snap
        } catch (e: Throwable) {
            emptyList<Sample>() to null
        }
    }
}
