package com.qoder.tangping.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.data.CityTarget
import com.qoder.tangping.domain.YearPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

val moneyStyle = TextStyle(fontFeatureSettings = MoneyFontFeature)

/**
 * 图表纵轴的宽度，刻度文字和画布里的留白共用这一个值。
 * v4.0 从 46dp 放宽到 58dp：刻度改成固定三位小数（v4.0），「1,234.568万」在 10sp 下要 55dp 左右，
 * 原来那点宽度会把刻度压成「1,234.5…」—— 轴上的数被省略号吃掉，比图挤窄一点严重得多。
 */
private val ChartAxisWidth = 58.dp
/** 图表上下留白，用 Dp 是为了让刻度文字和 Canvas 里的网格线对得上 */
private val ChartVPad = 5.dp

/** 按压时轻微缩一下，所有可点的控件共用这一套手感 */
@Composable
private fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = tween(130), label = "pressScale"
    )
    return scale
}

@Composable
fun CardShell(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surface,
    border: Color = MaterialTheme.colorScheme.outlineVariant,
    radius: Dp = 20.dp,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = appColors
    val shape = RoundedCornerShape(radius)
    Column(
        modifier.fillMaxWidth()
            // 一层柔投影 + 底部极淡渐变：卡片从背景里「浮」起来，但不带硬边
            .shadow(6.dp, shape, ambientColor = c.cardShadow, spotColor = c.cardShadow)
            .clip(shape)
            .background(container)
            .background(Brush.verticalGradient(listOf(Color.Transparent, c.cardSheen)))
            .border(1.dp, border, shape)
            // 叠一圈上亮下暗的细高光，暗色下描边不会糊成脏灰
            .border(1.dp, Brush.verticalGradient(c.cardRim), shape)
            .padding(padding),
        content = content
    )
}

/** 标题里的 emoji：放进淡底圆角小徽章，跟卡片语言一致 */
@Composable
private fun IconBadge(emoji: String) {
    val c = appColors
    Box(
        Modifier.size(30.dp).clip(RoundedCornerShape(11.dp))
            .background(c.badgeBg).border(1.dp, c.badgeEdge, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center
    ) { Text(emoji, fontSize = 15.sp, lineHeight = 17.sp) }
}

@Composable
fun SectionCard(
    title: String,
    subtitle: String? = null,
    icon: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = appColors
    CardShell(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        border = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(4.dp).height(26.dp).clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(c.heroTop, c.accentTop)))
            )
            Spacer(Modifier.width(9.dp))
            if (icon != null) {
                IconBadge(icon)
                Spacer(Modifier.width(9.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    lineHeight = 22.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        fontSize = 12.sp, lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (action != null) {
                Spacer(Modifier.width(6.dp))
                action()
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = c.divider, thickness = 0.8.dp)
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
fun GradientHero(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = appColors
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .shadow(10.dp, shape, ambientColor = c.cardShadow, spotColor = c.cardShadow)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(c.heroTop, c.heroBottom)))
            .border(1.dp, Brush.verticalGradient(listOf(c.heroRim, Color.Transparent)), shape)
    ) {
        // 装饰层：两团柔光 + 右下角两道同心圆弧，透明度都很低，不抢文字
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                Brush.radialGradient(
                    radius = max(w, h) * 0.75f,
                    center = Offset(w * 0.88f, h * 0.06f),
                    colors = listOf(c.heroGlow.copy(alpha = 0.20f), Color.Transparent)
                )
            )
            drawRect(
                Brush.radialGradient(
                    radius = max(w, h) * 0.55f,
                    center = Offset(w * 0.04f, h * 1.02f),
                    colors = listOf(c.accentTop.copy(alpha = 0.14f), Color.Transparent)
                )
            )
            val arc = Path().apply {
                addRoundRect(
                    RoundRect(
                        Rect(w * 0.62f, h * 0.28f, w * 1.34f, h * 1.62f),
                        CornerRadius(w * 0.4f, w * 0.4f)
                    )
                )
            }
            drawPath(arc, c.heroInk.copy(alpha = 0.07f), style = Stroke(1.6f))
            drawPath(
                Path().apply {
                    addRoundRect(
                        RoundRect(
                            Rect(w * 0.74f, h * 0.16f, w * 1.46f, h * 1.74f),
                            CornerRadius(w * 0.4f, w * 0.4f)
                        )
                    )
                },
                c.heroInk.copy(alpha = 0.05f), style = Stroke(1.2f)
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp), content = content)
    }
}

