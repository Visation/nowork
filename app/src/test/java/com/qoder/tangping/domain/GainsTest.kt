package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.PriceBaseline
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** v2.4：今日 / 本周 / 本月 / 本年收益 */
class GainsTest {

    // 2026-11-16 是周一
    private val monday = LocalDate.of(2026, 11, 16)
    private val friday = LocalDate.of(2026, 11, 20)
    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun stock(
        code: String = "600519", price: Double = 1438.55, prev: Double = 1435.26,
        shares: Double = 100.0, currency: Currency = Currency.CNY
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = "茅台", code = code, amount = 100_000.0,
        shares = shares, pricePerShare = price, prevClose = prev, currency = currency
    )

    private fun bars() = listOf(
        DailyBar("2025-12-30", 1300.0),
        DailyBar("2025-12-31", 1310.0),   // 去年最后一个交易日 → 本年基准
        DailyBar("2026-01-05", 1320.0),
        DailyBar("2026-10-30", 1400.0),   // 上月最后一个交易日 → 本月基准
        DailyBar("2026-11-02", 1410.0),
        DailyBar("2026-11-13", 1420.0),   // 上周最后一个交易日 → 本周基准
        DailyBar("2026-11-16", 1438.55)
    )

    @Test
    fun periodKeysAndElapsedDaysFollowTheCalendar() {
        assertEquals("2026-11-16", weekKeyOf(monday))
        assertEquals("周一当天本周只过了 1 天", 1, daysElapsedIn(GainPeriod.WEEK, monday))
        assertEquals("2026-11-16", weekKeyOf(friday))
        assertEquals(5, daysElapsedIn(GainPeriod.WEEK, friday))
        assertEquals("2026-11", monthKeyOf(friday))
        assertEquals(20, daysElapsedIn(GainPeriod.MONTH, friday))
        assertEquals("2026", yearKeyOf(friday))
        assertEquals(1, daysElapsedIn(GainPeriod.TODAY, friday))
        assertEquals("2026-01-01", periodStartOf(GainPeriod.YEAR, friday).toString())
        assertEquals(324, daysElapsedIn(GainPeriod.YEAR, friday))
        // 闰年 2 月 29 日：本年已过 60 天
        assertEquals(60, daysElapsedIn(GainPeriod.YEAR, LocalDate.of(2028, 2, 29)))
    }

    @Test
    fun baselinesAreTheLastCloseBeforeEachPeriodStarts() {
        val b = baselineFrom("sh600519", bars(), monday, "2026-11-16 11:30")
        assertEquals(1420.0, b.weekBase, 0.001)
        assertEquals(1400.0, b.monthBase, 0.001)
        assertEquals(1310.0, b.yearBase, 0.001)
        assertEquals("2026-11-16", b.weekKey)
        assertEquals("2026-11", b.monthKey)
        assertEquals("2026", b.yearKey)
    }

    @Test
    fun newlyListedStockHasNoYearBaseline() {
        val young = listOf(DailyBar("2026-08-03", 20.0), DailyBar("2026-11-13", 22.0))
        val b = baselineFrom("sz301999", young, monday, "stamp")
        assertEquals(22.0, b.weekBase, 0.001)
        assertEquals("八月就上市了，本月基准取到 8 月那根", 20.0, b.monthBase, 0.001)
        assertEquals("今年才上市，没有去年年末收盘", 0.0, b.yearBase, 0.001)
    }

    @Test
    fun staleBaselinesAreIgnoredAfterThePeriodRollsOver() {
        val b = baselineFrom("sh600519", bars(), monday, "stamp")
        assertEquals(1420.0, b.baseFor(GainPeriod.WEEK, friday), 0.001)
        // 下周一：这份周基准失效，月 / 年基准还在
        val nextMonday = LocalDate.of(2026, 11, 23)
        assertEquals(0.0, b.baseFor(GainPeriod.WEEK, nextMonday), 0.001)
        assertEquals(1400.0, b.baseFor(GainPeriod.MONTH, nextMonday), 0.001)
        assertEquals(0.0, b.baseFor(GainPeriod.MONTH, LocalDate.of(2026, 12, 1)), 0.001)
        assertEquals(1310.0, b.baseFor(GainPeriod.YEAR, LocalDate.of(2026, 12, 31)), 0.001)
        assertEquals(0.0, b.baseFor(GainPeriod.YEAR, LocalDate.of(2027, 1, 4)), 0.001)
    }

