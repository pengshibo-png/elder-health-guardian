package com.eldercare.app.ui

import com.eldercare.app.catalog.MetricCatalog
import java.text.NumberFormat
import java.util.Locale

/**
 * 老人端首页的纯逻辑（无 Android 依赖，JVM 可单测）。
 * 原则：绝不显示假数字。没数据就是"—"，过期就说过期。
 */
data class MetricValue(val value: Double, val tsMs: Long)

data class ElderMetricUi(
    val id: String,
    val label: String,
    val value: String,
    val unit: String,
    val hint: String,
    val hasData: Boolean
)

data class ElderUiState(
    val title: String,
    val statusText: String,
    val freshnessText: String,
    val statusOk: Boolean,
    val hasAnyData: Boolean,
    val metrics: List<ElderMetricUi>,
    val footer: String
)

object ElderUiLogic {

    private const val MIN = 60_000L
    private const val HOUR = 3_600_000L

    fun derive(
        name: String,
        values: Map<String, MetricValue>,
        homeMetrics: List<String>,
        nowMs: Long
    ): ElderUiState {
        val latest = values.values.maxOfOrNull { it.tsMs }
        val gap = if (latest != null) nowMs - latest else Long.MAX_VALUE

        val statusOk = latest != null && gap < 6 * HOUR
        val statusText = when {
            latest == null -> "还没有收到数据"
            gap < 30 * MIN -> "正在看着你"
            gap < 6 * HOUR -> "数据有一阵没更新了"
            else -> "数据中断了"
        }
        val freshnessText = when {
            latest == null -> "手表连接后，这里会自动显示"
            gap < MIN -> "刚刚更新"
            gap < HOUR -> "${gap / MIN} 分钟前刚更新"
            gap < 6 * HOUR -> "上次更新在 ${(gap / HOUR)} 小时前"
            else -> "已 ${(gap / HOUR)} 小时没有数据，请看看手表是否佩戴/有电"
        }

        val metrics = homeMetrics.mapNotNull { id ->
            val def = MetricCatalog.byId(id) ?: return@mapNotNull null
            val mv = values[id]
            if (mv == null) {
                ElderMetricUi(id, def.label, "—", def.unit, "暂无数据", false)
            } else {
                val age = nowMs - mv.tsMs
                val hint = when {
                    age < 30 * MIN -> "刚测的"
                    age < 6 * HOUR -> "${age / HOUR} 小时前测的"
                    else -> "很久没测了"
                }
                ElderMetricUi(id, def.label, format(mv.value), def.unit, hint, true)
            }
        }

        return ElderUiState(
            title = "$name，今天还好吗",
            statusText = statusText,
            freshnessText = freshnessText,
            statusOk = statusOk,
            hasAnyData = values.isNotEmpty(),
            metrics = metrics,
            footer = if (values.isNotEmpty()) "数据来自佩戴的手表" else "还没有收到手表数据，连接后自动显示"
        )
    }

    fun format(v: Double): String {
        return if (v >= 1000) {
            NumberFormat.getIntegerInstance(Locale.CHINA).format(v.toLong())
        } else if (v == v.toLong().toDouble()) {
            v.toLong().toString()
        } else {
            String.format(Locale.CHINA, "%.1f", v)
        }
    }
}