@Composable
fun NumField(
    value: Double,
    onValueChange: (Double) -> Unit,
    label: String,
    suffix: String = "",
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    supporting: String? = null
) {
    var text by remember { mutableStateOf(numText(value)) }
    LaunchedEffect(value) { if (parseNum(text) != value) text = numText(value) }
    Column(modifier) {
        OutlinedTextField(
            value = text,
            onValueChange = { raw ->
                val cleaned = raw.filter { it.isDigit() || it == '.' || it == '-' }
                if (cleaned != raw) return@OutlinedTextField
                text = cleaned
                onValueChange(parseNum(cleaned))
            },
            label = { Text(label, fontSize = 13.sp) },
            suffix = if (suffix.isNotEmpty()) {
                { Text(suffix, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = singleLine,
            shape = RoundedCornerShape(16.dp),
            textStyle = moneyStyle.copy(fontSize = 15.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (supporting != null) {
            Text(
                supporting, fontSize = 11.sp, lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 3.dp)
            )
        }
    }
}

@Composable
fun TextFieldRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null
) {
    Column(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label, fontSize = 13.sp) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (supporting != null) {
            Text(
                supporting, fontSize = 11.sp, lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 3.dp)
            )
        }
    }
}

@Composable
fun Stepper(label: String, value: Int, onValueChange: (Int) -> Unit, min: Int, max: Int, unit: String = "") {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 19.sp)
        StepButton("−", enabled = value > min) { onValueChange(value - 1) }
        Text(
            if (unit.isEmpty()) "$value" else "$value $unit",
            Modifier.width(if (unit.isEmpty()) 56.dp else 78.dp),
            textAlign = TextAlign.Center,
            style = moneyStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)
        )
        StepButton("+", enabled = value < max) { onValueChange(value + 1) }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val shape = RoundedCornerShape(33)
    val off = scheme.surfaceVariant.copy(alpha = 0.45f)
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .size(32.dp).clip(shape)
            .background(
                if (enabled) Brush.verticalGradient(listOf(scheme.surfaceVariant, c.divider))
                else Brush.verticalGradient(listOf(off, off))
            )
            .border(1.dp, if (enabled) c.badgeEdge else c.divider, shape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                enabled = enabled, onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = 17.sp, fontWeight = FontWeight.Medium,
            color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}

@Composable
fun KeyRow(k: String, v: String, bold: Boolean = false, color: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            v, fontSize = if (bold) 15.sp else 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            color = color, style = moneyStyle
        )
    }
}

@Composable
fun LinkText(text: String, onClick: () -> Unit, color: Color = MaterialTheme.colorScheme.primary, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Text(
        text, fontSize = 13.sp, color = color, fontWeight = FontWeight.Medium,
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(9.dp))
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                onClick = onClick
            )
            .padding(horizontal = 6.dp, vertical = 3.dp)
    )
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val shape = RoundedCornerShape(50)
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer else Color.Transparent,
        animationSpec = tween(180), label = "chipBg"
    )
    val edge by animateColorAsState(
        targetValue = if (selected) scheme.primary else scheme.outlineVariant,
        animationSpec = tween(180), label = "chipEdge"
    )
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .padding(end = 6.dp, bottom = 6.dp)
            .clip(shape).background(bg)
            .border(1.dp, edge, shape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            fontSize = 12.sp, lineHeight = 16.sp,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = appColors
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(if (enabled) 6.dp else 0.dp, shape, ambientColor = c.cardShadow, spotColor = c.cardShadow)
            .clip(shape)
            .background(
                if (enabled) Brush.verticalGradient(listOf(c.heroTop, c.heroBottom))
                else Brush.verticalGradient(listOf(c.grid, c.grid))
            )
            // 上缘一道极窄高光，按钮就不是一块纯色了
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = if (enabled) 0.16f else 0.06f), Color.Transparent)
                )
            )
            .border(1.dp, if (enabled) c.heroBottom.copy(alpha = 0.45f) else c.divider, shape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                enabled = enabled, onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold, lineHeight = 20.sp
        )
    }
}

