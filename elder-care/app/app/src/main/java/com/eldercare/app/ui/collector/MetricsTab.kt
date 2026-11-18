package com.eldercare.app.ui.collector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.eldercare.app.catalog.MetricCatalog
import com.eldercare.app.health.Capability
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.a.AMetricLineOrEmpty
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker

/** 采集端指标页：全部 28 项，按设备探测结果给占位说明 */
@Composable
fun MetricsTab(capabilities: List<Capability>?, onProbe: () -> Unit) {
    val capMap = capabilities?.associateBy { it.metricId } ?: emptyMap()
    val available = capMap.values.count { it.state == Capability.State.DATA_AVAILABLE }
    val missing = capMap.values.count { it.state == Capability.State.PERMISSION_MISSING }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp).padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle("全部指标")
        Spacer(Modifier.height(12.dp))
        ASub(
            "共 ${MetricCatalog.all.size} 项，$available 项有数据" +
                if (missing > 0) "，$missing 项待授权" else ""
        )

        Spacer(Modifier.height(16.dp))
        Text("重新检查设备能力", fontSize = 15.sp, color = Pink,
            modifier = Modifier.clickable { onProbe() })

        Spacer(Modifier.height(28.dp))

        MetricCatalog.all.groupBy { it.group }.forEach { (group, metrics) ->
            Kicker(group.label)
            Spacer(Modifier.height(10.dp))
            ARule()
            metrics.forEach { m ->
                val cap = capMap[m.id]
                val placeholder = when (cap?.state) {
                    Capability.State.DATA_AVAILABLE -> "有数据"
                    Capability.State.PERMISSION_MISSING -> "未授权"
                    Capability.State.SUPPORTED_NO_DATA -> "设备未提供"
                    Capability.State.UNSUPPORTED -> "不支持"
                    null -> if (m.hcRecord.isEmpty()) "本机统计" else "待检查"
                }
                AMetricLineOrEmpty(
                    label = m.label,
                    value = null,
                    unit = m.unit,
                    placeholder = placeholder
                )
                ARule()
            }
            Spacer(Modifier.height(24.dp))
        }

        ASub("「设备未提供」和「未授权」不是一回事：前者要换设备，后者只需授权一次。")
    }
}
