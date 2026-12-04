package com.qoder.tangping.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * 首页的表情小人：完全由 Canvas 画出来（不依赖任何图片资源），
 * 表情分档依据「离躺平目标的差距」，动效由一个 0..1 的循环相位驱动。
 */
enum class MascotMood { FAR, STUCK, CLOSE, ALMOST, DONE }

/** progress = 当前总资产 / 躺平目标，1.0 即达标 */
fun mascotMoodOf(progress: Float): MascotMood = when {
    progress >= 1f -> MascotMood.DONE
    progress >= 0.9f -> MascotMood.ALMOST
    progress >= 0.6f -> MascotMood.CLOSE
    progress >= 0.3f -> MascotMood.STUCK
    else -> MascotMood.FAR
}

fun mascotHeadline(mood: MascotMood): String = when (mood) {
    MascotMood.FAR -> "还早得很，先别冲动辞职"
    MascotMood.STUCK -> "有点吃力，但还在往前走"
    MascotMood.CLOSE -> "有感觉了，稳住别浪"
    MascotMood.ALMOST -> "就差临门一脚"
    MascotMood.DONE -> "墨镜已戴，正式躺平"
}

private val Ink = Color(0xFF1E2B26)
private val Tear = Color(0xFF6FC5F0)
private val Sweat = Color(0xFF9BDCF7)
private val Blush = Color(0xFFF2857B)
private val Shading = Color(0xFF0B3B32)

private fun skinOf(mood: MascotMood): Color = when (mood) {
    MascotMood.FAR -> Color(0xFF9DAEBE)
    MascotMood.STUCK -> Color(0xFFE7B063)
    MascotMood.CLOSE -> Color(0xFFFFC86B)
    MascotMood.ALMOST -> Color(0xFF8BDBA0)
    MascotMood.DONE -> Color(0xFF5FE0BE)
}

/**
 * 一个会动的躺平小人。
 * FAR 发抖流泪 → STUCK 冒汗皱眉 → CLOSE 松口气 → ALMOST 开心到跳 → DONE 歪头戴墨镜冒 Z。
 */
