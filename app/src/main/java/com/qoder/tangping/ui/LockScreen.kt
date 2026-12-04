package com.qoder.tangping.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.qoder.tangping.domain.AuthMethod
import com.qoder.tangping.domain.authMethodFor
import com.qoder.tangping.domain.bypassAllowed
import com.qoder.tangping.domain.lockNotice
import com.qoder.tangping.domain.lockStatusLine
import com.qoder.tangping.domain.unlockButtonLabel
import com.qoder.tangping.security.LockGate
import kotlin.math.sin

/**
 * 锁屏页（v2.5）：验证通过前整个 App 只有这一屏，
 * 总资产、资产、收支、配置、引导全都不渲染，也就谈不上编辑。
 */
@Composable
fun LockScreen(gate: LockGate) {
    val c = appColors
    val env = gate.env
    val method = authMethodFor(env)
    val context = LocalContext.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()

    // 打开应用 / 从后台回来就自动弹系统验证；用户主动取消后不再骚扰，留给按钮重试。
    // 必须等到 RESUMED 再弹，否则系统弹窗可能因为宿主没在前台而被丢掉。
    LaunchedEffect(state, gate.unlocked) {
        gate.refreshEnv()
        if (state == Lifecycle.State.RESUMED && !gate.unlocked && !gate.busy &&
            gate.message == null && authMethodFor(gate.env) != AuthMethod.NONE
        ) {
            gate.unlock()
        }
    }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(c.heroTop, c.heroBottom, Color(0xFF04211C)))
        )
    ) {
        AuroraVeil(glow = c.heroGlow, accent = c.accentTop, modifier = Modifier.matchParentSize())

        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(28.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape)
                        .background(c.heroInk.copy(alpha = 0.14f))
                        .border(1.dp, c.heroRim, CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text("🛋", fontSize = 17.sp) }
                Spacer(Modifier.width(10.dp))
                Text(
                    "我要躺平", fontSize = 22.sp, lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold, color = c.heroInk
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                lockStatusLine(env),
                fontSize = 12.sp, lineHeight = 17.sp,
                color = c.heroInk.copy(alpha = 0.72f), textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(14.dp))
            // 让人一眼看到「数据就在那儿，只是被挡住了」
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(c.heroInk.copy(alpha = 0.10f))
                    .border(1.dp, c.heroRim, RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("🔒", fontSize = 12.sp)
                Spacer(Modifier.width(7.dp))
                Text(
                    "总资产", fontSize = 11.sp, lineHeight = 15.sp,
                    color = c.heroInk.copy(alpha = 0.7f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "••••", fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold, color = c.heroInk, style = moneyStyle
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "万 · 已隐藏", fontSize = 11.sp, lineHeight = 15.sp,
                    color = c.heroInk.copy(alpha = 0.7f)
                )
            }

            Spacer(Modifier.height(18.dp))
            FingerprintPulse(
                active = gate.busy,
                tint = c.heroInk,
                glow = if (method == AuthMethod.NONE) c.accentTop else c.heroGlow,
                modifier = Modifier.size(184.dp)
            )
            Spacer(Modifier.height(14.dp))

            Text(
                if (gate.busy) "正在等待系统验证…" else "按一下指纹，继续躺平",
                fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
                color = c.heroInk, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                lockNotice(env),
                fontSize = 12.sp, lineHeight = 19.sp,
                color = c.heroInk.copy(alpha = 0.78f), textAlign = TextAlign.Center
            )

            gate.message?.let { msg ->
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.accentBottom.copy(alpha = 0.22f))
                        .border(1.dp, c.accentTop.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        msg, fontSize = 12.sp, lineHeight = 18.sp,
                        color = c.heroInk, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            if (bypassAllowed(env)) {
                GlassButton(
                    text = "去系统设置录入指纹",
                    filled = true,
                    ink = c.heroInk,
                    top = c.accentTop,
                    bottom = c.accentBottom
                ) {
                    val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
                Spacer(Modifier.height(10.dp))
                GlassButton(text = "本机没有锁，我知道风险，仍然进入", filled = false, ink = c.heroInk) {
                    gate.enterWithoutLock()
                }
            } else {
                GlassButton(
                    text = if (gate.busy) "验证中…" else unlockButtonLabel(env),
                    filled = true,
                    ink = c.heroInk,
                    top = c.accentTop,
                    bottom = c.accentBottom,
                    enabled = !gate.busy
                ) { gate.unlock() }
                Spacer(Modifier.height(10.dp))
                GlassButton(text = "去系统设置管理指纹 / 锁屏", filled = false, ink = c.heroInk) {
                    val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
            }

            Spacer(Modifier.height(22.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(c.heroInk.copy(alpha = 0.08f))
                    .border(1.dp, c.heroRim, RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Assurance("🔒", "数据只在本机", "资产 JSON 存在应用私有目录，验证前后都不上传")
                Assurance("⏱", "切到后台自动上锁", "返回应用要重新验证，顺手把手机递给别人也不露账")
                Assurance("🗑", "删除类目再验一次", "自定义类目连同下面的记录，要第二次指纹才会真删")
            }

            Spacer(Modifier.height(16.dp))
            Text(
                "验证由 Android 系统完成，本 App 只拿到「通过 / 不通过」，读不到也存不了你的指纹。",
                fontSize = 11.sp, lineHeight = 17.sp,
                color = c.heroInk.copy(alpha = 0.6f), textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Assurance(icon: String, title: String, detail: String) {
    val ink = appColors.heroInk
    Row(verticalAlignment = Alignment.Top) {
        Text(icon, fontSize = 15.sp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = ink)
            Text(
                detail, fontSize = 11.sp, lineHeight = 16.sp,
                color = ink.copy(alpha = 0.68f)
            )
        }
    }
}

@Composable
private fun GlassButton(
    text: String,
    filled: Boolean,
    ink: Color,
    top: Color = ink,
    bottom: Color = ink,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val alpha = if (enabled) 1f else 0.55f
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(120), label = "lockBtn")
    Box(
        Modifier.fillMaxWidth().height(50.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(
                if (filled) Brush.horizontalGradient(listOf(top.copy(alpha = alpha), bottom.copy(alpha = alpha)))
                else Brush.horizontalGradient(listOf(ink.copy(alpha = 0.10f), ink.copy(alpha = 0.06f)))
            )
            .border(1.dp, if (filled) Color.Transparent else ink.copy(alpha = 0.34f), shape)
            .clickable(
                interactionSource = source,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            color = if (filled) Color(0xFF2A1608) else ink
        )
    }
}

/** 背景上缓慢漂移的两团柔光，纯装饰 */
@Composable
private fun AuroraVeil(glow: Color, accent: Color, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "lockAurora")
    val phase by t.animateFloat(
        0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing)), label = "veilPhase"
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val a = phase * 2f * Math.PI.toFloat()
        drawCircle(
            brush = Brush.radialGradient(
                listOf(glow.copy(alpha = 0.20f), Color.Transparent),
                center = Offset(w * (0.24f + 0.10f * sin(a)), h * (0.18f + 0.05f * sin(a * 0.7f))),
                radius = w * 0.75f
            ),
            radius = w * 0.75f,
            center = Offset(w * (0.24f + 0.10f * sin(a)), h * (0.18f + 0.05f * sin(a * 0.7f)))
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(accent.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(w * (0.82f - 0.08f * sin(a * 0.9f)), h * (0.78f + 0.04f * sin(a))),
                radius = w * 0.7f
            ),
            radius = w * 0.7f,
            center = Offset(w * (0.82f - 0.08f * sin(a * 0.9f)), h * (0.78f + 0.04f * sin(a)))
        )
    }
}

/** 指纹纹路 + 呼吸光环 + 扫描线，等待验证时节奏更快 */
@Composable
private fun FingerprintPulse(active: Boolean, tint: Color, glow: Color, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "fingerprint")
    val phase by t.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(if (active) 1400 else 2600, easing = LinearEasing)),
        label = "fpPhase"
    )
    val breathe by t.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(1900), RepeatMode.Reverse),
        label = "fpBreathe"
    )
    Canvas(modifier) {
        val r = size.minDimension / 2f
        val cx = center.x
        val cy = center.y
        val stroke = 2.4.dp.toPx()

        // 三圈向外扩散的光环
        for (i in 0..2) {
            val p = (phase + i / 3f) % 1f
            drawCircle(
                color = glow.copy(alpha = (1f - p) * 0.30f),
                radius = r * (0.60f + p * 0.42f),
                center = Offset(cx, cy),
                style = Stroke(width = 1.6.dp.toPx())
            )
        }
        drawCircle(
            color = glow.copy(alpha = 0.08f + 0.07f * breathe),
            radius = r * 0.62f,
            center = Offset(cx, cy)
        )

        // 六道椭圆弧，凑出指纹的样子
        val rings = 6
        for (i in 1..rings) {
            val rr = r * 0.093f * i
            val wobble = 10f * sin((phase * 2f * Math.PI + i).toFloat())
            drawArc(
                color = tint.copy(alpha = 0.30f + 0.45f * (i.toFloat() / rings)),
                startAngle = -104f + i * 6f + wobble,
                sweepAngle = 208f + 18f * (i % 3),
                useCenter = false,
                topLeft = Offset(cx - rr, cy - rr * 1.16f),
                size = Size(rr * 2f, rr * 2.32f),
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
        }
        // 中间那道短纹
        drawLine(
            color = tint.copy(alpha = 0.75f),
            start = Offset(cx, cy - r * 0.10f),
            end = Offset(cx, cy + r * 0.16f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )

        // 上下扫一次的扫描线
        val y = cy - r * 0.58f + phase * r * 1.16f
        drawLine(
            brush = Brush.horizontalGradient(listOf(Color.Transparent, glow, Color.Transparent)),
            start = Offset(cx - r * 0.56f, y),
            end = Offset(cx + r * 0.56f, y),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}