package com.qoder.tangping.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.abs

/**
 * v3.9 那张**时间轴图**的几何与数值回归（`domain/StockTimeline.kt`）。
 *
 * 用户手绘里只有三样：贯穿全图的成本线、逐日起伏的市值线、从 0 基线起量的逐日盈亏柱。
 * 沙箱没有模拟器也没有 /dev/kvm，画布没人眼看过 —— 所以「柱子会不会朝错方向、会不会越出画布、
 * 平盘那天会不会画出一根假柱、手指按在第几根」这些必须在 JVM 里钉死。
 */
class StockTimelineTest {

    private val today: LocalDate = LocalDate.of(2026, 11, 20)

    private fun candle(date: String, close: Double) = Candle(date, close, close, close, close, 0.0)

    private fun item(label: String, bars: List<Candle>, shares: Double, costCny: Double, fx: Double = 1.0) =
        CurveItem(label, bars, shares, costCny, fx)

    /** 一条 n 天的曲线：市值从 [from] 线性走到 [to]，成本固定 [cost] */
    private fun curveOf(n: Int, from: Double, to: Double, cost: Double): ComboCurve {
        val bars = (0 until n).map {
            val price = if (n == 1) from else from + (to - from) * it / (n - 1)
            candle(LocalDate.of(2026, 1, 1).plusDays(it.toLong()).toString(), price)
        }
        return requireNotNull(comboMarketCurve(listOf(item("组合", bars, 1.0, cost)), today, months = 24))
    }

    // ===== 1. 每日盈亏 = 当日市值 − 成本线，逐日对账 =====

    @Test
    fun dailyPnlIsMarketValueMinusTheCostLineEverySingleDay() {
        val c = curveOf(6, 900.0, 1_300.0, 1_000.0)
        val days = timelineDays(c)
        assertEquals(c.dates.size, days.size)
        assertEquals(timelinePnlSeries(c), days.map { it.pnl })
        days.forEachIndexed { i, d ->
            assertEquals(c.values[i], d.value, 1e-9)
            assertEquals(c.baseline, d.cost, 1e-9)
            assertEquals(c.values[i] - c.baseline, d.pnl, 1e-9)
            assertEquals(i, d.index)
            assertEquals(c.dates[i], d.date)
        }
        // 第一天亏 100、最后一天赚 300：正负两端都真的出现了
        assertEquals(-100.0, days.first().pnl, 1e-9)
        assertEquals(300.0, days.last().pnl, 1e-9)
        assertEquals(days.sumOf { it.pnl }, timelinePnlSum(c), 1e-9)
        assertEquals(timelinePnlSum(c) / days.size, timelinePnlMean(c), 1e-9)
    }

    @Test
    fun outOfRangeDayIsNullRatherThanAZero() {
        val c = curveOf(3, 1_100.0, 1_200.0, 1_000.0)
        assertNull(timelineDayAt(c, -1))
        assertNull(timelineDayAt(c, 3))
        assertEquals("2026-01-02", timelineDayAt(c, 1)!!.date)
    }

    // ===== 2. 金额轴含 0：成本线、市值线、正负柱端点全都装得下 =====

    @Test
    fun axisContainsZeroAndFitsBothLinesAndBothBarEnds() {
        val c = curveOf(8, 700.0, 1_400.0, 1_000.0)
        val ax = timelineAxis(c)
        assertTrue("轴必须含 0，否则负盈亏柱没地方往下长", ax.lo <= 0.0)
        assertTrue(ax.hi >= c.values.maxOrNull()!!)
        assertTrue(ax.hi >= c.baseline)
        timelinePnlSeries(c).forEach {
            assertTrue("柱端点越界: $it", it >= ax.lo - 1e-9 && it <= ax.hi + 1e-9)
        }
        assertTrue(ax.ticks.all { it.isFinite() })
        // 0 那条线（手绘里的时间轴）一定落在画布内
        assertTrue(axisRatio(0.0, ax) in 0.0..1.0)
    }

    @Test
    fun axisStretchesBelowZeroWhenTheLossExceedsTheWholeCost() {
        // 市值只剩成本的十分之一：盈亏 −900，比 0 低得多，轴要跟着往下扩
        val c = curveOf(4, 100.0, 100.0, 1_000.0)
        val ax = timelineAxis(c)
        assertTrue(ax.lo <= -900.0)
        val g = timelineBarGeom(-900.0, ax)
        assertTrue(g.visible)
        assertFalse("亏损柱必须朝下", g.upward)
        assertTrue(g.heightRatio > 0.0)
        assertTrue(g.topRatio >= axisRatio(0.0, ax) - 1e-9)
    }