@Composable
fun LieFlatMascot(mood: MascotMood, modifier: Modifier = Modifier) {
    val anim = rememberInfiniteTransition(label = "lieflat-mascot")
    val phase by anim.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "phase"
    )
    val skin = skinOf(mood)
    // 小人只出现在首页深绿渐变卡上：描边和 Z 字用主卡前景的奶白，绿底上才看得见
    val heroInk = appColors.heroInk

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val unit = min(w, h)
        val r = unit * 0.28f
        val cx = w / 2f
        val cy = h / 2f + unit * 0.04f

        val tau = phase * 2f * PI.toFloat()
        // 每种心情自己的小动作
        val shiverX = if (mood == MascotMood.FAR) sin(tau * 7f) * r * 0.10f else 0f
        val hopY = if (mood == MascotMood.ALMOST) -abs(sin(tau)) * unit * 0.09f else 0f
        val tilt = if (mood == MascotMood.DONE) -12f + sin(tau) * 2.5f else sin(tau) * 0.8f
        val breathe = 1f + sin(tau) * 0.012f
        val rr = r * breathe
        val blink = mood == MascotMood.STUCK || mood == MascotMood.CLOSE
        val eyesShut = blink && phase in 0.88f..0.96f
        val eyeDx = rr * 0.40f
        val eyeY = cy - rr * 0.14f
        val mouthK = when (mood) {
            MascotMood.FAR -> -0.9f
            MascotMood.STUCK -> -0.45f
            MascotMood.CLOSE -> 0.3f
            MascotMood.ALMOST -> 0.85f
            MascotMood.DONE -> 0.45f
        }

        // 背后一团柔光：让小人从绿卡里「浮」起来，跳的时候跟着一起动
        translate(left = shiverX, top = hopY) {
            val glow = Offset(cx, cy + rr * 0.10f)
            drawCircle(
                Brush.radialGradient(
                    radius = rr * 1.95f, center = glow,
                    colors = listOf(heroInk.copy(alpha = 0.14f), heroInk.copy(alpha = 0f))
                ),
                radius = rr * 1.95f, center = glow
            )
        }

        translate(left = shiverX, top = hopY) {
            rotate(tilt, pivot = Offset(cx, cy)) {
                // 脸：从左上亮到右下暗的一层球面渐变，再加外圈描边
                drawCircle(
                    Brush.radialGradient(
                        center = Offset(cx - rr * 0.32f, cy - rr * 0.36f),
                        radius = rr * 1.55f,
                        colors = listOf(lerp(skin, Color.White, 0.26f), skin, lerp(skin, Shading, 0.22f))
                    ),
                    radius = rr, center = Offset(cx, cy)
                )
                // 下缘一道暗弧做体积感（压在表情下面，不遮五官）
                drawArc(
                    Shading.copy(alpha = 0.18f), startAngle = 20f, sweepAngle = 140f, useCenter = false,
                    topLeft = Offset(cx - rr * 0.86f, cy - rr * 0.86f), size = Size(rr * 1.72f, rr * 1.72f),
                    style = Stroke(width = rr * 0.15f, cap = StrokeCap.Round)
                )
                drawCircle(
                    heroInk.copy(alpha = 0.34f), rr * 1.06f, Offset(cx, cy),
                    style = Stroke(width = rr * 0.075f, cap = StrokeCap.Round)
                )
                // 左上一点高光
                drawCircle(
                    Brush.radialGradient(
                        radius = rr * 0.46f,
                        center = Offset(cx - rr * 0.34f, cy - rr * 0.44f),
                        colors = listOf(heroInk.copy(alpha = 0.22f), heroInk.copy(alpha = 0f))
                    ),
                    radius = rr * 0.46f,
                    center = Offset(cx - rr * 0.34f, cy - rr * 0.44f)
                )

                when {
                    eyesShut -> drawSqueezedEye(cx, eyeY, eyeDx, rr, straight = true)
                    mood == MascotMood.FAR -> drawSqueezedEye(cx, eyeY, eyeDx, rr, straight = false)
                    mood == MascotMood.ALMOST -> drawHappyEyes(cx, eyeY, eyeDx, rr)
                    mood == MascotMood.DONE -> drawShades(cx, cy, rr)
                    else -> drawDots(cx, eyeY, eyeDx, rr, if (mood == MascotMood.STUCK) 0.11f else 0.13f)
                }

                // 眉毛：越惨压得越斜
                if (mood == MascotMood.FAR || mood == MascotMood.STUCK) {
                    val drop = if (mood == MascotMood.FAR) 0.28f else 0.15f
                    for (side in sides) {
                        val ex = cx + eyeDx * side
                        drawLine(
                            Ink, Offset(ex + rr * 0.14f * side, eyeY - rr * (0.24f - drop)),
                            Offset(ex - rr * 0.12f * side, eyeY - rr * (0.24f + drop)),
                            rr * 0.075f, cap = StrokeCap.Round
                        )
                    }
                }

                // 嘴：k<0 是哭，k>0 是笑
                val mw = rr * 0.32f
                val my = cy + rr * 0.30f
                drawPath(
                    Path().apply {
                        moveTo(cx - mw, my - mouthK * rr * 0.16f)
                        quadraticBezierTo(cx, my + mouthK * rr * 0.40f, cx + mw, my - mouthK * rr * 0.16f)
                    },
                    Ink, style = Stroke(rr * 0.105f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                if (mood == MascotMood.CLOSE || mood == MascotMood.ALMOST || mood == MascotMood.DONE) {
                    for (side in sides) {
                        drawSoftBlush(Offset(cx + rr * 0.66f * side, cy + rr * 0.16f), rr * 0.20f)
                    }
                }
            }

            // 眼泪 / 汗珠跟着抖动一起动，但不随脸转
            if (mood == MascotMood.FAR) {
                val tp = (phase * 1.4f) % 1f
                val dr = rr * 0.13f * (1f - tp * 0.45f)
                val dy = eyeY + rr * 0.30f + tp * rr * 0.95f
                for (side in sides) {
                    drawTeardrop(Offset(cx + eyeDx * 1.15f * side, dy), dr, 1f - tp)
                }
            }
            if (mood == MascotMood.STUCK) {
                val sp = (phase * 1.2f) % 1f
                drawSweatDrop(
                    Offset(cx + rr * 0.72f, cy - rr * 0.86f + sp * rr * 0.55f),
                    rr * 0.16f * (1f - sp * 0.3f), Sweat, 1f - sp
                )
                drawSweatDrop(
                    Offset(cx - rr * 0.78f, cy - rr * 0.70f + ((sp + 0.45f) % 1f) * rr * 0.5f),
                    rr * 0.12f, Sweat, 1f - ((sp + 0.45f) % 1f)
                )
            }
            if (mood == MascotMood.DONE) {
                for (i in 0 until 3) {
                    val zp = (phase + i * 0.33f) % 1f
                    drawZ(
                        Offset(cx + rr * 1.15f + zp * rr * 0.25f, cy - rr * 0.75f - zp * rr * 0.55f),
                        rr * (0.18f + i * 0.06f),
                        heroInk.copy(alpha = 0.75f), 1f - zp
                    )
                }
            }
        }
    }
}