    @Test
    fun todayGainIsPriceMinusPrevCloseTimesShares() {
        val e = stock()
        val d = AppData(settings = s, entries = listOf(e))
        val g = e.periodGain(GainPeriod.TODAY, d, monday)!!
        assertEquals((1438.55 - 1435.26) * 100, g.amountCny, 0.01)
        assertEquals(0.2292, g.pct!!, 0.001)
    }

    @Test
    fun weekMonthYearGainsUseTheStoredBaselines() {
        val e = stock()
        val d = AppData(
            settings = s, entries = listOf(e),
            baselines = listOf(baselineFrom("sh600519", bars(), monday, "stamp"))
        )
        assertEquals((1438.55 - 1420.0) * 100, e.periodGain(GainPeriod.WEEK, d, monday)!!.amountCny, 0.01)
        assertEquals((1438.55 - 1400.0) * 100, e.periodGain(GainPeriod.MONTH, d, monday)!!.amountCny, 0.01)
        assertEquals((1438.55 - 1310.0) * 100, e.periodGain(GainPeriod.YEAR, d, monday)!!.amountCny, 0.01)
        assertEquals("本年 +9.81%", 9.813, e.periodGain(GainPeriod.YEAR, d, monday)!!.pct!!, 0.01)
    }

    @Test
    fun missingBaselineOrPriceGivesNoNumberAtAll() {
        val e = stock()
        val noBase = AppData(settings = s, entries = listOf(e))
        assertNotNull("昨收有就能算今日", e.periodGain(GainPeriod.TODAY, noBase, monday))
        assertNull("没取到基准就不给本周收益", e.periodGain(GainPeriod.WEEK, noBase, monday))
        assertNull(e.periodGain(GainPeriod.YEAR, noBase, monday))

        val noPrev = stock(prev = 0.0)
        assertNull("没昨收也算不出今日", noPrev.periodGain(GainPeriod.TODAY, noBase, monday))
        val unpriced = stock(price = 0.0)
        assertNull(unpriced.periodGain(GainPeriod.YEAR, noBase, monday))
    }

    @Test
    fun foreignStockGainsAreConvertedToRenminbi() {
        val us = stock(code = "AAPL", price = 356.27, prev = 354.88, shares = 10.0, currency = Currency.USD)
        val d = AppData(
            settings = s, entries = listOf(us),
            // 基准表里存的是带交易所后缀的行情 key
            baselines = listOf(
                PriceBaseline(
                    key = "usAAPL.OQ", weekBase = 350.0, weekKey = weekKeyOf(monday),
                    monthBase = 340.0, monthKey = monthKeyOf(monday),
                    yearBase = 250.0, yearKey = yearKeyOf(monday), updatedAt = "stamp"
                )
            )
        )
        assertEquals((356.27 - 354.88) * 10 * 7.0, us.periodGain(GainPeriod.TODAY, d, monday)!!.amountCny, 0.01)
        assertEquals((356.27 - 350.0) * 10 * 7.0, us.periodGain(GainPeriod.WEEK, d, monday)!!.amountCny, 0.01)
        assertEquals((356.27 - 250.0) * 10 * 7.0, us.periodGain(GainPeriod.YEAR, d, monday)!!.amountCny, 0.01)
    }

    @Test
    fun depositAccruesInterestByElapsedDays() {
        val dep = AssetEntry(
            categoryId = Builtins.BANK, name = "定期", amount = 100_000.0,
            annualRate = 3.65, interestMode = InterestMode.SIMPLE
        )
        val d = AppData(settings = s, entries = listOf(dep))
        assertEquals("10 万 × 3.65% ÷ 365 = 10 元/天", 10.0, dep.periodGain(GainPeriod.TODAY, d, monday)!!.amountCny, 0.001)
        assertEquals(50.0, dep.periodGain(GainPeriod.WEEK, d, friday)!!.amountCny, 0.001)
        assertEquals(200.0, dep.periodGain(GainPeriod.MONTH, d, friday)!!.amountCny, 0.001)
        assertEquals(3240.0, dep.periodGain(GainPeriod.YEAR, d, friday)!!.amountCny, 0.01)
    }

    @Test
    fun compoundWealthProductUsesTheCompoundFormula() {
        val simple = AssetEntry(
            categoryId = Builtins.ALIPAY, name = "理财", amount = 100_000.0,
            annualRate = 3.65, interestMode = InterestMode.SIMPLE
        )
        val compound = simple.copy(interestMode = InterestMode.COMPOUND)
        val d = AppData(settings = s, entries = listOf(simple))
        val gs = simple.periodGain(GainPeriod.YEAR, d, friday)!!
        val gc = compound.periodGain(GainPeriod.YEAR, d, friday)!!
        assertTrue("同期限复利口径低于单利口径（单利把利息也按全额计）", gc.amountCny < gs.amountCny)
        assertEquals(100_000.0 * (Math.pow(1.0365, 324.0 / 365.0) - 1.0), gc.amountCny, 0.01)
        assertTrue(gc.amountCny > 0.0)
    }

