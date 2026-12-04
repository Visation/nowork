package com.qoder.tangping.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * 把 [ReportSpec] 画成一张 1080px 宽的长图（v2.7 分享报表）。
 *
 * 用固定浅色配色，不跟随深色主题：图片是要发给别人看的，别把深色底带出去。
 * 高度先「空画」一遍量出来（canvas 传 null 只算尺寸），再按真实高度建 Bitmap 画第二遍，
 * 所以内容多少行都不会截断或留大片空白。
 */
private const val WIDTH = 1080
private const val PAD = 56f
private const val CARD_PAD = 34f

private const val BG = 0xFFF3F6F5.toInt()
private const val CARD = 0xFFFFFFFF.toInt()
private const val INK = 0xFF16211E.toInt()
private const val SUB = 0xFF6B7A76.toInt()
private const val LINE = 0xFFE3E9E7.toInt()
private const val HERO_TOP = 0xFF128A76.toInt()
private const val HERO_BOTTOM = 0xFF0A5A4E.toInt()
private const val ACCENT = 0xFFFFC978.toInt()
private const val ON_HERO = 0xFFFFFFFF.toInt()
private const val ON_HERO_SUB = 0xFFC8E4DC.toInt()

private fun paint(size: Float, color: Int, bold: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = size
    this.color = color
    typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
}

/** 单行文字，y 是基线；超过 maxWidth 自动缩字号，避免出现「…」把金额吃掉 */
private fun line(c: Canvas?, s: String, x: Float, y: Float, p: Paint, maxWidth: Float = 0f) {
    if (c == null) return
    val size = p.textSize
    if (maxWidth > 0f) {
        val w = p.measureText(s)
        if (w > maxWidth) p.textSize = size * maxWidth / w
    }
    c.drawText(s, x, y, p)
    p.textSize = size
}

/** 自动换行的段落，返回占用高度 */
private fun block(c: Canvas?, s: String, x: Float, y: Float, width: Int, p: Paint): Float {
    val layout = StaticLayout.Builder.obtain(s, 0, s.length, TextPaint(p), width)
        .setLineSpacing(0f, 1.25f).build()
    if (c != null) {
        val save = c.save()
        c.translate(x, y)
        layout.draw(c)
        c.restoreToCount(save)
    }
    return layout.height.toFloat()
}

private fun rowHeight(row: ReportRow): Float = if (row.note != null) 74f else 46f

private fun cardHeight(section: ReportSection): Float {
    val rows = section.rows.sumOf { (rowHeight(it) + 12f).toDouble() }.toFloat() - 12f
    return CARD_PAD + 34f + 22f + rows + CARD_PAD
}