    // ===== 3. 柱子几何：正上负下、平盘不画、真实比例不垫高 =====

    @Test
    fun barsGrowUpForProfitAndDownForLossFromTheZeroLine() {
        val c = curveOf(5, 800.0, 1_200.0, 1_000.0)
        val plot = timelinePlot(c)
        val z = plot.zeroRatio
        plot.days.forEach { d ->
            val g = timelineBarGeom(d.pnl, plot.axis)
            if (d.pnl == 0.0) {
                assertFalse("平盘那天不该画柱", g.visible)
                assertEquals(0.0, g.heightRatio, 1e-12)
            } else {
                assertTrue(g.visible)
                assertEquals(d.pnl >= 0.0, g.upward)
                // 高就是同一根轴上的真实比例，绝不垫最小可见高度
                assertEquals(abs(d.pnl) / plot.axis.span, g.heightRatio, 1e-9)
                if (d.pnl > 0) assertTrue(g.topRatio < z) else assertTrue(g.topRatio >= z - 1e-12)
            }
        }
    }

    @Test
    fun flatDayDrawsNoBarAtAll() {
        val c = curveOf(3, 1_000.0, 1_000.0, 1_000.0)
        val plot = timelinePlot(c)
        assertTrue(plot.days.all { it.flat })
        plot.days.forEach { assertFalse(timelineBarGeom(it.pnl, plot.axis).visible) }
        // 像素层同样跳过：不画一根从 0 到 0 的假柱
        plot.days.indices.forEach {
            assertFalse(timelineBarPx(it, plot.n, 0f, 300f, plot.days[it].pnl, plot.axis, 0f, 140f).visible)
        }
    }

    @Test
    fun dirtyNumbersNeverProduceANegativeHeightOrNaN() {
        val ax = valueAxis(listOf(0.0, 1_000.0))
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach {
            val g = timelineBarGeom(it, ax)
            assertFalse(g.visible)
            assertEquals(0.0, g.heightRatio, 1e-12)
            assertTrue(g.topRatio.isFinite())
        }
        val unit = valueAxis(emptyList())
        assertTrue(timelineBarGeom(500.0, unit).heightRatio >= 0.0)
    }

    // ===== 4. 像素矩形：1 天与 250 天都不越界、不重叠、高度非负 =====

    @Test
    fun barRectanglesStayInsideTheCanvasForOneDayAndForTwoHundredFifty() {
        listOf(1, 2, 3, 20, 250).forEach { n ->
            val c = curveOf(n, 800.0, 1_300.0, 1_000.0)
            val plot = timelinePlot(c)
            val left = 0f
            val right = 272f      // 360dp 屏减掉页边距、卡内边距与刻度列之后的画布宽
            val top = 7f
            val bottom = 141f
            var prevRight = left
            plot.days.forEachIndexed { k, d ->
                val r = timelineBarPx(k, plot.n, left, right, d.pnl, plot.axis, top, bottom)
                assertTrue("第 $k 根左越界 (n=$n)", r.left >= left - 1e-3)
                assertTrue("第 $k 根右越界 (n=$n)", r.left + r.width <= right + 1e-3)
                assertTrue("柱宽必须小于槽位 (n=$n)", r.width < (right - left) / plot.n + 1e-3)
                assertTrue("和上一根重叠了 (n=$n)", r.left >= prevRight - 1e-3)
                prevRight = r.left + r.width
                assertTrue("高度为负 (n=$n)", r.height >= 0f)
                assertTrue("柱子跑出绘图区 (n=$n)", r.top >= top - 1e-3 && r.top + r.height <= bottom + 1e-3)
                assertTrue(r.zeroY >= top - 1e-3 && r.zeroY <= bottom + 1e-3)
            }
        }
    }

    @Test
    fun barWidthShrinksWithDayCountAndNeverFillsTheWholeCanvas() {
        val plot = 272f
        val one = timelineBarWidthPx(plot, plot, 1)
        val many = timelineBarWidthPx(plot / 250f, plot, 250)
        assertTrue("只有一天时不能糊成一根胖柱", one <= plot * 0.12f + 1e-3)
        assertTrue(many in 0f..(plot / 250f))
        assertEquals(0f, timelineBarWidthPx(0f, plot, 0), 1e-6f)
        assertEquals(0f, timelineBarWidthPx(10f, 0f, 5), 1e-6f)
    }