@Composable
fun Pill(text: String, background: Color, foreground: Color) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.clip(shape).background(background)
            // 同色系一圈淡边，浅色底上也看得清轮廓
            .border(1.dp, foreground.copy(alpha = 0.28f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) { Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = foreground, fontWeight = FontWeight.Medium) }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "确定",
    danger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp) },
        text = { Text(message, fontSize = 14.sp, lineHeight = 21.sp) },
        shape = RoundedCornerShape(22.dp),
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirmLabel,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 二次确认：把被删对象的名字和金额写清楚，避免误删 */
@Composable
fun DeleteConfirm(what: String, detail: String?, warning: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = "确认删除$what？",
        message = "删除对象：$detail\n\n$warning\n这一步不能撤销。",
        confirmLabel = "确认删除",
        danger = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

@Composable
fun ProgressBar(fraction: Float, height: Dp = 14.dp, color: Color? = null, track: Color? = null) {
    val c = appColors
    val target = fraction.coerceIn(0f, 1f)
    val f by animateFloatAsState(targetValue = target, animationSpec = tween(500), label = "progress")
    val shape = RoundedCornerShape(height)
    val shown = if (f <= 0f) 0f else max(f, 0.03f)
    Box(
        Modifier.fillMaxWidth().height(height).clip(shape)
            .background(track ?: c.grid)
            // 轨道内圈一层暗边，看起来是「槽」而不是「灰条」
            .border(1.dp, c.trackEdge, shape)
    ) {
        Box(
            Modifier.fillMaxWidth(shown).fillMaxHeight().clip(shape)
                .background(
                    Brush.horizontalGradient(
                        listOf(color ?: c.accentTop, color ?: c.accentBottom)
                    )
                )
        ) {
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.22f), Color.Transparent, Color.Black.copy(alpha = 0.06f))
                    )
                )
            )
        }
    }
}

@Composable
fun StackedBar(parts: List<Pair<String, Double>>, height: Dp = 12.dp) {
    val c = appColors
    val total = parts.sumOf { it.second }.coerceAtLeast(1.0)
    Row(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height)),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        parts.filter { it.second > 0 }.forEachIndexed { i, part ->
            val w = (part.second / total).toFloat()
            val seg = c.segment.getOrElse(i) { c.heroTop }
            Box(
                Modifier.weight(max(w, 0.001f)).fillMaxHeight()
                    // 每段自己有点上下层次，整条棒不再是一片平色
                    .background(Brush.verticalGradient(listOf(lerp(seg, Color.White, 0.22f), seg)))
            )
        }
    }
}

@Composable
fun EmptyState(emoji: String, title: String, hint: String) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 小插图感：外圈一层淡底圆环，内圈一个圆片，emoji 坐在中间
        Box(Modifier.size(64.dp).clip(CircleShape).background(c.grid.copy(alpha = 0.55f))) {
            Box(
                Modifier.size(46.dp).align(Alignment.Center).clip(CircleShape)
                    .background(scheme.surfaceVariant.copy(alpha = 0.55f))
                    .border(1.dp, c.divider, CircleShape),
                contentAlignment = Alignment.Center
            ) { Text(emoji, fontSize = 22.sp, lineHeight = 24.sp) }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
        Text(
            hint, fontSize = 12.sp, lineHeight = 17.sp,
            color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 2.dp)
        )
    }
}

data class ChartLine(val name: String, val color: Color, val values: List<Double>)

