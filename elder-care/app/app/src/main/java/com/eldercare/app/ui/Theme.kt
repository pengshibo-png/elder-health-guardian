package com.eldercare.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * A · 胭脂宣纸
 *
 * 色彩取自确认稿：宣纸底 + 胭脂批注 + 冷灰蓝承载数字。
 * 一屏里暖色只出现在"需要人看一眼"的地方，其余交给冷色和留白。
 */
val Ink = Color(0xFF2A2320)
val InkMuted = Color(0xFF8C817C)
val Paper = Color(0xFFFAF5F3)
val ScreenBg = Color(0xFFFDFBFA)

val Pink = Color(0xFFD2657F)
val PinkSoft = Color(0xFFF6DDE4)
val PinkWash = Color(0xFFFBEEF1)

val Cool = Color(0xFF3A505C)
val Line = Color(0xFFE8DFDB)

/** 告警用色：比纯红克制，仍然第一眼能认出 */
val AlertAmber = Color(0xFFB4722A)
val AlertAmberWash = Color(0xFFFBF0E2)

// ---- 兼容旧命名（采集端等多处引用），统一指向新色板 ----
val Mist = Paper
val CardWhite = ScreenBg
val Forest = Pink
val ForestSoft = PinkSoft
val Amber = AlertAmber
val AmberSoft = AlertAmberWash
val HairLine = Line
val Danger = Color(0xFFB0473C)

val Serif = FontFamily.Serif

private val Colors = lightColorScheme(
    primary = Pink,
    onPrimary = Color.White,
    secondary = Cool,
    background = Paper,
    onBackground = Ink,
    surface = ScreenBg,
    onSurface = Ink,
)

/**
 * 字号按适老化底线设定：
 * 正文 17sp、标签 14sp、数字 40sp+。网页稿里的 10–12px 不照搬。
 */
private val Type = Typography(
    displayLarge = TextStyle(
        fontFamily = Serif, fontSize = 46.sp, fontWeight = FontWeight.Light,
        lineHeight = 50.sp, letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = Serif, fontSize = 30.sp, fontWeight = FontWeight.Normal,
        lineHeight = 42.sp, letterSpacing = 1.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = Serif, fontSize = 25.sp, fontWeight = FontWeight.Normal,
        lineHeight = 34.sp, letterSpacing = 0.5.sp
    ),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Medium, lineHeight = 27.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, lineHeight = 25.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 27.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp),
    labelMedium = TextStyle(fontSize = 14.sp, letterSpacing = 1.sp),
)

@Composable
fun ElderCareTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type, content = content)
}
