package com.eldercare.app.ui.a

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.ui.Cool
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Line
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.PinkSoft
import com.eldercare.app.ui.ScreenBg
import com.eldercare.app.ui.Serif

/** 页面顶部的小标签：全大写、字距拉开、颜色最弱 */
@Composable
fun Kicker(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        color = InkMuted,
        letterSpacing = 2.sp
    )
}

/** 衬线大标题，允许换行，行距放宽 */
@Composable
fun ATitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.headlineMedium,
        color = Ink
    )
}

@Composable
fun ASub(text: String) {
    Text(text, fontSize = 15.sp, color = InkMuted, lineHeight = 22.sp)
}

/** 1dp 细线——A 方案用线代替卡片 */
@Composable
fun ARule(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Line))
}

/** 指标行：左标签，右数字，中间靠留白 */
@Composable
fun AMetricLine(
    label: String,
    value: String,
    unit: String,
    valueColor: Color = Cool
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(label, fontSize = 16.sp, color = InkMuted, letterSpacing = 1.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontSize = 34.sp, color = valueColor, fontWeight = FontWeight.Light)
            Spacer(Modifier.width(6.dp))
            Text(unit, fontSize = 14.sp, color = InkMuted, modifier = Modifier.padding(bottom = 5.dp))
        }
    }
}

/**
 * 指标行（带占位）：拿不到数据时右侧显示"暂无数据"，
 * 而不是把这一行藏起来——藏着会让人以为设备没这项能力。
 */
@Composable
fun AMetricLineOrEmpty(
    label: String,
    value: String?,
    unit: String,
    placeholder: String = "暂无数据"
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(label, fontSize = 16.sp, color = InkMuted, letterSpacing = 1.sp)
        if (value == null) {
            Text(placeholder, fontSize = 15.sp, color = InkMuted.copy(alpha = 0.7f))
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, fontSize = 34.sp, color = Cool, fontWeight = FontWeight.Light)
                if (unit.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(unit, fontSize = 14.sp, color = InkMuted, modifier = Modifier.padding(bottom = 5.dp))
                }
            }
        }
    }
}

/** 引语：A 方案的签名元素，衬线、字距大、颜色冷 */
@Composable
fun Quote(text: String, muted: Boolean = false) {
    Text(
        text = text,
        fontFamily = Serif,
        fontSize = 21.sp,
        lineHeight = 34.sp,
        letterSpacing = 2.sp,
        color = if (muted) InkMuted else Cool
    )
}

/** 药丸标签：选中=胭脂底，未选=细线描边 */
@Composable
fun AChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(if (selected) PinkSoft else Color.Transparent, RoundedCornerShape(100.dp))
            .then(
                if (selected) Modifier
                else Modifier.border(1.dp, Line, RoundedCornerShape(100.dp))
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text,
            fontSize = 15.sp,
            color = if (selected) Pink else InkMuted,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

/**
 * 底部导航：只有文字和一条下划线，没有图标。
 * 触控高度 56dp、字号 15sp —— 网页稿的 12px 在真机上太小。
 */
@Composable
fun ATabBar(items: List<String>, current: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(ScreenBg)
            .padding(horizontal = 12.dp)
            .height(58.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { index, label ->
            val active = index == current
            Column(
                Modifier
                    .clickable { onSelect(index) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    label,
                    fontSize = 15.sp,
                    maxLines = 1,
                    letterSpacing = 1.sp,
                    color = if (active) Pink else InkMuted,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal
                )
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier
                        .width(if (active) 20.dp else 0.dp)
                        .height(1.dp)
                        .background(Pink)
                )
            }
        }
    }
}

/** 顶部一条 1dp 线，用于导航与内容的分隔 */
@Composable
fun ATopHairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
}

/** 居中的弱提示 */
@Composable
fun AHint(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().wrapContentSize(),
        fontSize = 16.sp,
        color = InkMuted,
        textAlign = TextAlign.Center,
        lineHeight = 24.sp
    )
}
