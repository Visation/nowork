package com.qoder.tangping.ui

import com.qoder.tangping.domain.Candle
import com.qoder.tangping.domain.ComboCurve
import com.qoder.tangping.domain.CurveItem
import com.qoder.tangping.domain.PnlRole
import com.qoder.tangping.domain.TimelineDay
import com.qoder.tangping.domain.comboMarketCurve
import com.qoder.tangping.domain.isRising
import com.qoder.tangping.domain.timelineAxis
import com.qoder.tangping.domain.timelineDays
import com.qoder.tangping.domain.timelinePlot
import com.qoder.tangping.domain.timelineRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v3.9：股票汇总那张**时间轴图**的纯文案层回归（`AssetsScreen.kt` 里抽出来的
 * [timelineReadoutCells] / [costLineGapNote] 两个函数）。
 *
 * 上一版（v3.8）这里测的是分槽图的 `pnlSlotLabel` / `gapValueNote` / `gapVsPnlNote`；
 * 那张图按用户手绘重画成时间轴图后三个函数连同 `StockBarSet` 一起删除，用例随之改写成
 * 「读数四格」与「成本线差额」这两句 —— 覆盖的意图没变：图上写的字不许撒谎、金额必须走掩码。
 *
 * 沙箱没有模拟器也没有 /dev/kvm，画布没人眼看过，所以文案这一半必须在 JVM 里钉住。
 */
class AssetsUiTextRenderTest {

    private val today: LocalDate = LocalDate.of(2026, 11, 20)

    private fun candle(date: String, close: Double) = Candle(date, close, close, close, close, 0.0)

    private fun curve(cost: Double, vararg closes: Double): ComboCurve {
        val bars = closes.mapIndexed { i, c -> candle(LocalDate.of(2026, 11, 10).plusDays(i.toLong()).toString(), c) }
        return requireNotNull(
            comboMarketCurve(listOf(CurveItem("组合", bars, 100.0, cost, 1.0)), today, months = 3)
        )
    }

    // ===== 1. 读数四格：日期 / 当日市值 / 成本 / 当日盈亏 =====

    @Test
    fun readoutShowsAllFourCellsForTheHoveredDay() {
        val c = curve(10_000.0, 110.0, 120.0, 90.0)
        val up = timelineDays(c)[1]      // 市值 12000，成本 10000 → +2000 (+20%)
        val cells = timelineReadoutCells(up)
        assertEquals(listOf("日期", "当日市值", "成本", "当日盈亏"), cells.map { it.first })
        assertEquals("2026-11-11", cells[0].second)
        assertEquals("1.200万", cells[1].second)
        assertEquals("1.000万", cells[2].second)
        assertEquals("+2,000.000元 +20.000%", cells[3].second)
        // 亏的那一天：金额带负号、百分比照实
        val down = timelineDays(c)[2]
        assertEquals("−1,000.000元 -10.000%", timelineReadoutCells(down)[3].second)
    }

    @Test
    fun readoutNeverInventsANumberWhenItCannotBeComputed() {
        // 没有那一天（光标越界 / 还没有数据）：四格全是「—」，不给 0
        timelineReadoutCells(null).forEach { assertEquals("—", it.second) }
        // 成本填成 0：那一格写「没填成本」，盈亏写「算不了」，绝不出现假的 +0.0万
        val noCost = TimelineDay(0, "2026-11-20", 12_000.0, 0.0)
        val cells = timelineReadoutCells(noCost)
        assertEquals("没填成本", cells[2].second)
        assertEquals("算不了", cells[3].second)
        listOf("0.000万", "0.000元", "+0.000%").forEach { assertFalse(cells[3].second.contains(it)) }
        // 市值是脏数：写「查不到」而不是 0
        assertEquals("查不到", timelineReadoutCells(TimelineDay(0, "2026-11-20", Double.NaN, 10_000.0))[1].second)
    }

    // ===== 2. 成本线与类目总账差在哪：三个数都要写出来 =====

    @Test
    fun costLineGapNoteSpellsOutBothNumbersAndTheDifference() {
        val c = curve(10_000.0, 110.0, 120.0)
        // 类目总账 2.5 万，这条线只含 1 万 → 差 1.5 万，另有 2 笔没进线
        val note = costLineGapNote(c, 25_000.0, shownCount = 3)
        assertTrue(note, note.contains("1.000万"))
        assertTrue(note, note.contains("2.500万"))
        assertTrue(note, note.contains("差 1.500万"))
        assertTrue(note, note.contains("2 笔"))
        // 一分不差时换个说法，不硬凑一句「差 0 元」
        val same = costLineGapNote(c, 10_000.0, shownCount = 1)
        assertTrue(same, same.contains("一分不差"))
        assertFalse(same.contains("差 "))
        // 线反而比总账大（同一笔钱记了两处）也照实说
        val more = costLineGapNote(c, 8_000.0, shownCount = 1)
        assertTrue(more, more.contains("反而比总账多 2,000.000元"))
    }

