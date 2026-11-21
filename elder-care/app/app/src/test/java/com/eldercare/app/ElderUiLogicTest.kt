package com.eldercare.app

import com.eldercare.app.ui.ElderUiLogic
import com.eldercare.app.ui.MetricValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 老人端首页状态推导：绝不显示假数字，本机手机统计不伪装成手表在线 */
class ElderUiLogicTest {

    private val now = java.time.Instant.parse("2026-11-18T02:00:00Z").toEpochMilli()
    private val home = listOf("heart_rate", "spo2", "steps")

    @Test
    fun noData_showsDashAndHonestStatus() {
        val s = ElderUiLogic.derive("奶奶", emptyMap(), home, now)
        assertFalse(s.hasAnyData)
        assertFalse(s.statusOk)
        assertEquals("还没有收到数据", s.statusText)
        assertTrue(s.metrics.all { it.value == "—" && !it.hasData })
        assertEquals("奶奶，今天还好吗", s.title)
    }

    @Test
    fun onlyPhoneSystemMetrics_doesNotFakeWatchConnected() {
        val values = mapOf(
            "phone_screen_minutes" to MetricValue(45.0, now - 60_000L),
            "storage_used_pct" to MetricValue(68.0, now - 60_000L)
        )
        val s = ElderUiLogic.derive("奶奶", values, home, now)
        assertFalse("仅有手机统计时不应谎称手表在线", s.statusOk)
        assertFalse(s.hasAnyData)
        assertEquals("还没有收到数据", s.statusText)
    }

    @Test
    fun freshData_showsRealValues() {
        val values = mapOf(
            "heart_rate" to MetricValue(72.0, now - 3 * 60_000L),
            "spo2" to MetricValue(96.0, now - 3 * 60_000L),
            "steps" to MetricValue(1240.0, now - 30 * 60_000L)
        )
        val s = ElderUiLogic.derive("外婆", values, home, now)
        assertTrue(s.statusOk)
        assertEquals("正在看着你", s.statusText)
        assertEquals("3 分钟前刚更新", s.freshnessText)
        assertEquals("72", s.metrics[0].value)
        assertEquals("1,240", s.metrics[2].value)
        assertEquals("外婆，今天还好吗", s.title)
    }

    @Test
    fun staleData_saysInterrupted() {
        val values = mapOf("heart_rate" to MetricValue(72.0, now - 7 * 3600_000L))
        val s = ElderUiLogic.derive("奶奶", values, home, now)
        assertFalse(s.statusOk)
        assertEquals("数据中断了", s.statusText)
        assertTrue(s.freshnessText.contains("7 小时"))
    }

    @Test
    fun unknownMetricId_skipped() {
        val s = ElderUiLogic.derive("奶奶", emptyMap(), listOf("not_a_metric"), now)
        assertTrue(s.metrics.isEmpty())
    }

    @Test
    fun format_decimals() {
        assertEquals("7.2", ElderUiLogic.format(7.2))
        assertEquals("68", ElderUiLogic.format(68.0))
    }
}