/** 量高度 / 真绘制共用同一套走位，canvas 为 null 时只返回总高度 */
private fun layoutReport(c: Canvas?, spec: ReportSpec): Int {
    val appName = paint(36f, ON_HERO, true)
    val heroLabel = paint(26f, ON_HERO_SUB)
    val heroValue = paint(88f, ON_HERO, true)
    val heroPct = paint(28f, ACCENT, true)
    val verdict = paint(26f, ON_HERO_SUB)
    val title = paint(31f, INK, true)
    val label = paint(28f, SUB)
    val value = paint(32f, INK, true)
    val note = paint(23f, SUB)
    val footer = paint(23f, SUB)

    val innerW = WIDTH - 2 * PAD
    var y = PAD

    // ── 顶部渐变卡：总资产 + 完成度进度条 + 一句结论
    val heroTextW = (innerW - 2 * CARD_PAD).toInt()
    val verdictH = block(null, spec.verdict, 0f, 0f, heroTextW, verdict)
    val barTop = y + CARD_PAD + 36f + 44f + 96f + 26f
    val pctBase = barTop + 18f + 36f
    val verdictTop = pctBase + 22f
    val heroBottom = verdictTop + verdictH + CARD_PAD
    if (c != null) {
        val rect = RectF(PAD, y, WIDTH - PAD, heroBottom)
        val bg = paint(1f, HERO_TOP).apply {
            shader = LinearGradient(0f, y, WIDTH - PAD, heroBottom, HERO_TOP, HERO_BOTTOM, Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(rect, 34f, 34f, bg)
    }
    line(c, spec.appName, PAD + CARD_PAD, y + CARD_PAD + 36f, appName)
    val stampP = paint(24f, ON_HERO_SUB).apply { textAlign = Paint.Align.RIGHT }
    line(c, spec.stamp, WIDTH - PAD - CARD_PAD, y + CARD_PAD + 32f, stampP)
    line(c, spec.headlineLabel, PAD + CARD_PAD, y + CARD_PAD + 36f + 44f, heroLabel)
    line(
        c, spec.headlineValue, PAD + CARD_PAD, y + CARD_PAD + 36f + 44f + 96f, heroValue,
        maxWidth = innerW - 2 * CARD_PAD - 140f
    )
    if (c != null && spec.targetSet) {
        val track = RectF(PAD + CARD_PAD, barTop, WIDTH - PAD - CARD_PAD, barTop + 18f)
        c.drawRoundRect(track, 9f, 9f, paint(1f, 0x33FFFFFF))
        val fillW = track.width() * spec.progress.coerceIn(0f, 1f)
        if (fillW > 0f) {
            c.drawRoundRect(RectF(track.left, barTop, track.left + fillW.coerceAtLeast(18f), barTop + 18f), 9f, 9f, paint(1f, ACCENT))
        }
    }
    // 没设躺平目标线时不画进度条、也不写「完成度 0%」（v2.9）
    line(c, if (spec.targetSet) "完成度 " + spec.progressText else "未设躺平目标线", PAD + CARD_PAD, pctBase, heroPct)
    block(c, spec.verdict, PAD + CARD_PAD, verdictTop, heroTextW, verdict)
    y = heroBottom + 24f

    // ── 各分区白卡
    spec.sections.forEach { section ->
        val h = cardHeight(section)
        if (c != null) {
            c.drawRoundRect(RectF(PAD, y, WIDTH - PAD, y + h), 28f, 28f, paint(1f, CARD))
            c.drawRoundRect(RectF(PAD, y, WIDTH - PAD, y + h), 28f, 28f, paint(1f, LINE).apply {
                style = Paint.Style.STROKE; strokeWidth = 2f
            })
        }
        line(c, section.title, PAD + CARD_PAD, y + CARD_PAD + 34f, title)
        var ry = y + CARD_PAD + 34f + 22f
        section.rows.forEach { row ->
            val base = ry + 32f
            line(c, row.label, PAD + CARD_PAD, base, label, maxWidth = innerW * 0.42f)
            val vp = paint(if (row.emphasis) 34f else 32f, if (row.emphasis) HERO_TOP else INK, true)
                .apply { textAlign = Paint.Align.RIGHT }
            line(c, row.value, WIDTH - PAD - CARD_PAD, base, vp, maxWidth = innerW * 0.5f)
            if (row.note != null) {
                line(c, row.note, PAD + CARD_PAD, base + 30f, note, maxWidth = innerW - 2 * CARD_PAD)
            }
            ry += rowHeight(row) + 12f
        }
        y += h + 20f
    }

    // ── 页脚
    y += 6f
    val footerH = block(c, spec.footer, PAD, y, innerW.toInt(), footer.apply { textAlign = Paint.Align.CENTER })
    y += footerH + PAD
    return y.toInt()
}

fun renderReport(spec: ReportSpec): Bitmap {
    val height = layoutReport(null, spec)
    val bmp = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(BG)
    layoutReport(canvas, spec)
    return bmp
}

/** 存到应用私有缓存目录（只留最新一张，避免旧报表一直躺在磁盘上） */
fun saveReportPng(context: Context, bmp: Bitmap): File {
    val dir = File(context.cacheDir, "reports").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, "tangping-report-${System.currentTimeMillis()}.png")
    FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return file
}

/** 通过 FileProvider 把私有缓存里的图片授权给接收方，不需要任何存储权限 */
fun shareReportImage(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".reports", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("report", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, "分享躺平报表").addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
    )
    context.startActivity(chooser)
}