    @Test
    fun zeroInterestCashNeverEarnsAnything() {
        val cash = AssetEntry(
            categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = 200_000.0,
            annualRate = 3.0, interestMode = InterestMode.NONE
        )
        val noRate = cash.copy(interestMode = InterestMode.SIMPLE, annualRate = 0.0)
        val d = AppData(settings = s, entries = listOf(cash))
        GainPeriod.values().forEach { p ->
            assertEquals("不计息就是 0（哪怕填了年利率）", 0.0, cash.periodGain(p, d, friday)!!.amountCny, 0.0)
            assertEquals(0.0, noRate.periodGain(p, d, friday)!!.amountCny, 0.0)
        }
        assertNull("本金 0 没什么可算", cash.copy(amount = 0.0).periodGain(GainPeriod.TODAY, d, friday))
    }

    @Test
    fun categoryTotalsAddUpWhatIsKnownAndReportTheRest() {
        val a = stock(code = "600519", price = 1438.55, prev = 1435.26, shares = 100.0)
        val b = stock(code = "000001", price = 12.0, prev = 11.0, shares = 1000.0)
        val noPrice = stock(code = "300750", price = 0.0, prev = 0.0)
        val d = AppData(settings = s, entries = listOf(a, b, noPrice))
        val t = periodTotal(d.entries, GainPeriod.TODAY, d, monday)
        assertEquals(329.0 + 1000.0, t.amountCny, 0.01)
        assertEquals(2, t.counted)
        assertEquals(1, t.missing)
        assertEquals(1435.26 * 100 + 11.0 * 1000, t.baseCny, 0.01)
        assertEquals(1329.0 / (143526.0 + 11000.0) * 100, t.pct!!, 0.001)

        val week = periodTotal(d.entries, GainPeriod.WEEK, d, monday)
        assertEquals("一只都没基准", 0, week.counted)
        assertEquals(3, week.missing)
        assertNull(week.pct)
    }

    @Test
    fun klineParserAcceptsBothQfqAndPlainDayRows() {
        val qfq = """{"code":0,"data":{"sh600519":{"qfqday":[
            ["2026-11-13","1420.0","1421.0","1430.0","1410.0","100"],
            ["2026-11-16","1430.0","1438.55","1440.0","1425.0","200"]]}}}"""
        val bars = parseKline(qfq, "sh600519").getOrThrow()
        assertEquals(2, bars.size)
        assertEquals("2026-11-13", bars[0].date)
        assertEquals(1421.0, bars[0].close, 0.001)

        val plain = """{"code":0,"data":{"hk00700":{"day":[
            ["2026-11-16","390.0","393.6","395.0","388.0","1"],
            ["2026-11-13","380.0","386.6","388.0","378.0","1"]]}}}"""
        val hk = parseKline(plain, "hk00700").getOrThrow()
        assertEquals("按日期排好序", "2026-11-13", hk[0].date)
        assertEquals(386.6, hk[0].close, 0.001)

        assertTrue(parseKline("不是 JSON", "sh600519").isFailure)
        assertTrue(parseKline("""{"data":{}}""", "sh600519").isFailure)
        assertTrue(parseKline("""{"data":{"sh600519":{"qfqday":[]}}}""", "sh600519").isFailure)
    }

    @Test
    fun usKlineKeyNeedsTheExchangeSuffixFromTheQuote() {
        val q = Quote(
            key = "usAAPL", name = "苹果", code = "AAPL.OQ", price = 356.27, prevClose = 354.88,
            change = 1.39, changePct = 0.39, time = "2026-11-13 16:00", board = Board.US
        )
        assertEquals("usAAPL.OQ", klineKey(q))
        val a = q.copy(key = "sh600519", code = "600519", board = Board.SH_A)
        assertEquals("sh600519", klineKey(a))
    }

