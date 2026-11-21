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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Quote

/**
 * 老人端首页 · 对齐「A · 胭脂宣纸」排版规范：
 * 1. 宣纸底 + 衬线标题 + 1dp 细线分隔，去掉厚重卡片
 * 2. 不放图表，不超过 3 个大字指标（42sp 冷灰蓝数字）
 * 3. 主按钮高 68dp，触控清晰，一键拨打家人电话
 */
@Composable
fun ElderHome(
    state: ElderUiState,
    onCall: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val statusColor = if (state.statusOk) Cool else AlertAmber

    Column(
        Modifier
            .fillMaxSize()
            .background(ScreenBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 32.dp)
    ) {
        ATitle(state.title)
        Spacer(Modifier.height(10.dp))
        Text(state.footer, fontSize = 17.sp, color = InkMuted)

        Spacer(Modifier.height(28.dp))
        ARule()
        Spacer(Modifier.height(20.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(statusColor, CircleShape))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    state.statusText,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = statusColor
                )
                Spacer(Modifier.height(4.dp))
                Text(state.freshnessText, fontSize = 16.sp, color = InkMuted)
            }
        }

        Spacer(Modifier.height(20.dp))
        ARule()

        state.metrics.forEach { m ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 22.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text(m.label, fontSize = 19.sp, color = Ink)
                    Spacer(Modifier.height(4.dp))
                    Text(m.hint, fontSize = 15.sp, color = InkMuted)
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        m.value,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.Light,
                        color = if (m.hasData) Cool else InkMuted
                    )
                    if (m.unit.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            m.unit,
                            fontSize = 16.sp,
                            color = InkMuted,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                }
            }
            ARule()
        }

        Spacer(Modifier.height(30.dp))

        Quote(
            if (state.statusOk && state.hasAnyData) "都挺好，\n不用惦记。"
            else "还没连上数据，\n有事随时给家里打电话。",
            muted = !(state.statusOk && state.hasAnyData)
        )

        Spacer(Modifier.height(32.dp))

        Surface(
            color = Pink,
            shape = RoundedCornerShape(8.dp),
            onClick = onCall,
            modifier = Modifier.fillMaxWidth().height(68.dp)
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("打电话给家人", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp)
            }
        }

        Spacer(Modifier.height(18.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "数据没更新？点这里检查",
                fontSize = 16.sp,
                color = Pink,
                modifier = Modifier.clickable { onOpenSettings() }.padding(vertical = 10.dp)
            )
            Text(
                "家属设置",
                fontSize = 15.sp,
                color = InkMuted,
                modifier = Modifier.clickable { onOpenSettings() }.padding(vertical = 10.dp)
            )
        }
    }
}