    // ===== 3. 掩码：金额只经 wan 一个出口，百分比一个字符都不变 =====

    @Test
    fun amountsAreMaskedButPercentagesStayVisible() {
        val c = curve(10_000.0, 110.0, 120.0)
        val day = timelineDays(c)[1]
        val ax = timelineAxis(c)
        try {
            Privacy.hideAmounts = true
            val cells = timelineReadoutCells(day)
            assertEquals(Privacy.MASK, cells[1].second)
            assertEquals(Privacy.MASK, cells[2].second)
            assertEquals("+" + Privacy.MASK + " +20.000%", cells[3].second)
            // 刻度那一列也是金额，同样掩
            ax.ticks.forEach { assertEquals(Privacy.MASK, wan(it)) }
            // 差额那句里的三个金额全掩，百分比与笔数不受影响
            val note = costLineGapNote(c, 25_000.0, 3)
            assertTrue(note.contains(Privacy.MASK))
            assertFalse(note.contains("1.500万"))
            assertTrue(note.contains("2 笔"))
            assertEquals("+20.000%", signedPct(day.pnlPct!!))
        } finally {
            Privacy.hideAmounts = false
        }
        assertEquals("1.200万", timelineReadoutCells(day)[1].second)
    }

    @Test
    fun maskedReadoutStillSaysChineseWhenNothingIsComputable() {
        try {
            Privacy.hideAmounts = true
            assertEquals("算不了", timelineReadoutCells(TimelineDay(0, "2026-11-20", 12_000.0, 0.0))[3].second)
            assertEquals("没填成本", timelineReadoutCells(TimelineDay(0, "2026-11-20", 12_000.0, 0.0))[2].second)
        } finally {
            Privacy.hideAmounts = false
        }
    }

    // ===== 4. 涨跌配色只有一个判据（0 算红） =====

    @Test
    fun readoutColorRoleFollowsIsRisingAlone() {
        val c = curve(10_000.0, 110.0, 100.0, 90.0)
        timelineDays(c).forEach { d ->
            val expect = if (d.hasPnl) (if (isRising(d.pnl)) PnlRole.UP else PnlRole.DOWN) else PnlRole.NONE
            assertEquals(expect, timelineRole(d))
        }
        assertEquals(PnlRole.UP, timelineRole(timelineDays(c)[1]))     // 恰好平盘也算红
        assertEquals(PnlRole.DOWN, timelineRole(timelineDays(c)[2]))
        assertEquals(PnlRole.NONE, timelineRole(null))
    }

    // ===== 5. 360dp 窄屏：读数四格与底部日期刻度排得下 =====

    /**
     * 宽度估算（静态推理，不是真机排版）：等宽数字 tnum 下数字 / 符号 / 小数点约 0.56em，
     * 中日韩字约 1.0em。
     */
    private fun estDp(text: String, sp: Double): Double =
        text.sumOf { if (it.code > 0x2E80) sp else sp * 0.56 }

    @Test
    fun fourReadoutCellsFitTheNarrowScreen() {
        val c = curve(1_950_000.0, 19_000.0, 21_000.0)   // 百万级：最长的那一档
        val day = timelineDays(c)[1]
        // 360dp 屏：页边距 16×2 + 卡内边距 12×2 + 读数条内边距 8×2 → 四格可用宽
        val rowW = 360.0 - 32 - 24 - 16
        val cellW = rowW / 4
        assertTrue("每格太窄: $cellW", cellW > 60.0)
        timelineReadoutCells(day).forEach { (label, value) ->
            assertTrue("$label 标签太宽", estDp(label, 9.0) <= cellW)
            // 数值允许折两行（maxLines = 2）
            assertTrue("$label 数值会溢出: $value", estDp(value, 11.5) <= cellW * 2)
        }
    }

    @Test
    fun threeDateLabelsFitUnderThePlot() {
        val c = curve(10_000.0, 110.0, 120.0, 125.0, 130.0)
        val plot = timelinePlot(c)
        val plotW = 360.0 - 32 - 24 - 46      // 再减掉左边那列金额刻度（v4.0 刻度列从 34dp 放宽到 46dp）
        val labels = com.qoder.tangping.domain.timelineAxisLabels(plot.days.map { it.date })
        assertTrue(labels.isNotEmpty() && labels.size <= 3)
        labels.forEach { (_, text) ->
            assertTrue("日期刻度会溢出: $text", estDp(text, 8.5) <= plotW / labels.size)
        }
    }
}