    @Test
    fun legacyJsonWithoutBaselinesStillLoads() {
        val legacy = """
            {"settings":{"currentAge":35},
             "entries":[{"id":"s1","categoryId":"stock","name":"老持仓","code":"600519","amount":10000,
                         "shares":100,"pricePerShare":1438.55}]}
        """.trimIndent()
        val d = Store.decode(legacy)!!
        assertTrue("旧数据没有基准表", d.baselines.isEmpty())
        val e = d.entries[0]
        assertEquals(0.0, e.prevClose, 0.0)
        assertNull("旧数据今日收益要等刷新后才有", e.periodGain(GainPeriod.TODAY, d, monday))
        assertNull(e.periodGain(GainPeriod.YEAR, d, monday))
    }

    /**
     * v2.9 修复四：`pricePerShare / prevClose` 是刷新时留在机上的，
     * 自动刷新只在股票类目页开着时才跑，隔了周末 / 休市 / 断网，那对价格可能就是上周的。
     * 周 / 月 / 年三个口径靠 key 自己会失效，唯独「今日」直接拿昨收算，数字照给、还写成「今日」。
     * 这里不吞数字（免得周末误伤），只把措辞改对。
     */
    @Test
    fun quoteDateComesFromTheRecordedPriceTime() {
        val e = stock().copy(priceTime = "2026-11-20 15:00")
        assertEquals("取价时间的前 10 位就是行情那一天", LocalDate.of(2026, 11, 20), e.quoteDate())
        // 斜杠写法（手改 / 导入的 JSON）也认
        assertEquals(LocalDate.of(2026, 11, 20), e.copy(priceTime = "2026/11/20 15:00").quoteDate())
        assertNull("没记时间就无法判断是不是今天的", e.copy(priceTime = "").quoteDate())
        assertNull("认不出的写法当没有", e.copy(priceTime = "还没查").quoteDate())
        assertNull("日期本身不合法也当没有", e.copy(priceTime = "2026-13-45 15:00").quoteDate())
        assertNull("短于一个日期切不出来", e.copy(priceTime = "11-20").quoteDate())
    }

    @Test
    fun stalePriceIsFlaggedOnlyForMarketValueEntries() {
        val fri = stock().copy(priceTime = "2026-11-20 15:00")
        assertTrue("周五取的价，周三看就是陈旧的", fri.priceStale(LocalDate.of(2026, 11, 25)))
        assertTrue("同一天取的就不算陈旧", !fri.priceStale(LocalDate.of(2026, 11, 20)))
        assertTrue("没记取价时间就不能假装是今天的", stock().copy(priceTime = "").priceStale(monday))
        assertTrue("未来的时间戳不当陈旧", !fri.priceStale(LocalDate.of(2026, 11, 19)))
        assertTrue("没取到现价谈不上陈旧", stock(price = 0.0).copy(priceTime = "2026-11-20 15:00")
            .let { !it.priceStale(LocalDate.of(2026, 11, 25)) })
        val dep = AssetEntry(categoryId = Builtins.ALIPAY, name = "余额宝", amount = 50_000.0,
            annualRate = 3.2, pricePerShare = 1.2, priceTime = "2026-11-01 09:00")
        assertTrue("利息计提口径不看现价，永远按今天算", !dep.priceStale(LocalDate.of(2026, 11, 25)))
    }

    @Test
    fun todayLabelNamesTheDateWhenTheQuoteIsOld() {
        val fri = stock().copy(priceTime = "2026-11-20 15:00")
        assertEquals("今日", fri.todayGainLabel(LocalDate.of(2026, 11, 20)))
        assertEquals("上次行情（11-20）", fri.todayGainLabel(LocalDate.of(2026, 11, 25)))
        assertEquals("上次行情（未记时间）", stock().todayGainLabel(monday))
        val kept = fri.periodGain(GainPeriod.TODAY, AppData(settings = s, entries = listOf(fri)),
            LocalDate.of(2026, 11, 25))!!
        assertEquals("数字照旧给，只是不再冒充今日", 329.0, kept.amountCny, 0.01)
        assertEquals(329.0 / 143_526.0 * 100.0, kept.pct!!, 0.0001)

        val fresh = stock(code = "000001").copy(priceTime = "2026-11-25 15:00")
        assertEquals("一组里全新鲜才叫今日", "今日", todayGainLabelFor(listOf(fresh, fri.copy(priceTime = "2026-11-25 15:00")), LocalDate.of(2026, 11, 25)))
        assertEquals("有一笔陈旧就整体换措辞，日期取最早那个",
            "上次行情（11-20）", todayGainLabelFor(listOf(fresh, fri), LocalDate.of(2026, 11, 25)))
        assertEquals("没有日期可报时说明原因",
            "上次行情（未记时间）", todayGainLabelFor(listOf(stock()), monday))
    }
}