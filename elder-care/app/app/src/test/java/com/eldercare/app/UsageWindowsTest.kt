package com.eldercare.app

import com.eldercare.app.usage.RawUsageEvent
import com.eldercare.app.usage.UsageWindows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 使用统计时间窗口与前后台事件精确裁剪的纯逻辑测试 */
class UsageWindowsTest {

    private val tz = 8 * 3600_000L // 北京时间
    private val min = 60_000L

    @Test
    fun dayStart_atUtcEpoch() {
        assertEquals(-tz, UsageWindows.dayStart(0L, tz))
    }

    @Test
    fun dayStart_atLocalNoon() {
        val now = 12 * 3600_000L
        assertEquals(-tz, UsageWindows.dayStart(now, tz))
    }

    @Test
    fun nightWindow_whenMorning() {
        val now = java.time.Instant.parse("2026-11-18T02:00:00Z").toEpochMilli()
        val (start, end) = UsageWindows.lastCompletedNight(now, tz)
        assertEquals(java.time.Instant.parse("2026-11-17T16:00:00Z").toEpochMilli(), start)
        assertEquals(java.time.Instant.parse("2026-11-17T21:00:00Z").toEpochMilli(), end)
    }

    @Test
    fun nightWindow_whenInsideNight_takesPreviousNight() {
        val now = java.time.Instant.parse("2026-11-17T18:00:00Z").toEpochMilli()
        val (start, end) = UsageWindows.lastCompletedNight(now, tz)
        assertEquals(java.time.Instant.parse("2026-11-16T16:00:00Z").toEpochMilli(), start)
        assertEquals(java.time.Instant.parse("2026-11-16T21:00:00Z").toEpochMilli(), end)
    }

    @Test
    fun idleHours_nullMeansNoSample() {
        assertEquals(0.0, UsageWindows.idleHours(null, 1000L), 0.0001)
    }

    @Test
    fun idleHours_sixAndHalf() {
        val now = 100 * 3600_000L
        assertEquals(6.5, UsageWindows.idleHours(now - (6.5 * 3600_000L).toLong(), now), 0.0001)
    }

    @Test
    fun idleHours_cappedAt24() {
        val now = 100 * 3600_000L
        assertEquals(24.0, UsageWindows.idleHours(now - 30 * 3600_000L, now), 0.0001)
    }

    @Test
    fun idleHours_futureTimestampClampedToZero() {
        assertEquals(0.0, UsageWindows.idleHours(2000L, 1000L), 0.0001)
    }

    @Test
    fun computeForegroundMsByPkg_clipsCrossMidnightAndExcludesDaytimeFromNight() {
        val midnight = 1_000_000_000L
        val nightEnd = midnight + 5 * 60 * min
        val dayNoon = midnight + 12 * 60 * min

        val events = listOf(
            // 23:50 打开抖音，00:25 退出 → 落入 [00:00, 05:00] 仅应算 25 分钟
            RawUsageEvent("com.ss.android.ugc.aweme", UsageWindows.TYPE_FG, midnight - 10 * min),
            RawUsageEvent("com.ss.android.ugc.aweme", UsageWindows.TYPE_BG, midnight + 25 * min),
            // 白天 10:00–11:00 用微信 60 分钟 → 深夜窗必须是 0 分钟，全天窗是 60 分钟
            RawUsageEvent("com.tencent.mm", UsageWindows.TYPE_FG, midnight + 10 * 60 * min),
            RawUsageEvent("com.tencent.mm", UsageWindows.TYPE_BG, midnight + 11 * 60 * min),
            // 系统桌面在排除列表内，不计入应用时长
            RawUsageEvent("com.miui.home", UsageWindows.TYPE_FG, midnight + 11 * 60 * min),
            RawUsageEvent("com.miui.home", UsageWindows.TYPE_BG, midnight + 11 * 60 * min + 30 * min)
        )

        val night = UsageWindows.computeForegroundMsByPkg(events, midnight, nightEnd, setOf("com.miui.home"))
        assertEquals(25 * min, night["com.ss.android.ugc.aweme"] ?: 0L)
        assertFalse("白天微信时长绝不能串入深夜窗口", night.containsKey("com.tencent.mm"))

        val today = UsageWindows.computeForegroundMsByPkg(events, midnight, dayNoon, setOf("com.miui.home"))
        assertEquals(25 * min, today["com.ss.android.ugc.aweme"] ?: 0L)
        assertEquals(60 * min, today["com.tencent.mm"] ?: 0L)
        assertFalse(today.containsKey("com.miui.home"))
    }

    @Test
    fun computeForegroundMsByPkg_screenOffStopsCountingImmediately() {
        val t0 = 1_000_000L
        val events = listOf(
            RawUsageEvent("com.tencent.mm", UsageWindows.TYPE_FG, t0),
            // 15 分钟后直接按电源键锁屏，未触发 ACTIVITY_PAUSED，之后放了 3 小时
            RawUsageEvent("android", UsageWindows.TYPE_SCREEN_OFF, t0 + 15 * min)
        )
        val map = UsageWindows.computeForegroundMsByPkg(events, t0, t0 + 180 * min)
        assertEquals(15 * min, map["com.tencent.mm"] ?: 0L)
    }
}