    // ===== 5. 十字光标：像素 ↔ 第几天全下标往返 =====

    @Test
    fun pixelToDayRoundTripsForEverySlot() {
        listOf(1, 2, 7, 60, 250).forEach { n ->
            for (k in 0 until n) {
                val x = slotCenterX(k, 0f, 272f, n)
                assertEquals("n=$n k=$k 往返不一致", k, timelineIndexForX(x, 0f, 272f, n))
            }
        }
        // 拖出边界夹到首 / 末天，不给 -1 让读数崩成空格
        assertEquals(0, timelineIndexForX(-50f, 0f, 272f, 10))
        assertEquals(9, timelineIndexForX(9_999f, 0f, 272f, 10))
    }

    @Test
    fun crosshairStartsAtTheLastDayAndMapsBackToTheSourceCurve() {
        val c = curveOf(300, 800.0, 1_300.0, 1_000.0)
        val plot = timelinePlot(c)
        assertEquals(plot.n - 1, timelineDefaultIndex(plot))
        // 切过之后画布上第 k 根仍要读回原曲线里正确的那一天
        for (k in 0 until plot.n) {
            val src = plot.sourceIndex(k)
            assertEquals(plot.range.first + k, src)
            assertEquals(c.dates[src], timelineDayAt(c, src)!!.date)
        }
        assertEquals(-1, plot.sourceIndex(-1))
        assertEquals(-1, plot.sourceIndex(plot.n))
    }

    // ===== 6. 超过 250 天从左边切，切掉几天要能说出来 =====

    @Test
    fun longCurvesAreTrimmedFromTheLeftAndTheTrimIsReported() {
        assertEquals(250, TIMELINE_MAX_DAYS)
        val c = curveOf(300, 800.0, 1_300.0, 1_000.0)
        val plot = timelinePlot(c)
        assertEquals(250, plot.n)
        assertEquals(50, plot.trimmedDays)
        assertEquals(50, timelineTrimmedDays(300))
        assertEquals(0, timelineTrimmedDays(250))
        assertEquals(0, timelineTrimmedDays(0))
        assertEquals(c.dates.last(), plot.days.last().date)
        assertEquals(50 until 300, timelineVisibleRange(300))
        assertEquals(0 until 10, timelineVisibleRange(10))
        assertTrue(timelineVisibleRange(0).isEmpty())
        // 被切掉的日子不该把轴撑开：轴只按图里那些天算
        val inPlot = plot.days.flatMap { listOf(it.value, it.pnl) } + c.baseline
        assertTrue(plot.axis.hi >= inPlot.maxOrNull()!!)
    }

    // ===== 7. 时间刻度：不重复、不越界、跨年也读得懂 =====

    @Test
    fun timeAxisLabelsAreUniqueAndInRange() {
        listOf(0, 1, 2, 3, 5, 40, 250).forEach { n ->
            val dates = (0 until n).map { LocalDate.of(2025, 12, 1).plusDays(it.toLong()).toString() }
            val labels = timelineAxisLabels(dates)
            assertTrue(labels.size <= 3)
            assertEquals(labels.size, labels.map { it.first }.distinct().size)
            labels.forEach { (i, text) ->
                assertTrue("下标越界 n=$n", i in 0 until n)
                assertTrue(text.isNotEmpty())
            }
            if (n > 0) {
                assertEquals(0, labels.first().first)
                assertEquals(n - 1, labels.last().first)
            }
        }
        assertTrue(timelineAxisLabels(emptyList()).isEmpty())
        assertTrue(timelineAxisLabels(listOf("2026-01-01"), max = 0).isEmpty())
        assertEquals("26-11-20", timelineDateLabel("2026-11-20"))
        assertEquals("不是日期", timelineDateLabel("不是日期"))
    }

    // ===== 8. 成本线与类目总账的差额：数值依据 =====