/**
 * 折线图：左侧带「万/亿」刻度、曲线用单调三次插值（不会甩出数据范围、不会拱进负值区）、
 * 首条保留渐变填充、终点实心点，markerAge 给定时画一条虚线标记。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrendChart(lines: List<ChartLine>, ages: List<Int>, height: Dp = 190.dp, markerAge: Int? = null) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = ages.size
    if (n < 2) return
    val lo = minOf(0.0, lines.minOf { it.values.min() })
    val hi = max(1.0, lines.maxOf { it.values.max() } * 1.08)

    Column(Modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            lines.forEach { l ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(12.dp).height(4.dp).clip(CircleShape).background(l.color))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        l.name, fontSize = 11.sp, lineHeight = 13.sp,
                        color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(height)) {
            Canvas(Modifier.matchParentSize()) {
                val axisPx = ChartAxisWidth.toPx() + 6.dp.toPx()
                val left = axisPx
                val right = size.width - 3f
                val top = ChartVPad.toPx()
                val bottom = size.height - ChartVPad.toPx()
                fun x(i: Int) = left + (right - left) * i / (n - 1)
                fun y(v: Double) = bottom - (bottom - top) * ((v - lo) / (hi - lo)).toFloat()

                val xs = FloatArray(n) { x(it) }
                for (g in 0..4) {
                    val gy = top + (bottom - top) * g / 4f
                    drawLine(c.grid, Offset(left - 4f, gy), Offset(right, gy), 1f)
                }
                if (lo < 0) {
                    drawLine(scheme.outlineVariant, Offset(left - 4f, y(0.0)), Offset(right, y(0.0)), 1.6f)
                }

                markerAge?.let { age ->
                    val mi = ages.indexOfFirst { it >= age }.takeIf { it >= 0 }
                    if (mi != null) {
                        drawLine(
                            c.accentBottom.copy(alpha = 0.8f),
                            Offset(x(mi), top), Offset(x(mi), bottom),
                            strokeWidth = 1.8f, cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 7f))
                        )
                    }
                }

                lines.forEachIndexed { idx, line ->
                    if (line.values.size != n) return@forEachIndexed
                    val ys = FloatArray(n) { y(line.values[it]) }
                    val curve = curvePath(xs, ys)
                    if (idx == 0) {
                        val baseY = y(max(0.0, lo))
                        val fill = Path().apply {
                            moveTo(xs[0], baseY)
                            lineTo(xs[0], ys[0])
                            addMonotoneCurve(xs, ys)
                            lineTo(xs[n - 1], baseY)
                            close()
                        }
                        drawPath(
                            fill,
                            Brush.verticalGradient(
                                listOf(line.color.copy(alpha = 0.32f), line.color.copy(alpha = 0.03f))
                            )
                        )
                    }
                    drawPath(
                        curve, line.color,
                        style = Stroke(
                            width = if (idx == 0) 4f else 2.6f,
                            cap = StrokeCap.Round, join = StrokeJoin.Round
                        )
                    )
                    // 每年一个小点，终点加一个空心环
                    line.values.forEachIndexed { i, _ ->
                        if (i % 5 == 0 || i == n - 1) {
                            drawCircle(scheme.surface, 4f, Offset(xs[i], ys[i]))
                            drawCircle(line.color, 4f, Offset(xs[i], ys[i]), style = Stroke(width = 2.4f))
                        }
                    }
                    // 终点：一圈柔光 + 实心点
                    drawCircle(line.color.copy(alpha = 0.22f), 10f, Offset(xs[n - 1], ys[n - 1]))
                    drawCircle(scheme.surface, 6.4f, Offset(xs[n - 1], ys[n - 1]))
                    drawCircle(line.color, 6f, Offset(xs[n - 1], ys[n - 1]))
                }
            }
            for (g in 0..4) {
                val v = hi - (hi - lo) * g / 4.0
                Text(
                    wan(v), fontSize = 10.sp, lineHeight = 12.sp,
                    color = scheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                    style = moneyStyle,
                    modifier = Modifier.align(Alignment.TopStart)
                        .width(ChartAxisWidth)
                        .offset(y = ChartVPad + (height - ChartVPad * 2f) * (g / 4f) - 6.dp)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = ChartAxisWidth + 6.dp, top = 6.dp)) {
            Text("${ages.first()}岁", Modifier.weight(1f), fontSize = 11.sp, color = scheme.onSurfaceVariant)
            Text(
                "${ages[ages.size / 2]}岁", Modifier.weight(1f), fontSize = 11.sp, textAlign = TextAlign.Center,
                color = scheme.onSurfaceVariant
            )
            Text(
                "${ages.last()}岁", Modifier.weight(1f), fontSize = 11.sp, textAlign = TextAlign.End,
                color = scheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 单调三次插值（Fritsch–Carlson）：控制点的斜率被限制在相邻两段斜率之内，
 * 曲线只会「顺」不会「冲」，不会造出数据里不存在的高低点。
 */