/** 眯成 >< 的眼；straight=true 时只是闭成两条线（眨眼） */
private val sides = listOf(-1f, 1f)

private fun DrawScope.drawSqueezedEye(cx: Float, cy: Float, dx: Float, r: Float, straight: Boolean) {
    val t = r * 0.09f
    val s = r * 0.18f
    for (side in sides) {
        val ex = cx + dx * side
        if (straight) {
            drawLine(Ink, Offset(ex - s, cy), Offset(ex + s, cy), t, cap = StrokeCap.Round)
        } else {
            // 左眼 > 右眼 <：往中间挤
            val dir = -side
            drawLine(Ink, Offset(ex - s * 0.7f * dir, cy - s), Offset(ex + s * 0.5f * dir, cy), t, cap = StrokeCap.Round)
            drawLine(Ink, Offset(ex + s * 0.5f * dir, cy), Offset(ex - s * 0.7f * dir, cy + s), t, cap = StrokeCap.Round)
        }
    }
}

/** 睁开的一对眼睛，带一点小高光 */
private fun DrawScope.drawDots(cx: Float, cy: Float, dx: Float, r: Float, k: Float) {
    val er = r * k
    for (side in sides) {
        val c = Offset(cx + dx * side, cy)
        drawCircle(Ink, er, c)
        drawCircle(Color(0xFFF7FBFA), er * 0.32f, Offset(c.x - er * 0.30f, c.y - er * 0.34f), alpha = 0.85f)
    }
}

/** 开心到眼睛弯成 ^ ^ */
private fun DrawScope.drawHappyEyes(cx: Float, cy: Float, dx: Float, r: Float) {
    val s = r * 0.20f
    for (side in sides) {
        drawArc(
            Ink, startAngle = 200f, sweepAngle = 140f, useCenter = false,
            topLeft = Offset(cx + dx * side - s / 2f, cy - s / 2f),
            size = Size(s, s),
            style = Stroke(r * 0.1f, cap = StrokeCap.Round)
        )
    }
}

/** 腮红改成柔光边，压在原来得太硬的实心圆上 */
private fun DrawScope.drawSoftBlush(at: Offset, rad: Float) {
    drawCircle(
        Brush.radialGradient(
            radius = rad, center = at,
            colors = listOf(Blush.copy(alpha = 0.42f), Blush.copy(alpha = 0f))
        ),
        radius = rad, center = at
    )
}

