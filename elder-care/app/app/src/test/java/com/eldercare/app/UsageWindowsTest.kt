package com.eldercare.app

import com.eldercare.app.usage.UsageWindows
import org.junit.Assert.assertEquals
import org.junit.Test

/** 使用统计时间窗口的纯逻辑测试（零硬件数据源的正确性基础） */
class UsageWindowsTest {

    private val tz = 8 * 3600_000L // 北京时间

    @Test
    fun dayStart_atUtcEpoch() {
        // UTC 0 点 = 北京 8 点，本地日起点是前一天 16:00Z
        assertEquals(-tz, UsageWindows.dayStart(0L, tz))
    }

    @Test
    fun dayStart_atLocalNoon() {
        val now = 12 * 3600_000L // UTC 12:00 = 北京 20:00
        assertEquals(-tz, UsageWindows.dayStart(now, tz))
    }

    @Test
    fun nightWindow_whenMorning() {
        // 北京 11-18 10:00 → 最近已结束的深夜窗是 11-18 00:00–05:00 本地
        val now = java.time.Instant.parse("2026-11-18T02:00:00Z").toEpochMilli()
        val (start, end) = UsageWindows.lastCompletedNight(now, tz)
        assertEquals(java.time.Instant.parse("2026-11-17T16:00:00Z").toEpochMilli(), start)
        assertEquals(java.time.Instant.parse("2026-11-17T21:00:00Z").toEpochMilli(), end)
    }

    @Test
    fun nightWindow_whenInsideNight_takesPreviousNight() {
        // 北京 11-18 02:00（正在深夜窗内）→ 取 11-17 的 0–5 点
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
}