    @Test
    fun costLineGapIsExactlyTheExcludedPrincipal() {
        val c = curveOf(4, 1_100.0, 1_200.0, 1_000.0)
        // 类目总账 1500，其中 500 那笔没进这条线
        assertEquals(500.0, timelineCostGap(1_500.0, c), 1e-9)
        assertEquals(0.0, timelineCostGap(1_000.0, c), 1e-9)
        assertEquals(-200.0, timelineCostGap(800.0, c), 1e-9)
        assertEquals(0.0, timelineCostGap(1_500.0, null), 1e-9)
        assertEquals(0.0, timelineCostGap(Double.NaN, c), 1e-9)
        assertEquals(5, timelineExcludedCount(6, c))     // c 只有 1 支参与
        assertEquals(0, timelineExcludedCount(0, c))
        assertEquals(6, timelineExcludedCount(6, null))
    }

    @Test
    fun baselineMatchesTheExistingStockSummaryCost() {
        // 成本线用的就是 stockSummary 那个式子（汇率 × 原币成本），这里用两笔核对
        val a = item("A", listOf(candle("2026-11-18", 10.0), candle("2026-11-19", 11.0)), 100.0, 1_000.0)
        val b = item("B", listOf(candle("2026-11-18", 20.0), candle("2026-11-19", 21.0)), 50.0, 900.0, 0.9)
        val c = requireNotNull(comboMarketCurve(listOf(a, b), today, 1))
        assertEquals(1_900.0, c.baseline, 1e-9)
        assertEquals(c.baseline, timelineDays(c).first().cost, 1e-9)
        // 每一天成本都是同一个数（手绘那条水平直线的定义）
        assertEquals(1, timelineDays(c).map { it.cost }.distinct().size)
    }

    // ===== 9. 颜色只有一个判据；百分比要有可信分母 =====

    @Test
    fun barColorRoleFollowsIsRisingAlone() {
        val c = curveOf(5, 800.0, 1_200.0, 1_000.0)
        timelineDays(c).forEach { d ->
            val expect = if (d.hasPnl) (if (isRising(d.pnl)) PnlRole.UP else PnlRole.DOWN) else PnlRole.NONE
            assertEquals(expect, timelineBarRole(d))
            assertEquals(expect, timelineRole(d))
        }
        assertEquals(PnlRole.NONE, timelineRole(null))
        assertEquals(PnlRole.UP, timelineBarRole(TimelineDay(0, "2026-11-20", 1_000.0, 1_000.0)))  // 0 算红
        assertEquals(PnlRole.NONE, timelineBarRole(TimelineDay(0, "2026-11-20", 1_000.0, 0.0)))
    }

    @Test
    fun percentageNeedsATrustworthyCostDenominator() {
        val ok = TimelineDay(0, "2026-11-20", 1_200.0, 1_000.0)
        assertTrue(ok.hasPnl)
        assertEquals(20.0, ok.pnlPct!!, 1e-9)
        val noCost = TimelineDay(0, "2026-11-20", 1_200.0, 0.0)
        assertFalse(noCost.hasPnl)
        assertNull(noCost.pnlPct)
        val dirty = TimelineDay(0, "2026-11-20", Double.NaN, 1_000.0)
        assertFalse(dirty.hasPnl)
        assertNull(dirty.pnlPct)
    }

    // ===== 10. 只有一天 / 空曲线：不连线、不除零、不崩 =====

    @Test
    fun singleDayStillGivesABarAndACostLineButNoLine() {
        val c = curveOf(1, 1_200.0, 1_200.0, 1_000.0)
        val plot = timelinePlot(c)
        assertEquals(1, plot.n)
        assertFalse(plot.lineDrawable)
        assertTrue(timelineBarGeom(plot.days[0].pnl, plot.axis).visible)
        assertTrue(plot.axis.span > 0.0)
        assertEquals(0, timelineDefaultIndex(plot))
        assertEquals(0.0, timelinePnlMean(curveOf(1, 1_000.0, 1_000.0, 1_000.0)), 1e-12)
    }

    @Test
    fun plotIsDeterministicForTheSameCurve() {
        val c = curveOf(30, 800.0, 1_300.0, 1_000.0)
        val a = timelinePlot(c)
        val b = timelinePlot(c)
        assertEquals(a.days, b.days)
        assertEquals(a.axis, b.axis)
        assertEquals(a.range, b.range)
        assertEquals(a.zeroRatio, b.zeroRatio, 1e-12)
        assertEquals(timelineValues(c).size, c.values.size * 2 + 1)
    }
}