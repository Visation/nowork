package com.qoder.tangping.domain

import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.ui.Privacy
import com.qoder.tangping.ui.amountNum
import com.qoder.tangping.ui.signedPct
import com.qoder.tangping.ui.signedWan
import com.qoder.tangping.ui.wan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.abs

/**
 * `domain/StockCharts.kt` 这一层（v3.9 之后只剩**数值轴**与**组合市值回溯曲线**两件事）：
 * v3.8 那张「每个市场一个槽位、槽内两条横线 + 一根盈亏柱」被用户的手绘图否掉了 —— 它的横轴根本不是
 * 时间，所以整块画法连同 `stockBarSets` / `StockBarSet` / `pnlChartAxis` / `pnlChartValues` /
 * `pnlBarGeom` / `BarGeom` / `lineGapRatio` / `gapVsPnl` 一起删除，**它们那 12 个几何用例也随之删除**；
 * 替代它们的是 `StockTimelineTest`（时间轴那张图的逐日盈亏、含 0 合并轴、柱子矩形、光标映射）。
 * 保留在本文件里的用例一条没削弱：市场小卡那根对比条（含 0 轴）、[axisRatio]、[pnlRole] 配色判据、
 * 以及回溯曲线的全套对齐 / 不造假 / 基线口径。
 *
 * 三条主线：
 * 1. **轴**：市场小卡那根从 0 长起来的对比条必须含 0、刻度整齐；曲线那根贴着数据的轴必须不含 0，
 *    否则百万级市值旁边的波动会被压成一条直线；两边都不产生 NaN、都不越界；
 * 2. **配色判据**：盈亏红绿只认 [isRising] 一条，跟卡片、走势页同一个规则；
 * 3. **回溯曲线**：并集日期轴 + 前向填充、起点后移到「所有标的都已有价」那天、
 *    进不来的标的连原因列出来 —— 任何情况下都不补零、不画假点；
 *    基线 == 同一批标的的 `stockSummary.costCny`，末点在「最后一根收盘 == 快照现价」时 == 那份市值。
 *
 * `today` 一律注入（2026-11-20 是周五），纯函数层不读时钟。
 */
class StockChartsTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)
    private val today = LocalDate.of(2026, 11, 20)

    private fun stock(
        name: String, code: String, currency: Currency,
        amount: Double, shares: Double, price: Double,
        market: StockMarket = StockMarket.A_SHARE
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = name, code = code, currency = currency,
        amount = amount, shares = shares, pricePerShare = price, prevClose = price, market = market
    )

    // 与 StockGroupsTest 同一份样本（A股 2 笔 / 港股 1 笔 / 美股 2 笔），便于对照口径
    private val a1 = stock("贵州茅台", "600519", Currency.CNY, 100_000.0, 100.0, 1500.0)
    private val a2 = stock("沪深300ETF", "510300", Currency.CNY, 20_000.0, 10_000.0, 3.9)
    private val h1 = stock("腾讯控股", "00700", Currency.HKD, 50_000.0, 200.0, 400.0, StockMarket.HK_SHARE)
    private val u1 = stock("苹果", "AAPL", Currency.USD, 3_000.0, 20.0, 210.0, StockMarket.US_SHARE)
    private val u2 = stock("伯克希尔", "BRK.B", Currency.USD, 5_000.0, 5.0, 400.0, StockMarket.US_SHARE)
    private val mixed = listOf(a1, a2, h1, u1, u2)

    private fun candle(date: String, close: Double) = Candle(date, close, close, close, close, 0.0)

    private fun item(label: String, bars: List<Candle>, shares: Double, costCny: Double, fx: Double = 1.0) =
        CurveItem(label, bars, shares, costCny, fx)

    private fun curveOf(items: List<CurveItem>, months: Int = 6) = comboMarketCurve(items, today, months)

    // ===== 1. 仍在用「含 0」轴的那根对比条（市场小卡）：规则一个都没动 =====

    @Test
    fun compareBarAxisStillContainsZeroAndUsesNiceTicks() {
        val ax = valueAxis(listOf(304_400.0, 221_000.0, 83_400.0, -12_600.0))
        assertTrue(ax.lo < 0.0)                   // 美股那组亏 → 轴必须跨过 0
        assertTrue(ax.hi > 0.0)
        assertTrue(ax.zeroRatio in 0.0..1.0)
        // 刻度自上而下单调递减，头尾就是上下界，而且全是有限数
        for (i in 1 until ax.ticks.size) assertTrue(ax.ticks[i] < ax.ticks[i - 1])
        assertEquals(ax.hi, ax.ticks.first(), 1e-6)
        assertEquals(ax.lo, ax.ticks.last(), 1e-6)
        assertTrue(ax.ticks.all { it.isFinite() })
        assertTrue("0 必须正好落在某一格上，基线才和网格线对得齐", ax.ticks.any { abs(it) < 1e-6 })
        assertTrue(ax.ticks.size in 3..10)
        // 相邻刻度等距，且步长是 1 / 2 / 2.5 / 5 / 10 × 10^n 这种整齐数
        val step = ax.ticks[0] - ax.ticks[1]
        for (i in 2 until ax.ticks.size) assertEquals(step, ax.ticks[i - 1] - ax.ticks[i], 1e-6)
        val norm = step / Math.pow(10.0, Math.floor(Math.log10(step)))
        assertTrue("步长不整齐: $step", listOf(1.0, 2.0, 2.5, 5.0, 10.0).any { abs(norm - it) < 1e-9 })
    }

    @Test
    fun compareBarAxisEdgeCasesDoNotProduceNaN() {
        val allZero = valueAxis(listOf(0.0, 0.0, 0.0))
        assertTrue(allZero.hi > allZero.lo)
        assertTrue(allZero.ticks.all { it.isFinite() })
        assertEquals(1.0, allZero.zeroRatio, 1e-9)      // 全零 → 基线在画布底部
        val empty = valueAxis(emptyList())
        assertTrue(empty.hi > empty.lo && empty.ticks.isNotEmpty())
        assertTrue(empty.ticks.all { it.isFinite() })
        val dirty = valueAxis(listOf(Double.NaN, Double.POSITIVE_INFINITY, 100.0))
        assertTrue(dirty.ticks.all { it.isFinite() })
        assertTrue(dirty.hi >= 100.0 && dirty.lo <= 0.0)
        val single = valueAxis(listOf(12_345.0))
        assertTrue(single.hi > single.lo && single.lo <= 0.0 && single.ticks.size >= 3)   // 单笔也不塌
    }


    @Test
    fun axisRatioIsMonotonicAndSafe() {
        val ax = valueAxis(listOf(0.0, 100.0, -50.0))
        assertEquals(0.0, axisRatio(ax.hi, ax), 1e-9)
        assertEquals(1.0, axisRatio(ax.lo, ax), 1e-9)
        assertEquals(0.5, axisRatio((ax.hi + ax.lo) / 2.0, ax), 1e-9)
        assertTrue(axisRatio(ax.hi * 2, ax) >= 0.0)             // 越界夹住，不给 Canvas 负比例
        assertTrue(axisRatio(Double.NaN, ax) <= 1.0)
        // 自上而下递减 = 值越大越靠上，曲线与柱子共用这一个映射
        assertTrue(axisRatio(80.0, ax) < axisRatio(20.0, ax))
    }

    // ===== 2. 红涨绿跌只有一条判据 =====

    @Test
    fun pnlRoleFollowsTheSameRedUpGreenDownJudge() {
        assertEquals(PnlRole.UP, pnlRole(0.0, true))
        assertEquals(PnlRole.UP, pnlRole(1.0, true))
        assertEquals(PnlRole.DOWN, pnlRole(-0.0001, true))
        assertEquals(PnlRole.NONE, pnlRole(100.0, false))
        assertEquals(PnlRole.NONE, pnlRole(null, true))
        assertEquals(PnlRole.NONE, pnlRole(Double.NaN, true))
        // 与界面既有的 `if (v >= 0) 红 else 绿` 一字不差
        listOf(-1e6, -1.0, -0.0, 0.0, 1.0, 1e6).forEach { v ->
            assertEquals(isRising(v), pnlRole(v, true) == PnlRole.UP)
        }
    }

    @Test
    fun curveRoleUsesTheSameJudgeAgainstTheBaseline() {
        val up = requireNotNull(curveOf(listOf(item("A", listOf(candle("2026-11-18", 12.0), candle("2026-11-19", 13.0)), 100.0, 1000.0))))
        assertTrue(up.gainAtEnd > 0.0)
        assertEquals(PnlRole.UP, curveRole(up))
        val down = requireNotNull(curveOf(listOf(item("A", listOf(candle("2026-11-18", 8.0), candle("2026-11-19", 7.0)), 100.0, 1000.0))))
        assertTrue(down.gainAtEnd < 0.0)
        assertEquals(PnlRole.DOWN, curveRole(down))
        // 一分不差（不涨不跌）算红，和平盘的卡片同一个颜色
        val flat = requireNotNull(curveOf(listOf(item("A", listOf(candle("2026-11-18", 10.0)), 100.0, 1000.0))))
        assertEquals(0.0, flat.gainAtEnd, 1e-9)
        assertEquals(PnlRole.UP, curveRole(flat))
        // 成本基线为 0 时不给涨跌配色，也不能拿 0 做分母除出一个 Infinity
        val noBase = ComboCurve(
            listOf("2026-11-18", "2026-11-19"), listOf(100.0, 200.0), 0.0, 1,
            emptyList(), 0, "2026-11-18", 0
        )
        assertEquals(PnlRole.NONE, curveRole(noBase))
        assertNull(noBase.pctAtEnd)
    }

    // ===== 3. 回溯曲线：日期对齐与不造假 =====

    @Test
    fun curveCarriesTheLastCloseForwardAcrossMarkets() {
        // A股 11-18/19/20 都开盘；美股 11-19 休市（只有 18 与 20）→ 并集轴 + 前向填充
        val a = item("茅台", listOf(candle("2026-11-18", 1500.0), candle("2026-11-19", 1520.0), candle("2026-11-20", 1490.0)), 100.0, 100_000.0)
        val us = item("苹果", listOf(candle("2026-11-18", 210.0), candle("2026-11-20", 215.0)), 20.0, 21_000.0, 7.0)
        val c = requireNotNull(curveOf(listOf(a, us)))
        assertEquals(listOf("2026-11-18", "2026-11-19", "2026-11-20"), c.dates)
        // 11-19：A股用当天收盘，美股沿用 11-18 的 210 —— 绝不填 0，也绝不把这天丢掉
        assertEquals(1500.0 * 100 + 210.0 * 20 * 7, c.values[0], 1e-6)
        assertEquals(1520.0 * 100 + 210.0 * 20 * 7, c.values[1], 1e-6)
        assertEquals(1490.0 * 100 + 215.0 * 20 * 7, c.values[2], 1e-6)
        assertEquals(1, c.carriedDays)                        // 只有 (11-19, 苹果) 这一对是延续来的
        assertEquals(2, c.usedCount)
        assertTrue(c.skipped.isEmpty())
        assertEquals(0, c.droppedDays)
        assertEquals(121_000.0, c.baseline, 1e-6)             // 100,000 + 21,000
        assertEquals("2026-11-20", c.lastDate)
        assertEquals(c.values.last(), c.lastValue, 1e-9)
        assertTrue(c.drawable)
        c.values.forEach { assertTrue(it > 0.0 && it.isFinite()) }
    }

    @Test
    fun curveStartsWhenTheLastHoldingHasItsFirstBar() {
        // 一只老股票（11-10 起）+ 一只新股（11-18 才有第一根）：起点必须后移到 11-18
        val old = item("老股票", (10..20).map { candle("2026-11-%02d".format(it), 20.0 + it) }, 100.0, 18_000.0)
        val ipo = item("新股", listOf(candle("2026-11-18", 30.0), candle("2026-11-19", 33.0)), 500.0, 15_000.0)
        val c = requireNotNull(curveOf(listOf(old, ipo), months = 1))
        assertEquals("2026-11-18", c.alignedFrom)
        assertEquals(listOf("2026-11-18", "2026-11-19", "2026-11-20"), c.dates)
        assertEquals(8, c.droppedDays)                        // 11-10 ~ 11-17 那 8 天整段不画
        // 每个点都含两只标的，绝没有「只有老股票」的半截账
        assertEquals(38.0 * 100 + 30.0 * 500, c.values[0], 1e-6)
        assertEquals(39.0 * 100 + 33.0 * 500, c.values[1], 1e-6)
        assertEquals(40.0 * 100 + 33.0 * 500, c.values[2], 1e-6)   // 11-20 新股休市，沿用 11-19
        assertEquals(1, c.carriedDays)
        assertEquals(33_000.0, c.baseline, 1e-6)
        assertFalse(c.dates.any { it < "2026-11-18" })
        assertTrue(c.values.none { it == 2800.0 || it == 2900.0 })
        assertTrue(c.values.none { it == 0.0 })               // 一个补出来的零都不会出现
    }

    @Test
    fun curveBaselineAndLastPointMatchTheExistingSummaries() {
        // 每只标的最后一根收盘价 == 这条记录的快照现价 → 末点必须 == stockSummary.marketCny
        val entries = listOf(a1, h1, u1)
        val items = entries.map { e ->
            item(
                e.name,
                listOf(candle("2026-11-18", e.pricePerShare * 0.98), candle("2026-11-19", e.pricePerShare)),
                e.shares, e.amount * fxToCny(e.currency, s), fxToCny(e.currency, s)
            )
        }
        val c = requireNotNull(curveOf(items, months = 1))
        val st = stockSummary(entries, s)
        assertEquals(st.costCny, c.baseline, 1e-6)
        assertEquals(st.marketCny, c.lastValue, 1e-6)
        assertEquals(251_400.0, c.lastValue, 1e-6)
        assertEquals(166_000.0, c.baseline, 1e-6)
        assertEquals(c.lastValue - c.baseline, c.gainAtEnd, 1e-9)
        assertEquals((c.lastValue - c.baseline) / c.baseline * 100.0, c.pctAtEnd!!, 1e-9)
        // 末点相对基线的涨跌方向，与类目总账那份 pnl 一致（同一批笔、同一个 v2.8 口径）
        assertEquals(st.pnlCny, c.gainAtEnd, 1e-6)
        assertEquals(isRising(st.pnlCny), isRising(c.gainAtEnd))
        assertEquals(0, c.carriedDays)                        // 两只市场同一天都有 K 线 → 没有延续
    }

    @Test
    fun curveSkipsHoldingsWithAReasonInChinese() {
        val noShares = item("没填股数", listOf(candle("2026-11-19", 10.0)), 0.0, 5_000.0)
        val noCost = item("没填成本", listOf(candle("2026-11-19", 10.0)), 100.0, 0.0)
        val noFx = item("汇率填成0", listOf(candle("2026-11-19", 10.0)), 100.0, 5_000.0, 0.0)
        val noBars = item("没有K线", emptyList(), 100.0, 5_000.0)
        val ok = item("正常", listOf(candle("2026-11-19", 10.0), candle("2026-11-20", 11.0)), 100.0, 1_000.0)
        val c = requireNotNull(curveOf(listOf(noShares, noCost, noFx, noBars, ok)))
        assertEquals(1, c.usedCount)
        assertEquals(4, c.skipped.size)
        val reasons = c.skipped.joinToString("|") { "${it.first}:${it.second}" }
        assertTrue(reasons.contains("没填股数:没填股数"))
        assertTrue(reasons.contains("没填成本:没填买入成本，没有基线可比"))
        assertTrue(reasons.contains("汇率填成0:这个币种的汇率填成了 0"))
        assertTrue(reasons.contains("没有K线:这段时间没有可用的日 K 线"))
        // 被跳过的笔一分都不能进曲线，也不进基线
        assertEquals(1_000.0, c.baseline, 1e-9)
        assertEquals(1_100.0, c.lastValue, 1e-9)
        assertEquals(listOf("2026-11-19", "2026-11-20"), c.dates)
    }

    @Test
    fun curveReturnsNullInsteadOfAFakeLineWhenNothingIsPlottable() {
        assertNull(comboMarketCurve(emptyList(), today, 3))
        assertNull(curveOf(listOf(item("没有K线", emptyList(), 100.0, 1_000.0))))
        assertNull(curveOf(listOf(item("脏收盘价", listOf(candle("2026-11-19", 0.0)), 100.0, 1_000.0))))
        assertNull(curveOf(listOf(item("负收盘价", listOf(candle("2026-11-19", -3.0)), 100.0, 1_000.0))))
        // 窗口内一根都没有（历史太短）也是 null，而不是画一条贴着 0 的假线
        assertNull(curveOf(listOf(item("太早", listOf(candle("2020-01-02", 8.0)), 100.0, 1_000.0)), months = 1))
        // 脏股数 / 脏汇率同样进不来
        assertNull(curveOf(listOf(item("脏股数", listOf(candle("2026-11-19", 8.0)), Double.NaN, 1_000.0))))
        assertNull(curveOf(listOf(item("脏汇率", listOf(candle("2026-11-19", 8.0)), 100.0, 1_000.0, Double.NaN))))
    }

    @Test
    fun curveWindowsByCalendarMonthsNotBarCount() {
        val bars = listOf(
            candle("2026-05-20", 10.0), candle("2026-08-01", 11.0),
            candle("2026-10-20", 12.0), candle("2026-11-19", 13.0), candle("2026-11-20", 14.0)
        )
        // today = 11-20：往回一个自然月 = 10-20 起（含），5 月、8 月那些根不要
        val one = requireNotNull(curveOf(listOf(item("X", bars, 100.0, 900.0)), months = 1))
        assertEquals(listOf("2026-10-20", "2026-11-19", "2026-11-20"), one.dates)
        assertEquals(1_200.0, one.values.first(), 1e-6)
        assertEquals(900.0, one.baseline, 1e-6)
        // 三个月：8-01 那根还在窗口外（cutoff = 08-20），结果同一个月轴
        val three = requireNotNull(curveOf(listOf(item("X", bars, 100.0, 900.0)), months = 3))
        assertEquals(listOf("2026-10-20", "2026-11-19", "2026-11-20"), three.dates)
        // 0 = 接口能给的全部
        val all = requireNotNull(curveOf(listOf(item("X", bars, 100.0, 900.0)), months = 0))
        assertEquals(5, all.dates.size)
        assertEquals("2026-05-20", all.alignedFrom)
        assertEquals(0, all.droppedDays)
        assertEquals(1_400.0, all.lastValue, 1e-6)
    }

    @Test
    fun curveWithASingleDayIsReportedNotDrawnAsALine() {
        val c = requireNotNull(curveOf(listOf(item("只有一天", listOf(candle("2026-11-20", 12.0)), 100.0, 1_000.0)), months = 1))
        assertEquals(1, c.dates.size)
        assertEquals(1, c.values.size)
        assertFalse(c.drawable)
        assertEquals(1_200.0, c.lastValue, 1e-6)
        assertEquals(20.0, c.pctAtEnd!!, 1e-9)               // 数字仍然算得出来，只是线连不出来
        // 轴照样给得出来，界面可以画那一个点 + 基线，而不是整块空白
        val ax = curveAxis(c)
        assertTrue(ax.hi >= 1_200.0 && ax.lo <= 1_000.0 && ax.ticks.size >= 2)
        assertTrue(ax.ticks.all { it.isFinite() })
    }

    @Test
    fun curveIsSortedAndLastRowWinsWhenDatesRepeat() {
        val messy = listOf(
            candle("2026-11-20", 12.0), candle("2026-11-18", 10.0),
            candle("2026-11-19", 11.0), candle("2026-11-19", 11.5)
        )
        val c = requireNotNull(curveOf(listOf(item("X", messy, 100.0, 1_000.0)), months = 1))
        assertEquals(listOf("2026-11-18", "2026-11-19", "2026-11-20"), c.dates)
        assertEquals(c.dates.size, c.values.size)
        // 乱序输入排好序；同一天重复行取后面那根（与 parseCandles「留更接近最新快照那条」同一口径）
        assertEquals(1_150.0, c.values[1], 1e-6)
        assertEquals(1_200.0, c.values[2], 1e-6)
        // 轴一定装得下所有点与基线
        val ax = curveAxis(c)
        c.values.forEach { assertTrue(it >= ax.lo - 1e-9 && it <= ax.hi + 1e-9) }
        assertTrue(c.baseline <= ax.hi + 1e-9)
    }

    @Test
    fun curveIsDeterministicForTheSameInputs() {
        val items = listOf(
            item("A股", listOf(candle("2026-11-18", 20.0), candle("2026-11-20", 22.0)), 100.0, 1_800.0),
            item("港股", listOf(candle("2026-11-19", 30.0), candle("2026-11-20", 31.0)), 200.0, 5_400.0, 0.9)
        )
        val first = requireNotNull(curveOf(items, months = 1))
        val second = requireNotNull(curveOf(items.reversed(), months = 1))
        assertEquals(first.dates, second.dates)
        assertEquals(first.baseline, second.baseline, 1e-9)
        first.values.forEachIndexed { i, v -> assertEquals(v, second.values[i], 1e-9) }
        // 两只市场的交易日不同 → 起点后移到 11-19，中间有延续
        assertEquals("2026-11-19", first.alignedFrom)
        assertTrue(first.carriedDays >= 1)
        // 末点 = 22*100 + 31*200*0.9
        assertEquals(22.0 * 100 + 31.0 * 200 * 0.9, first.lastValue, 1e-6)
    }

    // ===== 4. 掩码：金额只经 wan / amountNum 一个口子，百分比不受影响 =====
    // v4.0 只把这一段的**显示字符串**换成固定三位小数；掩码规则、pnl 的数值、
    // 「百分比不受掩码影响」这三条口径一个字都没动。

    @Test
    fun chartLabelsMaskAmountsButNeverPercentages() {
        val pnl = -12_000.0
        Privacy.hideAmounts = false
        assertEquals("−1.200万", signedWan(pnl))
        assertEquals("1.200万", wan(abs(pnl)))
        assertEquals("12,000.000", amountNum(abs(pnl)))
        assertEquals("-60.000%", signedPct(-60.0))
        try {
            Privacy.hideAmounts = true
            // 柱子上直接标的那个数、市场小卡上的原币数、值轴刻度全部成掩码
            assertEquals("+" + Privacy.MASK, signedWan(0.0))
            assertEquals("−" + Privacy.MASK, signedWan(pnl))
            assertEquals(Privacy.MASK, wan(abs(pnl)))
            assertEquals(Privacy.MASK, wan(12_345.0))
            assertEquals(Privacy.MASK, amountNum(abs(pnl)))
            // 百分比一个字符都不变（v2.7 口径：图上的 pct / signedPct 不受影响）
            assertEquals("-60.000%", signedPct(-60.0))
            assertEquals("+60.000%", signedPct(60.0))
        } finally {
            Privacy.hideAmounts = false
        }
        assertEquals("1.200万", wan(abs(pnl)))
    }

    // ===== 曲线轴不强行含 0：市值曲线看的是波动，不是离零有多远 =====

    @Test
    fun curveAxisDoesNotForceZeroSoTheWiggleIsReadable() {
        // 190 万 ~ 210 万之间晃的组合：轴要是从 0 起，整条线会被压成贴顶的一条直线
        val bars = (0 until 10).map { candle("2026-11-%02d".format(it + 10), 190.0 + it * 2.2) }
        val c = requireNotNull(curveOf(listOf(item("大仓位", bars, 10_000.0, 1_950_000.0)), months = 1))
        val ax = curveAxis(c)
        assertTrue("曲线轴不该被 0 撑开：lo=${ax.lo}", ax.lo > 1_000_000.0)
        val used = (c.values.maxOrNull()!! - c.values.minOrNull()!!) / ax.span
        assertTrue("波动应占画布一大半，实得 $used", used > 0.5)
        c.values.forEach { assertTrue(it >= ax.lo - 1e-9 && it <= ax.hi + 1e-9) }
        assertTrue(c.baseline >= ax.lo - 1e-9 && c.baseline <= ax.hi + 1e-9)
        assertTrue(ax.ticks.size in 2..9)
    }

    @Test
    fun flatCurveStillGetsANonDegenerateAxisWithoutZero() {
        val bars = listOf(candle("2026-11-18", 20.0), candle("2026-11-19", 20.0))
        val c = requireNotNull(curveOf(listOf(item("一动不动", bars, 100.0, 2_000.0)), months = 1))
        val ax = curveAxis(c)
        assertTrue(ax.span > 0.0 && ax.span.isFinite())
        assertTrue(ax.ticks.all { it.isFinite() })
        assertTrue(axisRatio(c.lastValue, ax) in 0.0..1.0)
    }

}
