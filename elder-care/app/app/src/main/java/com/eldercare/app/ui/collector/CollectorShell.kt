package com.eldercare.app.ui.collector

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.catalog.MetricCatalog
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.Capability
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Line
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.ScreenBg
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATabBar
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker
import com.eldercare.app.ui.a.Quote
import com.eldercare.app.usage.UsageStatsCollector

/**
 * 采集端设置页（家属 setup 用）· A 方案细线排版。
 * 老人日常看到的是 ElderHome；这一页从首页"设置"进入。
 */
@Composable
fun CollectorShell(
    capabilities: List<Capability>?,
    probing: Boolean,
    conditions: Set<String>,
    metricsWithData: Int,
    onRequestPermissions: () -> Unit,
    onProbe: () -> Unit,
    onToggleCondition: (String) -> Unit,
    onCall: () -> Unit,
    onOpenUsageSettings: () -> Unit,
    onBack: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().background(ScreenBg)) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> StatusTab(capabilities, probing, metricsWithData, onRequestPermissions, onProbe, onCall, onOpenUsageSettings, onBack)
                1 -> MetricsTab(capabilities, onProbe)
                else -> ConditionsTab(conditions, onToggleCondition)
            }
        }
        ARule()
        ATabBar(listOf("状态", "指标", "档案"), tab) { tab = it }
    }
}

@Composable
private fun KvRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = Ink) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 15.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 16.sp, color = InkMuted)
        Text(value, fontSize = 16.sp, color = valueColor)
    }
}

@Composable
private fun StatusTab(
    capabilities: List<Capability>?,
    probing: Boolean,
    metricsWithData: Int,
    onRequestPermissions: () -> Unit,
    onProbe: () -> Unit,
    onCall: () -> Unit,
    onOpenUsageSettings: () -> Unit,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }
    val usageOk = remember(ctx) { UsageStatsCollector(ctx.applicationContext).hasPermission() }
    val missing = capabilities?.count { it.state == Capability.State.PERMISSION_MISSING } ?: 0
    val statusText = when {
        probing -> "正在检查设备能力…"
        capabilities == null -> "尚未检查"
        missing > 0 -> "还有 $missing 项权限没给"
        else -> "采集正常"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp).padding(top = 44.dp, bottom = 24.dp)
    ) {
        Text("← 回到首页", fontSize = 16.sp, color = Pink,
            modifier = Modifier.clickable { onBack() }.padding(vertical = 8.dp))
        Spacer(Modifier.height(12.dp))
        ATitle("采集端设置")
        Spacer(Modifier.height(12.dp))
        ASub("这台手机负责读取手表数据并上传")

        Spacer(Modifier.height(32.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(if (missing > 0) Pink else Line, CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(statusText, fontSize = 20.sp, color = if (missing > 0) Pink else Ink)
        }
        Spacer(Modifier.height(10.dp))
        ASub(
            if (capabilities == null) "点「重新检查」开始"
            else "已发现 $metricsWithData 项指标有数据"
        )

        Spacer(Modifier.height(30.dp))
        ARule()
        Spacer(Modifier.height(6.dp))

        KvRow("采集频率", "每 15 分钟")
        ARule()
        KvRow("指标总数", "${MetricCatalog.all.size} 项")
        ARule()
        KvRow("有数据的指标", "$metricsWithData 项", if (metricsWithData > 0) Pink else InkMuted)
        ARule()
        KvRow("接口地址", if (store.apiBaseUrl.isBlank()) "在「档案」里配置" else "已配置", if (store.apiBaseUrl.isBlank()) Pink else Ink)
        ARule()
        KvRow("家人电话", store.familyPhone.ifBlank { "在「档案」里填写" }, if (store.familyPhone.isBlank()) Pink else Ink)
        ARule()
        Row(
            Modifier.fillMaxWidth().padding(vertical = 15.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("使用统计权限", fontSize = 16.sp, color = InkMuted)
            Text(
                if (usageOk) "已允许" else "去开启（无需手表）",
                fontSize = 16.sp,
                color = if (usageOk) Ink else Pink,
                modifier = if (usageOk) Modifier else Modifier.clickable { onOpenUsageSettings() }
            )
        }
        ARule()
        KvRow("上次上报", store.lastSyncNote)

        Spacer(Modifier.height(34.dp))
        Kicker("操作")
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("去授权（只需一次）", fontSize = 16.sp, color = Pink,
                modifier = Modifier.clickable { onRequestPermissions() })
            Text("重新检查", fontSize = 16.sp, color = InkMuted,
                modifier = Modifier.clickable { onProbe() })
        }

        Spacer(Modifier.height(36.dp))
        Quote("授权只做一次，\n之后不会再打扰。")

        Spacer(Modifier.height(28.dp))
        ARule()
        Spacer(Modifier.height(18.dp))
        Text("打电话给家人", fontSize = 16.sp, color = Pink,
            modifier = Modifier.clickable { onCall() })
    }
}
