package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.PriceBaseline
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v3.6：股票按 A股 / 港股 / 美股分账。
 *
 * 三条主线：
 * 1. **分组规则**（代码优先、6 位补零港股靠市场字段消歧义、ETF / 可转债归 A股、代码空或认不出来才退回字段）；
 * 2. **口径复用**：每一组的数字都是 [stockSummary] / [periodTotal] 自己跑出来的，
 *    所以「各市场之和 == 全类目合计」必须成立（1e-6 容差），v2.8 的「没填成本算市值不算比例」不许回退；
 * 3. **币种**：折算永远按每条记录自己的 [AssetEntry.currency]（[identityFx] 那份就是原币账），
 *    填岔了要能被 `mismatchCount` 看出来，汇率填成 0 时原币账照样出得来。
 *
 * `today` 一律参数注入（2026-11-20 是周五），纯函数里不读时钟。
 */
class StockGroupsTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)
    private val today = LocalDate.of(2026, 11, 20)   // 周五，本周基准 = 11-13 那根

    private fun stock(
        name: String, code: String, currency: Currency,
        amount: Double, shares: Double, price: Double, prev: Double,
        market: StockMarket = StockMarket.A_SHARE
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = name, code = code, currency = currency,
        amount = amount, shares = shares, pricePerShare = price, prevClose = prev, market = market
    )

    // ===== 六个市场混合的样本（A股 3 笔 / 港股 1 笔 / 美股 2 笔）=====
    private val a1 = stock("贵州茅台", "600519", Currency.CNY, 100_000.0, 100.0, 1500.0, 1400.0)
    private val a2 = stock("沪深300ETF", "510300", Currency.CNY, 20_000.0, 10_000.0, 3.9, 3.8)
    private val a3 = stock("某某转债", "113009", Currency.CNY, 5_000.0, 40.0, 120.0, 118.0)
    private val h1 = stock("腾讯控股", "00700", Currency.HKD, 50_000.0, 200.0, 400.0, 380.0, StockMarket.HK_SHARE)
    private val u1 = stock("苹果", "AAPL", Currency.USD, 3_000.0, 20.0, 210.0, 200.0, StockMarket.US_SHARE)
    private val u2 = stock("伯克希尔", "BRK.B", Currency.USD, 5_000.0, 5.0, 400.0, 390.0, StockMarket.US_SHARE)
    private val mixed = listOf(a1, a2, a3, h1, u1, u2)

    /** 基准价：A股 / 港股 / 美股各一份，key 与 parseTicker 解析出来的一致 */
    private fun appData(entries: List<AssetEntry> = mixed, settings: Settings = s) = AppData(
        settings = settings,
        entries = entries,
        baselines = listOf(
            PriceBaseline("sh600519", weekBase = 1420.0, weekKey = "2026-11-16",
                monthBase = 1400.0, monthKey = "2026-11", yearBase = 1310.0, yearKey = "2026"),
            PriceBaseline("hk00700", weekBase = 380.0, weekKey = "2026-11-16",
                monthBase = 370.0, monthKey = "2026-11", yearBase = 300.0, yearKey = "2026"),
            PriceBaseline("usAAPL", weekBase = 200.0, weekKey = "2026-11-16",
                monthBase = 195.0, monthKey = "2026-11", yearBase = 150.0, yearKey = "2026")
        )
    )

    private fun groupOf(list: List<AssetEntry>, m: StockMarket, settings: Settings = s): StockMarketGroup =
        stockMarketGroups(list, settings).firstOrNull { it.market == m }
            ?: throw AssertionError("没有 $m 这个分组：${stockMarketGroups(list, settings).map { it.market }}")

    // ===== 1) 分组规则 =====

    /** 代码明确是港股 / 美股时**以代码为准**，哪怕记录里市场选的是 A股（与 v2.6 冲突守卫同一口径） */
    @Test
    fun explicitHkOrUsCodeWinsOverTheMarketField() {
        assertEquals(StockMarket.HK_SHARE, stockMarketOf(h1))
        assertEquals("代码写着 .HK 就是港股", StockMarket.HK_SHARE,
            stockMarketOf(h1.copy(market = StockMarket.A_SHARE)))
        assertEquals("hk00700 这种前缀写法", StockMarket.HK_SHARE,
            stockMarketOf(a1.copy(code = "hk00700", market = StockMarket.A_SHARE)))
        assertEquals(StockMarket.US_SHARE, stockMarketOf(u1))
        assertEquals("带交易所后缀", StockMarket.US_SHARE,
            stockMarketOf(u1.copy(code = "AAPL.US", market = StockMarket.A_SHARE)))
        assertEquals("us 前缀", StockMarket.US_SHARE,
            stockMarketOf(u1.copy(code = "usAAPL", market = StockMarket.A_SHARE)))
        listOf(h1, u1).forEach {
            assertEquals(MarketBasis.FROM_CODE, stockMarketBasisOf(it).second)
        }
    }

    /**
     * 港股写成 6 位补零（000700）时，光看代码会被当成深A「模塑科技」——
     * 这正是 v2.6 让 `parseTicker` 带上市场参数的原因，分组沿用同一份消歧义结果。
     */
    @Test
    fun sixDigitZeroPaddedHkCodeUsesTheMarketFieldToDisambiguate() {
        val hk = AssetEntry(categoryId = Builtins.STOCK, name = "腾讯", code = "000700",
            currency = Currency.HKD, market = StockMarket.HK_SHARE, shares = 100.0, pricePerShare = 400.0)
        assertEquals("市场选了港股 → 归港股", StockMarket.HK_SHARE, stockMarketOf(hk))
        assertEquals("按港股解出来的 key", "hk00700", parseTicker(hk.code, hk.market)!!.key)
        assertEquals("市场没选港股时它确实是深A", StockMarket.A_SHARE,
            stockMarketOf(hk.copy(market = StockMarket.A_SHARE)))
    }

    /** ETF / LOF / 可转债 / 科创板 / 创业板都是 A股的钱，不能因为板块不同被甩到别处 */
    @Test
    fun etfLofAndConvertibleBondsGroupAsAshare() {
        val codes = listOf("600519", "000001", "300750", "301999", "688111", "510300", "159915", "113009", "123100")
        codes.forEach { c ->
            assertEquals("$c 该算进 A股", StockMarket.A_SHARE, stockMarketOf(a1.copy(code = c)))
        }
        assertEquals("样本里那笔 ETF 与可转债都进了 A股组", 3, groupOf(mixed, StockMarket.A_SHARE).count)
        assertTrue(groupOf(mixed, StockMarket.A_SHARE).entries.containsAll(listOf(a2, a3)))
    }

    /** 代码空着 / 认不出来（北交所 4、8 开头，中文名字，7 位数）→ 退回记录里选的字段市场 */
    @Test
    fun unparseableOrBlankCodeFallsBackToTheMarketField() {
        val unparseable = listOf("", "腾讯控股", "430047", "830799", "0009988", "00700.HK.SH")
        unparseable.forEach { code ->
            listOf(StockMarket.A_SHARE, StockMarket.HK_SHARE, StockMarket.US_SHARE).forEach { m ->
                val e = a1.copy(code = code, market = m)
                assertEquals("「$code」+ 市场 $m 应退回字段", m, stockMarketOf(e))
                assertEquals(MarketBasis.FROM_FIELD, stockMarketBasisOf(e).second)
            }
        }
        val fallback = groupOf(mixed + a1.copy(code = "", id = "blank"), StockMarket.A_SHARE, s)
        assertEquals("没代码那笔按字段归进 A股", 4, fallback.count)
        assertEquals(1, fallback.fieldFallbackCount)
        assertEquals("样本里那三笔都有能解析的代码，全按代码归类", 0, groupOf(mixed, StockMarket.A_SHARE).fieldFallbackCount)
    }

    /** 分组只列真有持仓的市场，顺序固定 A股 → 港股 → 美股；空持仓什么也不返回 */
    @Test
    fun onlyMarketsWithHoldingsAreListedInAFixedOrder() {
        val groups = stockMarketGroups(mixed, s)
        assertEquals(listOf(StockMarket.A_SHARE, StockMarket.HK_SHARE, StockMarket.US_SHARE),
            groups.map { it.market })
        assertEquals(listOf("A股", "港股", "美股"), groups.map { it.label })
        assertEquals("只有 A股和美股", listOf(StockMarket.A_SHARE, StockMarket.US_SHARE),
            stockMarketGroups(listOf(a1, u1), s).map { it.market })
        assertEquals("单一市场只出一块", 1, stockMarketGroups(listOf(a1, a2), s).size)
        assertTrue("空持仓不占位", stockMarketGroups(emptyList(), s).isEmpty())
        assertTrue(stockSummaryByMarket(emptyList(), s).isEmpty())
    }

    @Test
    fun nativeCurrencyAndLabelsPerMarket() {
        assertEquals(Currency.CNY, StockMarket.A_SHARE.nativeCurrency())
        assertEquals(Currency.HKD, StockMarket.HK_SHARE.nativeCurrency())
        assertEquals(Currency.USD, StockMarket.US_SHARE.nativeCurrency())
        assertEquals("A股", StockMarket.A_SHARE.marketLabel())
        assertEquals("港股", StockMarket.HK_SHARE.marketLabel())
        assertEquals("美股", StockMarket.US_SHARE.marketLabel())
        assertTrue(groupOf(mixed, StockMarket.A_SHARE).nativeBook!!.matchesMarket)
        assertEquals("港股那组原币就是 HKD", Currency.HKD, groupOf(mixed, StockMarket.HK_SHARE).nativeBook!!.currency)
        assertEquals(0, groupOf(mixed, StockMarket.HK_SHARE).mismatchCount)
    }

    // ===== 2) 各市场之和 == 全类目合计 =====

    /** 三个市场混合：各组本金 / 市值 / 盈亏之和必须逐项等于类目总账（同一份 stockSummary） */
    @Test
    fun threeMarketGroupsSumUpToTheCategoryTotal() {
        val groups = stockMarketGroups(mixed, s)
        val total = stockSummary(mixed, s)
        assertEquals(3, groups.size)
        assertEquals(total.count, groups.sumOf { it.count })
        assertEquals(total.costCount, groups.sumOf { it.cny.costCount })
        assertEquals("本金", total.costCny, groups.sumOf { it.cny.costCny }, 1e-6)
        assertEquals(total.pricedCount, groups.sumOf { it.cny.pricedCount })
        assertEquals("市值", total.marketCny, groups.sumOf { it.cny.marketCny }, 1e-6)
        assertEquals(total.valuedCount, groups.sumOf { it.cny.valuedCount })
        assertEquals(total.valuedCostCny, groups.sumOf { it.cny.valuedCostCny }, 1e-6)
        assertEquals(total.valuedMarketCny, groups.sumOf { it.cny.valuedMarketCny }, 1e-6)
        assertEquals(total.unpricedCostCny, groups.sumOf { it.cny.unpricedCostCny }, 1e-6)
        assertEquals("盈亏", total.pnlCny, groups.sumOf { it.cny.pnlCny }, 1e-6)
        // 界面上那一行「N 个市场合计」走的就是这个和，必须与类目总账逐项相等
        val sum = stockMarketSumTotal(groups)
        assertEquals(total.count, sum.count)
        assertEquals(total.costCount, sum.costCount)
        assertEquals(total.costCny, sum.costCny, 1e-6)
        assertEquals(total.marketCny, sum.marketCny, 1e-6)
        assertEquals(total.pnlCny, sum.pnlCny, 1e-6)
        assertEquals(total.pnlPct!!, sum.pnlPct!!, 1e-9)
        assertEquals(total.unpricedCostCny, sum.unpricedCostCny, 1e-6)

        // 每组的实测数字（美元 7.0 / 港元 0.9）
        val a = groupOf(mixed, StockMarket.A_SHARE).cny
        assertEquals(125_000.0, a.costCny, 1e-6)
        assertEquals(193_800.0, a.marketCny, 1e-6)
        assertEquals(68_800.0, a.pnlCny, 1e-6)
        assertEquals(55.04, a.pnlPct!!, 0.01)
        val h = groupOf(mixed, StockMarket.HK_SHARE).cny
        assertEquals(45_000.0, h.costCny, 1e-6)
        assertEquals(72_000.0, h.marketCny, 1e-6)
        assertEquals(60.0, h.pnlPct!!, 1e-6)
        val u = groupOf(mixed, StockMarket.US_SHARE).cny
        assertEquals(56_000.0, u.costCny, 1e-6)
        assertEquals(43_400.0, u.marketCny, 1e-6)
        assertEquals(-22.5, u.pnlPct!!, 1e-6)
        assertEquals(226_000.0, total.costCny, 1e-6)
        assertEquals(309_200.0, total.marketCny, 1e-6)
        // v3.9 删掉了那张分槽图与它的 `stockBarSets`，「图用的账 == 类目总账」这条不变式仍然成立：
        // 上面那 7 行 stockMarketSumTotal(groups) 逐项相等就是它（一个数都没少 assert）。
        // 另钉一条主图新用到的：市场筛选只留一个市场时，合计就是那一组本身（成本线差额那句话的左半边）
        val oneOnly = stockMarketSumTotal(listOf(groupOf(mixed, StockMarket.US_SHARE)))
        assertEquals("筛到美股时本金就是那一组的", groupOf(mixed, StockMarket.US_SHARE).cny.costCny, oneOnly.costCny, 1e-9)
        assertEquals("筛到美股时市值就是那一组的", groupOf(mixed, StockMarket.US_SHARE).cny.marketCny, oneOnly.marketCny, 1e-9)
        assertTrue("单个市场不该再补一个「总计」出来", oneOnly.count == groupOf(mixed, StockMarket.US_SHARE).cny.count)
    }

    /** 各市场四个区间的收益之和 == 全类目 periodTotal（同一个 today，1e-6 容差） */
    @Test
    fun periodGainGroupsSumUpToTheCategoryPeriodTotal() {
        val data = appData()
        val groups = stockMarketGroups(mixed, s)
        GainPeriod.values().forEach { p ->
            val total = periodTotal(mixed, p, data, today)
            val g = groups.map { it.gains(data, today).first { m -> m.period == p }.cny }
            assertEquals("$p 金额", total.amountCny, g.sumOf { it.amountCny }, 1e-6)
            assertEquals("$p 基准", total.baseCny, g.sumOf { it.baseCny }, 1e-6)
            assertEquals("$p 可算笔数", total.counted, g.sumOf { it.counted })
            assertEquals("$p 缺基准笔数", total.missing, g.sumOf { it.missing })
        }
        // 实测四个区间的全类目合计与各组拆分
        assertEquals(16_430.0, periodTotal(mixed, GainPeriod.TODAY, data, today).amountCny, 1e-6)
        assertEquals(13_000.0, periodTotal(mixed, GainPeriod.WEEK, data, today).amountCny, 1e-6)
        assertEquals(17_500.0, periodTotal(mixed, GainPeriod.MONTH, data, today).amountCny, 1e-6)
        assertEquals(45_400.0, periodTotal(mixed, GainPeriod.YEAR, data, today).amountCny, 1e-6)
        val week = groups.map { it.market to it.gains(data, today).first { m -> m.period == GainPeriod.WEEK }.cny }
        assertEquals(8_000.0, week.toMap()[StockMarket.A_SHARE]!!.amountCny, 1e-6)
        assertEquals(3_600.0, week.toMap()[StockMarket.HK_SHARE]!!.amountCny, 1e-6)
        assertEquals(1_400.0, week.toMap()[StockMarket.US_SHARE]!!.amountCny, 1e-6)
        assertEquals(2, week.toMap()[StockMarket.A_SHARE]!!.missing)
        assertEquals(1, week.toMap()[StockMarket.US_SHARE]!!.missing)
        assertEquals(0, week.toMap()[StockMarket.HK_SHARE]!!.missing)
    }

    /** 今日那四个区间在只有一个基准时，缺基准的那些笔既不进金额也不进比例，但要被数出来 */
    @Test
    fun periodRowsReportHowManyEntriesCouldBeComputed() {
        val data = appData()
        val a = groupOf(mixed, StockMarket.A_SHARE).gains(data, today).first { it.period == GainPeriod.WEEK }
        assertEquals(1, a.cny.counted)
        assertEquals(2, a.cny.missing)
        assertEquals("5.63", String.format(java.util.Locale.US, "%.2f", a.cny.pct!!))
        val y = groupOf(mixed, StockMarket.A_SHARE).gains(data, today).first { it.period == GainPeriod.TODAY }
        assertEquals(3, y.cny.counted)
        assertEquals(0, y.cny.missing)
        assertEquals(11_080.0, y.cny.amountCny, 1e-6)
    }

    /** 单一市场时，那一块就等于整份类目总账（一个数字都不许多出来） */
    @Test
    fun singleMarketGroupEqualsTheWholeCategorySummary() {
        val only = listOf(a1, a2)
        val groups = stockMarketGroups(only, s)
        assertEquals(1, groups.size)
        val total = stockSummary(only, s)
        val g = groups.first().cny
        assertEquals(total.count, g.count)
        assertEquals(total.costCny, g.costCny, 0.0)
        assertEquals(total.marketCny, g.marketCny, 0.0)
        assertEquals(total.pnlCny, g.pnlCny, 0.0)
        assertEquals(total.pnlPct!!, g.pnlPct!!, 0.0)
        assertEquals(120_000.0, g.costCny, 1e-6)
        assertEquals(189_000.0, g.marketCny, 1e-6)
    }

    // ===== 3) 原币与人民币两套数字 =====

    /** 原币那份就是「汇率取 1.0」跑同一个 stockSummary：原币 × 汇率 == 折人民币那份 */
    @Test
    fun nativeBooksAreTheSameNumbersInOwnCurrency() {
        val h = groupOf(mixed, StockMarket.HK_SHARE)
        assertEquals(1, h.native.size)
        assertEquals(50_000.0, h.nativeBook!!.summary.costCny, 1e-6)
        assertEquals(80_000.0, h.nativeBook!!.summary.marketCny, 1e-6)
        assertEquals(30_000.0, h.nativeBook!!.summary.pnlCny, 1e-6)
        assertEquals("比例与原币无关：港币那组两种口径同分", 60.0, h.nativeBook!!.summary.pnlPct!!, 1e-6)
        assertEquals(h.cny.pnlPct!!, h.nativeBook!!.summary.pnlPct!!, 1e-6)
        assertEquals(72_000.0, h.nativeBook!!.summary.marketCny * s.hkdToCny, 1e-6)
        assertEquals(h.cny.marketCny, h.nativeBook!!.summary.marketCny * s.hkdToCny, 1e-6)

        val u = groupOf(mixed, StockMarket.US_SHARE)
        assertEquals(8_000.0, u.nativeBook!!.summary.costCny, 1e-6)
        assertEquals(6_200.0, u.nativeBook!!.summary.marketCny, 1e-6)
        assertEquals(-1_800.0, u.nativeBook!!.summary.pnlCny, 1e-6)
        assertEquals(u.cny.pnlPct!!, u.nativeBook!!.summary.pnlPct!!, 1e-6)
        // A股那组本来就用人民币记，原币与人民币完全同一份数
        val a = groupOf(mixed, StockMarket.A_SHARE)
        assertEquals(a.cny.marketCny, a.nativeBook!!.summary.marketCny, 0.0)
        assertEquals(0, a.mismatchCount)
    }

    /** 区间收益也两套：人民币那份和原币那份差一个汇率，百分比一模一样 */
    @Test
    fun nativePeriodGainsMatchTheCnyOnesUpToTheFxRate() {
        val data = appData()
        GainPeriod.values().forEach { p ->
            listOf(StockMarket.HK_SHARE, StockMarket.US_SHARE).forEach { m ->
                val g = groupOf(mixed, m).gains(data, today).first { it.period == p }
                val nt = g.native.first { it.currency == m.nativeCurrency() }.total
                val fx = if (m == StockMarket.HK_SHARE) s.hkdToCny else s.usdToCny
                assertEquals("$m $p 金额", g.cny.amountCny, nt.amountCny * fx, 1e-6)
                assertEquals("$m $p 基准", g.cny.baseCny, nt.baseCny * fx, 1e-6)
                assertEquals("$m $p 可算笔数一致", g.cny.counted, nt.counted)
                assertEquals("$m $p 比例不受汇率影响", g.cny.pct!!, nt.pct!!, 1e-9)
                assertEquals(g.cny.counted, nt.counted)
                assertEquals(g.cny.missing, nt.missing)
            }
        }
        val hkToday = groupOf(mixed, StockMarket.HK_SHARE).gains(data, today)
            .first { it.period == GainPeriod.TODAY }.native.first().total
        assertEquals(4_000.0, hkToday.amountCny, 1e-6)   // (400 − 380) × 200 股，单位 HKD
        assertEquals(76_000.0, hkToday.baseCny, 1e-6)
    }

    /** 汇率填成 0：人民币那份被折算成 0（既有口径），原币那份照旧，且能被 fxBroken 看出来 */
    @Test
    fun zeroFxKeepsNativeNumbersAndFlagsTheBrokenYuanColumn() {
        val broken = s.copy(usdToCny = 0.0)
        val data = appData(settings = broken)
        val groups = stockMarketGroups(mixed, broken)
        val total = stockSummary(mixed, broken)
        assertEquals("美股那组折人民币全成 0", 0.0, groupOf(mixed, StockMarket.US_SHARE, broken).cny.marketCny, 0.0)
        assertEquals("但原币账不受影响", 6_200.0,
            groupOf(mixed, StockMarket.US_SHARE, broken).nativeBook!!.summary.marketCny, 1e-6)
        assertTrue(groups.first { it.market == StockMarket.US_SHARE }.fxBroken(broken))
        assertFalse("只有美元汇率坏了，港股那组不该报兜底", groups.first { it.market == StockMarket.HK_SHARE }.fxBroken(broken))
        val hkdBroken = s.copy(hkdToCny = 0.0)
        val g2 = stockMarketGroups(mixed, hkdBroken)
        assertTrue("换坏港元就轮到港股那组报兜底", g2.first { it.market == StockMarket.HK_SHARE }.fxBroken(hkdBroken))
        assertFalse(g2.first { it.market == StockMarket.US_SHARE }.fxBroken(hkdBroken))
        assertEquals(0.0, g2.first { it.market == StockMarket.HK_SHARE }.cny.marketCny, 0.0)
        assertEquals(43_400.0, g2.first { it.market == StockMarket.US_SHARE }.cny.marketCny, 1e-6)
        assertFalse("汇率为 0 只影响美元 / 港币那些笔，A股那组全是人民币",
            groups.first { it.market == StockMarket.A_SHARE }.fxBroken(broken))
        assertFalse("汇率正常时不报兜底", stockMarketGroups(mixed, s).any { it.fxBroken(s) })
        assertEquals("不变式在汇率为 0 时依然成立", total.marketCny, groups.sumOf { it.cny.marketCny }, 1e-6)
        assertEquals(total.costCny, groups.sumOf { it.cny.costCny }, 1e-6)
        // 原币区间收益也不依赖汇率（1400 元那一份变成 0，原币仍是 200 + 50 = 250 美元）
        val us = groups.first { it.market == StockMarket.US_SHARE }.gains(data, today)
            .first { it.period == GainPeriod.TODAY }
        assertEquals(0.0, us.cny.amountCny, 0.0)
        assertEquals(250.0, us.native.first { it.currency == Currency.USD }.total.amountCny, 1e-6)
    }

    /** 币种与所属市场对不上（美股那笔记成人民币）：按**实际币种**折算，并能被 mismatchCount 数出来 */
    @Test
    fun currencyThatDoesNotMatchTheMarketIsConvertedByItsOwnRate() {
        val wrong = stock("特斯拉", "TSLA", Currency.CNY, 4_000.0, 10.0, 450.0, 430.0, StockMarket.US_SHARE)
        val list = listOf(u1, wrong)
        val g = groupOf(list, StockMarket.US_SHARE)
        assertEquals(2, g.count)
        assertEquals(1, g.mismatchCount)
        assertEquals("两币种各一条", 2, g.native.size)
        assertEquals("惯用的那条排最前", Currency.USD, g.native.first().currency)
        assertTrue(g.native.first().matchesMarket)
        assertFalse(g.native[1].matchesMarket)
        // 人民币那笔不能被硬套 7.0 汇率
        assertEquals("本金按各自币种折", 21_000.0 + 4_000.0, g.cny.costCny, 1e-6)
        assertEquals("市值按各自币种折", 29_400.0 + 4_500.0, g.cny.marketCny, 1e-6)
        assertEquals(33_900.0 - 25_000.0, g.cny.pnlCny, 1e-6)
        // 原币列只加总同币种的那笔
        assertEquals(3_000.0, g.nativeBook!!.summary.costCny, 1e-6)
        assertEquals(4_200.0, g.nativeBook!!.summary.marketCny, 1e-6)
        assertEquals(4_000.0, g.native[1].summary.costCny, 1e-6)
        // 全类目合计仍然等于两组之和
        assertEquals(stockSummary(list, s).marketCny,
            stockMarketGroups(list, s).sumOf { it.cny.marketCny }, 1e-6)
    }

    // ===== 4) v2.8 口径不许回退 =====

    /** 没填成本的持仓：算进市值（本市场与合计都算），但不进盈亏比例的分母 */
    @Test
    fun pricedHoldingWithoutCostJoinsMarketValueButNotTheRatio() {
        val noCost = stock("阿里巴巴", "09988", Currency.HKD, 0.0, 100.0, 150.0, 148.0, StockMarket.HK_SHARE)
        val list = listOf(h1, noCost)
        val g = groupOf(list, StockMarket.HK_SHARE)
        assertEquals(2, g.cny.count)
        assertEquals("两笔都有现价", 2, g.cny.pricedCount)
        assertEquals(2, g.nativeBook!!.summary.pricedCount)
        assertEquals("只有一笔填了成本", 1, g.cny.valuedCount)
        assertEquals(1, g.cny.pricedWithoutCostCount)
        assertEquals(1, g.cny.costCount)
        assertEquals(80_000.0 + 15_000.0, g.nativeBook!!.summary.marketCny, 1e-6)
        assertEquals((80_000.0 + 15_000.0) * 0.9, g.cny.marketCny, 1e-6)
        assertEquals("比例只按有成本那笔", 60.0, g.cny.pnlPct!!, 1e-6)
        assertEquals(60.0, g.nativeBook!!.summary.pnlPct!!, 1e-6)
        assertEquals("分母也只用那一笔的成本", 45_000.0, g.cny.valuedCostCny, 1e-6)
        assertEquals(72_000.0, g.cny.valuedMarketCny, 1e-6)
        // 与类目总账同一结论（v2.8 修的就是这里）
        val total = stockSummary(list, s)
        assertEquals(total.pnlPct!!, g.cny.pnlPct!!, 1e-9)
        assertEquals(total.marketCny, g.cny.marketCny, 1e-6)
    }

    /** 没取到现价的持仓：不进市值，但要按成本落在 unpricedCost 里，并计入合计不变式 */
    @Test
    fun unpricedHoldingCountsAsCostNotAsMarketValue() {
        val noPrice = stock("新股", "601999", Currency.CNY, 30_000.0, 0.0, 0.0, 0.0)
        val list = mixed + noPrice
        val g = groupOf(list, StockMarket.A_SHARE)
        assertEquals(4, g.count)
        assertEquals(3, g.cny.pricedCount)
        assertEquals(1, g.cny.unpricedCount)
        assertEquals(30_000.0, g.cny.unpricedCostCny, 1e-6)
        assertEquals(193_800.0, g.cny.marketCny, 1e-6)
        assertEquals(155_000.0, g.cny.costCny, 1e-6)
        assertEquals(stockSummary(list, s).unpricedCostCny,
            stockMarketGroups(list, s).sumOf { it.cny.unpricedCostCny }, 1e-6)
        assertEquals(stockSummary(list, s).marketCny,
            stockMarketGroups(list, s).sumOf { it.cny.marketCny }, 1e-6)
    }

    /** v3.8 图上「算不了」那句话的依据：hasPnl 的三态（能算 / 一笔都不齐 / 齐的那几笔成本为 0） */
    @Test
    fun hasPnlIsFalseBothWhenNothingIsValuedAndWhenValuedCostIsZero() {
        val both = stockSummary(listOf(a1, a2), s)
        assertTrue("有「成本 + 现价」齐全的笔 → 盈亏能算", both.hasPnl)
        assertEquals(2, both.valuedCount)
        // ① 一笔都不齐：一笔没填成本、一笔没取到现价 → valuedCount == 0
        val none = stockSummary(
            listOf(
                stock("没填成本", "600001", Currency.CNY, 0.0, 1000.0, 12.0, 12.0),
                stock("没现价", "600002", Currency.CNY, 8_000.0, 0.0, 0.0, 0.0)
            ), s
        )
        assertEquals(0, none.valuedCount)
        assertFalse(none.hasPnl)
        assertNull(none.pnlPct)
        // ② 齐的那几笔成本合计为 0（脏数据）：valuedCount > 0 也不能拿 0 做分母
        val zeroCost = StockSummary(
            count = 1, costCount = 1, costCny = 0.0, pricedCount = 1, marketCny = 1_000.0,
            valuedCount = 1, valuedCostCny = 0.0, valuedMarketCny = 1_000.0, unpricedCostCny = 0.0
        )
        assertEquals(1, zeroCost.valuedCount)
        assertFalse("分母是 0 就不能给比例", zeroCost.hasPnl)
        assertNull(zeroCost.pnlPct)
        assertEquals(1_000.0, zeroCost.pnlCny, 1e-9)     // 差额照样报得出，只是不成比例
    }

    /** v3.8 图上「有现价没成本」那句话的依据：那笔进市值线，但不进盈亏柱 */
    @Test
    fun pricedWithoutCostEntryJoinsTheMarketLineButNotThePnl() {
        val full = stock("两样都全", "600003", Currency.CNY, 10_000.0, 1000.0, 12.0, 12.0)
        val free = stock("没填成本", "600001", Currency.CNY, 0.0, 1000.0, 12.0, 12.0)
        val st = stockSummary(listOf(full, free), s)
        assertEquals(2, st.pricedCount)
        assertEquals(1, st.valuedCount)
        assertEquals(1, st.pricedWithoutCostCount)
        assertEquals(24_000.0, st.marketCny, 1e-6)       // 两笔的市值都算进市值线
        assertEquals(10_000.0, st.costCny, 1e-6)         // 只有填了成本那笔进成本线
        assertEquals(2_000.0, st.pnlCny, 1e-6)           // 柱子只按齐的那一笔
        assertEquals(20.0, st.pnlPct!!, 1e-6)
        // 分市场那一份账（图吃的就是这份）逐字相同
        val g = groupOf(listOf(full, free), StockMarket.A_SHARE).cny
        assertEquals(st.marketCny, g.marketCny, 1e-6)
        assertEquals(st.costCny, g.costCny, 1e-6)
        assertEquals(st.pnlCny, g.pnlCny, 1e-6)
        assertEquals(1, g.pricedWithoutCostCount)
    }

    /** v3.8 类目 hero 新加那句「有 N 笔没取到现价」的依据，顺带钉住大字兜底不变式 */
    @Test
    fun unpricedCostIsReportedAndKeepsTheHeroNumberInvariant() {
        val noPrice = stock("没取到现价", "601999", Currency.CNY, 30_000.0, 0.0, 0.0, 0.0)
        val list = listOf(a1, a2, noPrice)
        val st = stockSummary(list, s)
        assertEquals(1, st.unpricedCount)
        assertEquals(30_000.0, st.unpricedCostCny, 1e-6)
        assertEquals(189_000.0, st.marketCny, 1e-6)
        // 类目大字（对外总账那个 Σ valueCny）= 市值 + 没取到现价那几笔按成本兜底，界面必须把这个数写出来
        assertEquals(st.marketCny + st.unpricedCostCny, list.sumOf { it.valueCny(s) }, 1e-6)
        // 各市场之和仍然 == 类目总账：那条兜底规则一个数都没弄丢
        val groups = stockMarketGroups(list, s)
        assertEquals(st.unpricedCostCny, groups.sumOf { it.cny.unpricedCostCny }, 1e-6)
        assertEquals(st.costCny, groups.sumOf { it.cny.costCny }, 1e-6)
        assertEquals(st.count, groups.sumOf { it.count })
    }

    // ===== 5) 入口映射与旧数据 =====

    /** [stockSummaryByMarket] 与 [stockMarketGroups] 必须给同一份数（只有一个实现，不存在两套口径） */
    @Test
    fun summaryByMarketAgreesWithTheGroups() {
        val byMarket = stockSummaryByMarket(mixed, s)
        val groups = stockMarketGroups(mixed, s).associate { it.market to it.cny }
        assertEquals(byMarket.keys, groups.keys)
        byMarket.forEach { (m, st) ->
            assertEquals("$m 市值", groups[m]!!.marketCny, st.marketCny, 0.0)
            assertEquals("$m 本金", groups[m]!!.costCny, st.costCny, 0.0)
            assertEquals("$m 盈亏", groups[m]!!.pnlCny, st.pnlCny, 0.0)
            assertEquals("$m 整份账都一致", groups[m], st)
        }
    }

    /**
     * 旧 JSON（v1.x 那种没有 `code` / `market` 键的文件）读进来照样分组，
     * 而且**每一个数字都和 v3.5 一样**：股票总账没被这次改动碰过。
     */
    @Test
    fun legacyJsonWithoutCodeOrMarketStillGroupsAndKeepsEveryNumber() {
        val legacy = """
{
    "settings": { "currentAge": 35, "usdToCny": 7.1 },
    "entries": [
        { "id": "x1", "categoryId": "stock", "name": "老美股", "market": "US_SHARE",
          "currency": "USD", "amount": 10000.0, "interestMode": "NONE",
          "shares": 100.0, "pricePerShare": 200.0 },
        { "id": "x2", "categoryId": "stock", "name": "老A股", "currency": "CNY",
          "amount": 50000.0, "interestMode": "NONE", "shares": 100.0, "pricePerShare": 480.0 },
        { "id": "x3", "categoryId": "bank", "name": "定期", "amount": 1000.0 }
    ]
}
"""
        val d = Store.decode(legacy)
        assertNotNull(d)
        val stocks = d!!.entries.filter { it.categoryId == Builtins.STOCK }
        assertEquals("旧文件没写 code → 空串", "", stocks[1].code)
        assertEquals("没写 market → 默认 A股", StockMarket.A_SHARE, stocks[1].market)
        val groups = stockMarketGroups(stocks, d.settings)
        assertEquals(listOf(StockMarket.A_SHARE, StockMarket.US_SHARE), groups.map { it.market })
        // v3.5 的类目总账：50,000 + 10,000 × 7.1 = 121,000 本金；48,000 + 20,000 × 7.1 = 190,000 市值
        assertEquals(50_000.0, groups.first { it.market == StockMarket.A_SHARE }.cny.costCny, 1e-6)
        assertEquals(48_000.0, groups.first { it.market == StockMarket.A_SHARE }.cny.marketCny, 1e-6)
        assertEquals(71_000.0, groups.first { it.market == StockMarket.US_SHARE }.cny.costCny, 1e-6)
        assertEquals(142_000.0, groups.first { it.market == StockMarket.US_SHARE }.cny.marketCny, 1e-6)
        val total = stockSummary(stocks, d.settings)
        assertEquals(121_000.0, total.costCny, 1e-6)
        assertEquals(190_000.0, total.marketCny, 1e-6)
        assertEquals(total.marketCny, groups.sumOf { it.cny.marketCny }, 1e-6)
        assertEquals(total.costCny, groups.sumOf { it.cny.costCny }, 1e-6)
        assertEquals("两组之和 == 类目合计，与旧版逐分相同", 190_000.0,
            groups.sumOf { it.cny.marketCny }, 1e-6)
        // 老数据没基准，四个区间收益都是「缺基准」，界面该显示 —，不该编一个数
        val data = appData(entries = stocks, settings = d.settings)
        GainPeriod.values().forEach { p ->
            val t = periodTotal(stocks, p, data, today)
            assertEquals("$p 没有基准也没有昨收", 0, t.counted)
            assertEquals(2, t.missing)
            groups.forEach { assertEquals(0, it.gains(data, today).first { m -> m.period == p }.cny.counted) }
        }
    }

    /** 非股票类目的记录不会自己跑进分组里：分组只吃传进来的那一份列表 */
    @Test
    fun groupingOnlyCoversTheListItIsGiven() {
        val bank = AssetEntry(categoryId = Builtins.BANK, name = "定期", amount = 100_000.0)
        val groups = stockMarketGroups(listOf(a1, bank), s)
        assertEquals(1, groups.size)
        assertEquals(1, groups.first().count)
        assertEquals("现金那笔不在任何市场里", 0.0,
            groups.sumOf { it.cny.costCny } - 100_000.0, 1e-6)
    }

    /** identityFx 只改汇率，别的配置一项都不动（原币账要靠它，但不能顺手改掉别的口径） */
    @Test
    fun identityFxOnlyFlipsTheTwoRates() {
        val raw = Settings(currentAge = 41, annualReturn = 5.0, hideAmounts = true, hkdToCny = 0.33)
        val id = identityFx(raw)
        assertEquals(1.0, id.usdToCny, 0.0)
        assertEquals(1.0, id.hkdToCny, 0.0)
        assertEquals(41, id.currentAge)
        assertEquals(5.0, id.annualReturn, 0.0)
        assertTrue(id.hideAmounts)
        assertEquals("原币账不看 hideAmounts 这类无关配置", raw.city, id.city)
        assertEquals(raw.cityTargets, id.cityTargets)
        assertEquals("没填的字段仍是没填", 0.0, raw.customTarget, 0.0)
        assertEquals(1.0, identityFx(Settings()).hkdToCny, 0.0)
    }

    /** 港股那组没有美元，美元汇率怎么填都不影响它（分组之间不串味） */
    @Test
    fun marketsDoNotLeakIntoEachOtherWhenOnlyOneRateIsWrong() {
        val onlyUsdBroken = s.copy(usdToCny = 0.0)
        val groups = stockMarketGroups(mixed, onlyUsdBroken)
        val hk = groups.first { it.market == StockMarket.HK_SHARE }
        val a = groups.first { it.market == StockMarket.A_SHARE }
        val us = groups.first { it.market == StockMarket.US_SHARE }
        assertEquals(72_000.0, hk.cny.marketCny, 1e-6)
        assertEquals(193_800.0, a.cny.marketCny, 1e-6)
        assertEquals(0.0, us.cny.marketCny, 0.0)
        assertFalse(hk.fxBroken(onlyUsdBroken))
        assertFalse(a.fxBroken(onlyUsdBroken))
        assertTrue(us.fxBroken(onlyUsdBroken))
        assertNotNull(groupOf(mixed, StockMarket.HK_SHARE).nativeBook)
        // 一笔记成人民币的港股：惯用币种那一条不存在 → nativeBook 为 null，但原币账退回实际币种
        val odd = groupOf(listOf(wrongCurrency()), StockMarket.HK_SHARE)
        assertNull("这个市场没有按惯用币种记的笔时 nativeBook 才为 null", odd.nativeBook)
        assertEquals(1, odd.mismatchCount)
        assertEquals("退回实际用的币种，不让原币列空着", Currency.CNY, odd.native.single().currency)
        assertEquals(9_000.0, odd.cny.costCny, 1e-6)
        assertEquals(14_000.0, odd.cny.marketCny, 1e-6)
    }

    /** 一笔记成了人民币的港股：惯用币种那一条不存在，退回实际币种，同时报出对不上 */
    private fun wrongCurrency(): AssetEntry =
        stock("中移动", "00941", Currency.CNY, 9_000.0, 200.0, 70.0, 69.0, StockMarket.HK_SHARE)

    // ===== 6) 市场切换器要展示的顺序 =====

    /** 市场按钮的固定顺序（A股 → 港股 → 美股），并且**空市场也得列出来**，切过去不会变来切去 */
    @Test
    fun marketFilterListsAllThreeMarketsEvenWhenEmpty() {
        assertEquals(listOf(StockMarket.A_SHARE, StockMarket.HK_SHARE, StockMarket.US_SHARE), marketFilterOrder())
        assertEquals(listOf("A股", "港股", "美股"), marketFilterOrder().map { it.marketLabel() })
        // 一个市场都没持仓时，按钮仍然是三个，只是没有一块账要渲染
        assertTrue(stockMarketGroups(emptyList(), s).isEmpty())
        assertTrue(stockMarketGroups(listOf(a1), s).size < marketFilterOrder().size)
        // 有持仓的市场必须都在按钮里，否则切不到那一块
        stockMarketGroups(mixed, s).forEach { assertTrue(marketFilterOrder().contains(it.market)) }
        // 非股票条目不会挤出一个新市场
        val bank = AssetEntry(categoryId = Builtins.BANK, name = "定期", amount = 1.0)
        assertEquals(1, stockMarketGroups(listOf(a1, bank), s).size)
        assertEquals(3, marketFilterOrder().size)
    }

    /** 被筛掉的那些市场里，持仓笔数与市值仍然进得了类目合计（只有展示范围变了） */
    @Test
    fun hiddenMarketsStillCountIntoTheCategoryTotal() {
        val shown = stockMarketGroups(mixed, s).filter { it.market != StockMarket.HK_SHARE }
        val hidden = stockMarketGroups(mixed, s).filter { it.market == StockMarket.HK_SHARE }
        val total = stockSummary(mixed, s)
        assertEquals("藏起来那块确实有内容", 1, hidden.sumOf { it.count })
        assertEquals(72_000.0, hidden.sumOf { it.cny.marketCny }, 1e-6)
        assertEquals("看得见 + 藏起来 == 类目合计", total.marketCny,
            shown.sumOf { it.cny.marketCny } + hidden.sumOf { it.cny.marketCny }, 1e-6)
        assertEquals(total.costCny,
            shown.sumOf { it.cny.costCny } + hidden.sumOf { it.cny.costCny }, 1e-6)
        assertEquals(total.count, shown.sumOf { it.count } + hidden.sumOf { it.count })
    }
}
