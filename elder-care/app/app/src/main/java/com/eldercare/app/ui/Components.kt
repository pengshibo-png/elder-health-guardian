package com.eldercare.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 状态胶囊：一个圆点 + 一行字，老人只需要看懂颜色 */
@Composable
fun StatusPill(text: String, dotColor: Color, bg: Color, fg: Color) {
    Surface(color = bg, shape = RoundedCornerShape(100.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(12.dp).background(dotColor, CircleShape))
            Spacer(Modifier.width(10.dp))
            Text(text, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** 指标卡：数字最大，单位小一号，标签最弱 */
@Composable
fun MetricTile(
    label: String,
    value: String,
    unit: String,
    hint: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = CardWhite,
        shape = RoundedCornerShape(24.dp),
        shadowElevation = 0.dp
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(accent, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(label, fontSize = 16.sp, color = InkMuted)
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.displayLarge, color = Ink)
                Spacer(Modifier.width(6.dp))
                Text(unit, fontSize = 16.sp, color = InkMuted, modifier = Modifier.padding(bottom = 8.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(hint, fontSize = 14.sp, color = InkMuted)
        }
    }
}

/** 区块标题 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = InkMuted,
        letterSpacing = 0.6.sp
    )
}

/** 大号主按钮，高度 68dp，老人手指好点 */
@Composable
fun BigButton(
    text: String,
    container: Color,
    content: Color,
    onClick: () -> Unit
) {
    Surface(
        color = container,
        shape = RoundedCornerShape(22.dp),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(68.dp)
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(text, color = content, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 信息行：左边标题，右边值 */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = Ink) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 17.sp, color = InkMuted)
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}