private fun monotoneTangents(xs: FloatArray, ys: FloatArray): FloatArray {
    val n = xs.size
    val m = FloatArray(n)
    if (n < 2) return m
    val d = FloatArray(n - 1) { i -> (ys[i + 1] - ys[i]) / max(xs[i + 1] - xs[i], 1e-6f) }
    m[0] = d[0]
    m[n - 1] = d[n - 2]
    for (i in 1 until n - 1) {
        m[i] = if (d[i - 1] * d[i] <= 0f) 0f else {
            val avg = (d[i - 1] + d[i]) / 2f
            val lim = 3f * min(abs(d[i - 1]), abs(d[i]))
            if (abs(avg) > lim) {
                if (avg >= 0f) lim else -lim
            } else avg
        }
    }
    return m
}

/** 从当前位置开始把曲线画进 path（调用方负责先 moveTo 到第一个点） */
private fun Path.addMonotoneCurve(xs: FloatArray, ys: FloatArray) {
    val m = monotoneTangents(xs, ys)
    for (i in 0 until xs.size - 1) {
        val dx = (xs[i + 1] - xs[i]) / 3f
        cubicTo(
            xs[i] + dx, ys[i] + m[i] * dx,
            xs[i + 1] - dx, ys[i + 1] - m[i + 1] * dx,
            xs[i + 1], ys[i + 1]
        )
    }
}

private fun curvePath(xs: FloatArray, ys: FloatArray): Path =
    Path().apply { moveTo(xs[0], ys[0]); addMonotoneCurve(xs, ys) }

@Composable
fun YearTable(points: List<YearPoint>, every: Int = 5) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val rows = points.filterIndexed { i, _ -> i % every == 0 || i == points.lastIndex }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            listOf("年龄", "家庭总资产", "可自由支取").forEachIndexed { i, t ->
                Text(
                    t,
                    Modifier.weight(if (i == 0) 1f else 1.6f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurfaceVariant,
                    textAlign = if (i == 0) TextAlign.Start else TextAlign.End
                )
            }
        }
        rows.forEach { p ->
            HorizontalDivider(color = c.divider, thickness = 0.7.dp)
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text("${p.age}岁", Modifier.weight(1f), fontSize = 12.sp)
                Text(wan(p.total), Modifier.weight(1.6f), fontSize = 12.sp, textAlign = TextAlign.End, style = moneyStyle)
                Text(
                    wan(p.free), Modifier.weight(1.6f), fontSize = 12.sp, textAlign = TextAlign.End,
                    style = moneyStyle,
                    color = if (p.free < 0) c.negative else scheme.onSurface
                )
            }
        }
    }
}

/** 躺平城市选择：城市预设多的时候用下拉框，比在列表里逐行点选清楚 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CityPicker(current: String, targets: List<CityTarget>, onPick: (String) -> Unit) {
    val options = (targets.map { it.name } + listOf(current)).filter { it.isNotBlank() }.distinct()
    if (options.isEmpty()) {
        Text(
            "还没有城市预设，先在下面点「＋ 添加城市」",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val chosen = targets.firstOrNull { it.name == current }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = current,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("躺平城市") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            shape = RoundedCornerShape(16.dp),
            supportingText = {
                Text(
                    chosen?.let { "该城市躺平目标 ${displayNum(it.amount / 10000.0)} 万" }
                        ?: "这个城市不在预设里，先在下面添加它",
                    fontSize = 11.sp
                )
            },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    trailingIcon = {
                        if (name == current) Text("✓", color = MaterialTheme.colorScheme.primary)
                    },
                    onClick = { onPick(name); expanded = false }
                )
            }
        }
    }
}