/** 眼泪：水滴形 + 一点反光，比实心圆更像在流 */
private fun DrawScope.drawTeardrop(at: Offset, rad: Float, alpha: Float) {
    if (rad <= 0f || alpha <= 0f) return
    val p = Path().apply {
        moveTo(at.x, at.y - rad * 1.1f)
        quadraticBezierTo(at.x + rad, at.y + rad * 0.1f, at.x, at.y + rad)
        quadraticBezierTo(at.x - rad, at.y + rad * 0.1f, at.x, at.y - rad * 1.1f)
    }
    drawPath(p, Tear, alpha = alpha)
    drawPath(p, Color.White, alpha = alpha * 0.35f, style = Stroke(rad * 0.12f))
    drawCircle(Color.White, rad * 0.24f, Offset(at.x - rad * 0.28f, at.y + rad * 0.1f), alpha = alpha * 0.6f)
}

/** 躺平专属墨镜 */
private fun DrawScope.drawShades(cx: Float, cy: Float, r: Float) {
    val lw = r * 0.60f
    val lh = r * 0.44f
    val eyeY = cy - r * 0.14f
    for (side in sides) {
        val left = cx + r * 0.40f * side - lw / 2f
        drawPath(
            Path().apply {
                addRoundRect(
                    RoundRect(
                        Rect(left, eyeY - lh / 2f, left + lw, eyeY + lh / 2f),
                        CornerRadius(lh * 0.45f, lh * 0.45f)
                    )
                )
            },
            Brush.verticalGradient(listOf(Ink, lerp(Ink, Shading, 0.45f)))
        )
        // 镜片外缘一圈极淡的亮边，镜片不再是两块纯黑
        drawRoundRect(
            color = Color.White.copy(alpha = 0.18f),
            topLeft = Offset(left, eyeY - lh / 2f),
            size = Size(lw, lh),
            cornerRadius = CornerRadius(lh * 0.45f, lh * 0.45f),
            style = Stroke(width = lh * 0.06f)
        )
        drawLine(
            Color.White, Offset(left + lw * 0.22f, eyeY + lh * 0.24f),
            Offset(left + lw * 0.52f, eyeY - lh * 0.26f),
            lh * 0.14f, alpha = 0.55f, cap = StrokeCap.Round
        )
        // 镜腿
        drawLine(
            Ink, Offset(left + if (side < 0) 0f else lw, eyeY - lh * 0.1f),
            Offset(cx + r * 0.88f * side, eyeY - r * 0.14f),
            r * 0.07f, cap = StrokeCap.Round
        )
    }
    drawLine(Ink, Offset(cx - r * 0.10f, eyeY - lh * 0.06f), Offset(cx + r * 0.10f, eyeY - lh * 0.06f), r * 0.08f)
}

private fun DrawScope.drawSweatDrop(at: Offset, rad: Float, color: Color, alpha: Float) {
    val p = Path().apply {
        moveTo(at.x, at.y - rad * 1.6f)
        quadraticBezierTo(at.x + rad, at.y - rad * 0.2f, at.x, at.y + rad)
        quadraticBezierTo(at.x - rad, at.y - rad * 0.2f, at.x, at.y - rad * 1.6f)
    }
    drawPath(p, color, alpha = alpha)
    drawPath(p, Color.White, alpha = alpha * 0.45f, style = Stroke(rad * 0.16f))
}

private fun DrawScope.drawZ(at: Offset, s: Float, color: Color, alpha: Float) {
    if (alpha <= 0f) return
    val h = s / 2f
    val p = Path().apply {
        moveTo(at.x - h, at.y - h); lineTo(at.x + h, at.y - h)
        lineTo(at.x - h, at.y + h); lineTo(at.x + h, at.y + h)
    }
    drawPath(p, color, alpha, style = Stroke(s * 0.22f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
