package com.qoder.tangping.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 涨跌、图表、渐变等语义色，不走 Material 动态色，保证四个页面一致 */
data class AppColors(
    val positive: Color,
    val negative: Color,
    val free: Color,
    val kid: Color,
    val grid: Color,
    val heroTop: Color,
    val heroBottom: Color,
    /** 首页深绿渐变主卡上的前景色：用 onPrimaryContainer 的黑绿字在绿底上看不清 */
    val heroInk: Color,
    val accentTop: Color,
    val accentBottom: Color,
    val segment: List<Color>,
    // ↓ v2.1 美化新增：只影响观感，不参与任何计算
    /** 卡片投影色（带 alpha），让白卡有厚度 */
    val cardShadow: Color,
    /** 卡片内部底部的一层极淡渐变 */
    val cardSheen: Color,
    /** 描边上叠的高光渐变：上亮下暗，暗色下不会变成脏灰边 */
    val cardRim: List<Color>,
    /** 标题行下面那条极淡分隔 */
    val divider: Color,
    /** 标题 emoji 小徽章的底色与描边 */
    val badgeBg: Color,
    val badgeEdge: Color,
    /** 主卡上的装饰柔光 */
    val heroGlow: Color,
    /** 主卡上缘的一圈细高光 */
    val heroRim: Color,
    /** 进度条轨道的内圈暗边 */
    val trackEdge: Color
)

private val LightApp = AppColors(
    positive = Color(0xFF1B7F4B),
    negative = Color(0xFFC0392B),
    free = Color(0xFFE07B39),
    kid = Color(0xFF8E6FC0),
    grid = Color(0xFFE7EDEA),
    heroTop = Color(0xFF128A76),
    heroBottom = Color(0xFF0A5A4E),
    heroInk = Color(0xFFFFF6E9),
    accentTop = Color(0xFFFFB74D),
    accentBottom = Color(0xFFF08A3C),
    segment = listOf(
        Color(0xFF0E7C6B), Color(0xFF3EA898), Color(0xFF6BC4A6),
        Color(0xFFF0A65A), Color(0xFFE2735F), Color(0xFF8E6FC0), Color(0xFF5C8AA6)
    ),
    cardShadow = Color(0x24103A30),
    cardSheen = Color(0x0A102A24),
    cardRim = listOf(Color(0x30FFFFFF), Color(0x14102A24)),
    divider = Color(0xFFEDF2F0),
    badgeBg = Color(0xFFEAF6F1),
    badgeEdge = Color(0xFFD5E9E1),
    heroGlow = Color(0xFFFFFFFF),
    heroRim = Color(0x3CFFFFFF),
    trackEdge = Color(0x14102A24)
)

private val DarkApp = AppColors(
    positive = Color(0xFF6EDBA0),
    negative = Color(0xFFF2A6A0),
    free = Color(0xFFF0A668),
    kid = Color(0xFFB79CE0),
    grid = Color(0xFF22322E),
    heroTop = Color(0xFF0E4A41),
    heroBottom = Color(0xFF06241F),
    heroInk = Color(0xFFF2EFE3),
    accentTop = Color(0xFFE0A45C),
    accentBottom = Color(0xFFB0713A),
    segment = listOf(
        Color(0xFF4FD0B6), Color(0xFF2E9C8C), Color(0xFF7ED9B8),
        Color(0xFFE0A45C), Color(0xFFD07B6B), Color(0xFFB79CE0), Color(0xFF86B4CE)
    ),
    cardShadow = Color(0x66000000),
    cardSheen = Color(0x14FFFFFF),
    cardRim = listOf(Color(0x22FFFFFF), Color(0x0A000000)),
    divider = Color(0xFF223330),
    badgeBg = Color(0xFF1D2E2A),
    badgeEdge = Color(0xFF2C423C),
    heroGlow = Color(0xFF7FE6CE),
    heroRim = Color(0x2E7FE6CE),
    trackEdge = Color(0x40000000)
)

internal val LocalAppColors = staticCompositionLocalOf { LightApp }

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0E7C6B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC5F0E4),
    onPrimaryContainer = Color(0xFF00382E),
    secondary = Color(0xFF8A5A00),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDFB0),
    onSecondaryContainer = Color(0xFF2C1A00),
    background = Color(0xFFF2F6F5),
    onBackground = Color(0xFF171D1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDCE7E3),
    onSurfaceVariant = Color(0xFF5C6663),
    outline = Color(0xFF74807C),
    outlineVariant = Color(0xFFD5DFDB),
    error = Color(0xFFB3261E),
    onError = Color.White
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF63D6BF),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005145),
    onPrimaryContainer = Color(0xFFBDF2E4),
    secondary = Color(0xFFFFC24C),
    onSecondary = Color(0xFF422D00),
    secondaryContainer = Color(0xFF5C4300),
    onSecondaryContainer = Color(0xFFFFDFB0),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFE1E9E5),
    surface = Color(0xFF151D1B),
    onSurface = Color(0xFFE1E9E5),
    surfaceVariant = Color(0xFF22322E),
    onSurfaceVariant = Color(0xFFA9B9B4),
    outline = Color(0xFF7C8B86),
    outlineVariant = Color(0xFF33433F),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410)
)

@Composable
fun TangPingTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (darkTheme) DarkApp else LightApp
    CompositionLocalProvider(LocalAppColors provides colors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = TangPingTypography,
            content = content
        )
    }
}

/** 数字用等宽特性（tnum），金额列对齐不会跳 */
val MoneyFontFeature = "tnum"

/**
 * 主卡大数字用的样式：字号和行高成对给好，数字继续走 tnum 等宽，
 * 中文不加西文负字距。语义上就是「hero 上那个最大的金额」。
 */
val heroNumberStyle = TextStyle(
    fontSize = 34.sp,
    lineHeight = 38.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 0.sp,
    fontFeatureSettings = MoneyFontFeature
)

/** 中文不要用 Material 默认的西文负字距，看起来更舒服 */
private val TangPingTypography = Typography(
    titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, letterSpacing = 0.sp),
    bodySmall = TextStyle(fontSize = 12.sp, letterSpacing = 0.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontSize = 12.sp, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontSize = 11.sp, letterSpacing = 0.2.sp),
    // 只补齐原来空着的 headline / display 档，已有字号语义一律不动
    headlineLarge = heroNumberStyle.copy(fontSize = 40.sp, lineHeight = 44.sp),
    headlineMedium = heroNumberStyle.copy(fontSize = 28.sp, lineHeight = 34.sp),
    headlineSmall = TextStyle(
        fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 0.2.sp
    ),
    displaySmall = heroNumberStyle
)

val appColors: AppColors
    @Composable get() = LocalAppColors.current
