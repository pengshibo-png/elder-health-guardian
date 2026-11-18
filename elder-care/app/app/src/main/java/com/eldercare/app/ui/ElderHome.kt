package com.eldercare.app.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 老人端首页。设计原则：
 * 1. 一屏只回答一个问题——"我现在好不好"
 * 2. 不放图表，不超过 3 个指标
 * 3. 字号最小 16sp，主要数字大号，按钮高 68dp
 * 4. 只有一个红色用途：真告警
 *
 * v2：全部数值来自 ElderUiState（真实采集缓存）。
 * 没数据显式说"暂无数据"，绝不显示写死的 72/96/1240。
 */
@Composable
fun ElderHome(
    state: ElderUiState,
    onCall: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Mist)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp)
            .padding(top = 40.dp, bottom = 32.dp)
    ) {
        Text(state.title, style = MaterialTheme.typography.headlineMedium, color = Ink)
        Spacer(Modifier.height(6.dp))
        Text(state.footer, fontSize = 17.sp, color = InkMuted)

        Spacer(Modifier.height(24.dp))

        // 状态卡：只给一个结论，不给过程
        Surface(color = if (state.statusOk) ForestSoft else AmberSoft, shape = RoundedCornerShape(26.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(22.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(14.dp).background(if (state.statusOk) Forest else Amber, CircleShape))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        state.statusText,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.statusOk) Forest else Amber
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(state.freshnessText, fontSize = 16.sp, color = InkMuted)
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        state.metrics.forEachIndexed { i, m ->
            if (i > 0) Spacer(Modifier.height(14.dp))
            MetricTile(
                label = m.label,
                value = m.value,
                unit = m.unit,
                hint = m.hint,
                accent = if (m.hasData) Forest else InkMuted,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(18.dp))

        Surface(color = CardWhite, shape = RoundedCornerShape(22.dp)) {
            Text(
                if (state.statusOk && state.hasAnyData) "都挺好的，不用惦记。有不舒服会告诉家里人。"
                else "数据还没连上。点下面的按钮给家里人打个电话，或让家里人看看设置。",
                modifier = Modifier.padding(22.dp),
                fontSize = 18.sp,
                lineHeight = 28.sp,
                color = Ink
            )
        }

        Spacer(Modifier.height(26.dp))

        BigButton(
            text = "打电话给家人",
            container = Forest,
            content = androidx.compose.ui.graphics.Color.White,
            onClick = onCall
        )

        Spacer(Modifier.height(14.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                "数据没更新？点这里",
                fontSize = 17.sp,
                color = InkMuted,
                modifier = Modifier.clickable { onOpenSettings() }.padding(8.dp)
            )
        }

        Spacer(Modifier.height(28.dp))

        Text(
            "设置",
            modifier = Modifier.fillMaxWidth().clickable { onOpenSettings() }.padding(8.dp),
            fontSize = 13.sp,
            color = InkMuted
        )
    }
}
