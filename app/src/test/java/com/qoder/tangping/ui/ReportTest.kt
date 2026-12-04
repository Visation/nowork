package com.qoder.tangping.ui

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.PriceBaseline
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.domain.GainPeriod
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.periodTotal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** v2.7 分享报表的内容：隐藏模式下只剩百分比，正常模式下金额齐全 */
class ReportTest {

    private val today = LocalDate.of(2026, 11, 17)

    private val data = AppData(
        settings = Settings(
            currentAge = 35, lieFlatAge = 45, planUntilAge = 80, city = "成都",
            householdSize = 3, perCapitaMonthlyCost = 3000.0, emergencyMonths = 6,
            annualReturn = 3.0, inflation = 2.5
        ),
        entries = listOf(
            AssetEntry(categoryId = Builtins.BANK, name = "四大行定期", amount = 3_000_000.0, monthlyAdd = 8_000.0),
            AssetEntry(
                categoryId = Builtins.STOCK, name = "茅台", code = "600519", amount = 100_000.0,
                shares = 100.0, pricePerShare = 1500.0, prevClose = 1400.0,
                priceTime = "2026-11-17 15:00"
            )
        ),
        baselines = listOf(PriceBaseline(key = "sh600519", weekBase = 1450.0, monthBase = 1450.0, yearBase = 1450.0,
            weekKey = "2026-11-16", monthKey = "2026-11", yearKey = "2026"))
    )

    @After
    fun reset() {
        Privacy.hideAmounts = false
    }

    private fun spec() = buildReport(data, computePlan(data), today, "2026-11-17 09:30")

    private fun allText(r: ReportSpec): String =
        (listOf(r.headlineValue, r.progressText, r.verdict, r.footer) +
                r.sections.flatMap { s -> listOf(s.title) + s.rows.flatMap { listOf(it.label, it.value, it.note ?: "") } })
            .joinToString("\n")

    @Test
    fun reportHasTheFiveSectionsInOrder() {
        val r = spec()
        assertEquals(
            listOf("躺平进度", "关键结论", "攒钱策略", "资产分布", "收益 · 实时计算"),
            r.sections.map { it.title }
        )
        assertEquals("我要躺平", r.appName)
        assertEquals("2026-11-17 09:30", r.stamp)
        assertEquals("总资产", r.headlineLabel)
        assertFalse(r.masked)
        assertTrue(r.headlineValue.endsWith("万"))
        assertTrue(r.progress in 0f..1f)
    }

    @Test
    fun normalReportCarriesRealAmounts() {
        val text = allText(spec())
        assertTrue(text.contains("300.000万"))          // 银行定期
        assertTrue(text.contains("500.000万"))          // 成都目标线
        assertTrue(text.contains("%"))
    }

    @Test
    fun maskedReportKeepsPercentagesAndDropsEveryAmount() {
        Privacy.hideAmounts = true
        val r = spec()
        assertTrue(r.masked)
        assertEquals(Privacy.MASK, r.headlineValue)
        val text = allText(r)
        assertFalse("隐藏后不该出现「万」金额", text.contains("万"))
        assertFalse("隐藏后不该出现「元」金额", text.contains("元"))
        assertFalse(text.contains("300"))
        assertTrue("完成度百分比要留着", r.progressText.endsWith("%"))
        assertTrue(text.contains("%"))
        assertTrue(r.footer.contains("金额已隐藏"))
        // 非金额的结论文字照旧
        assertTrue(text.contains("45 岁"))
        assertTrue(r.sections.first().rows.any { it.label == "完成度" && it.value.endsWith("%") })
    }

    @Test
    fun gainRowsUseThePeriodNamesAndKeepSignedPercent() {
        val rows = spec().sections.last().rows
        assertEquals(GainPeriod.values().map { it.label + "收益" }, rows.map { it.label })
        // 银行 300 万 + 股票 15 万一起算，所以百分比是合计口径（不是单只股票的 +7.1%）
        val total = periodTotal(data.entries, GainPeriod.TODAY, data, today)
        assertEquals(signedPct(total.pct!!), rows.first().note)
        assertTrue(rows.first().value.startsWith("+"))
        // 只有股票时就是 1500 相对昨收 1400 → +7.1%
        val stockOnly = data.copy(entries = data.entries.filter { it.categoryId == Builtins.STOCK })
        val stockRows = buildReport(stockOnly, computePlan(stockOnly), today, "x").sections.last().rows
        assertEquals("+7.143%", stockRows.first().note)
        Privacy.hideAmounts = true
        val masked = spec().sections.last().rows
        assertEquals(signedPct(total.pct!!), masked.first().note)
        assertEquals("+" + Privacy.MASK, masked.first().value)
    }

    @Test
    fun emptyPortfolioStillProducesAUsableReport() {
        val bare = AppData(settings = data.settings)
        val r = buildReport(bare, computePlan(bare), today, "2026-11-17 09:30")
        assertEquals(listOf("躺平进度", "关键结论", "攒钱策略"), r.sections.map { it.title })
        assertEquals("0.000元", r.headlineValue)
        assertTrue(r.verdict.isNotEmpty())
    }

    /**
     * v2.9 修复三：没设目标线时 target / progress / gapToTarget 三个都是 0，
     * 老报表会一本正经地写「躺平目标 0元 · 完成度 0% · 还差 0元」，读起来像一分都没攒。
     */
    @Test
    fun reportWithoutATargetLineDoesNotFakeZeroProgress() {
        val noTarget = data.copy(
            settings = data.settings.copy(city = "县城", customTarget = 0.0,
                cityTargets = data.settings.cityTargets.filterNot { it.name == "县城" })
        )
        val plan = computePlan(noTarget)
        assertEquals("前提：这条线确实不存在", 0.0, plan.target, 0.0)
        assertFalse(plan.targetSet)

        val r = buildReport(noTarget, plan, today, "2026-11-17 09:30")
        assertFalse(r.targetSet)
        assertEquals("未设目标线", r.progressText)
        val rows = r.sections.first().rows
        assertEquals(listOf("躺平目标", "完成度", "判断依据"), rows.map { it.label })
        assertEquals("未设置", rows[0].value)
        assertTrue("不该再出现 0%：${rows[1].value}", rows[1].value.contains("未设"))
        assertFalse("完成度一行不能带百分号", rows[1].value.contains("%"))
        assertTrue(rows.all { !it.value.contains("0%") })

        // 设了目标线的正常情况一个字都不能变
        val normal = spec()
        assertTrue(normal.targetSet)
        assertTrue(normal.progressText.endsWith("%"))
        assertEquals(listOf("躺平目标", "完成度", "还差"), normal.sections.first().rows.map { it.label })
    }

    /** v2.9 修复四：现价不是今天的，报表那一行不能继续叫「今日收益」 */
    @Test
    fun reportRelabelsTodayGainWhenTheQuoteIsStale() {
        val staleRows = buildReport(
            data.copy(entries = data.entries.map {
                if (it.categoryId == Builtins.STOCK) it.copy(priceTime = "2026-11-13 15:00") else it
            }),
            computePlan(data), today, "x"
        ).sections.last().rows
        assertEquals("上次行情（11-13）收益", staleRows.first().label)
        assertEquals("本周收益", staleRows[1].label)

        // 取价时间没记下来，同样不能冒充今天
        val blank = buildReport(
            data.copy(entries = data.entries.map { it.copy(priceTime = "") }),
            computePlan(data), today, "x"
        ).sections.last().rows
        assertEquals("上次行情（未记时间）收益", blank.first().label)

        // 全是储蓄 / 理财（利息计提口径）时不受影响
        val noStock = data.copy(entries = data.entries.filterNot { it.categoryId == Builtins.STOCK })
        assertEquals("今日收益",
            buildReport(noStock, computePlan(noStock), today, "x").sections.last().rows.first().label)
    }

    /**
     * v3.0 新增的「额外收支」分区：常态收付只以**摊到每月的运行率**出现一次，
     * 一次性单独一行并写明发生在几岁 —— 它绝不能被混进月均（那正是把 30 万当成 30 万/月的老错法）。
     */
    @Test
    fun cashflowSectionShowsRunRateOnceAndEachOneOffSeparately() {
        val flows = listOf(
            CashFlowItem(id = "r", name = "房租", monthlyAmount = 2000.0, isIncome = true),
            CashFlowItem(id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 55),
            CashFlowItem(id = "q", name = "赡养", monthlyAmount = 5000.0, isIncome = false,
                cycle = FlowCycle.QUARTERLY),
            CashFlowItem(id = "o", name = "换车", monthlyAmount = 300_000.0, isIncome = false,
                cycle = FlowCycle.ONCE, onceAge = 55)
        )
        val withFlows = data.copy(cashFlows = flows)
        val r = buildReport(withFlows, computePlan(withFlows), today, "2026-11-17 09:30")
        assertEquals(
            listOf("躺平进度", "关键结论", "攒钱策略", "额外收支", "资产分布", "收益 · 实时计算"),
            r.sections.map { it.title }
        )
        val rows = r.sections.first { it.title == "额外收支" }.rows
        // 每月 2000 进 − 每月 3000 出 − 每季度 5000（= 1666.67/月）；30 万那笔一次性的不在里面
        val net = 2000.0 - 3000.0 - 5000.0 * 4 / 12.0
        assertEquals("摊到每月的净现金流", rows[0].label)
        assertEquals("−" + wan(-net), rows[0].value)
        assertTrue("进账那一栏：${rows[0].note}", (rows[0].note ?: "").contains("进 " + wan(2000.0)))
        assertTrue("出账按运行率：${rows[0].note}", (rows[0].note ?: "").contains("出 " + wan(3000.0 + 5000.0 * 4 / 12.0)))
        assertEquals("一次性 · 换车（55 岁）", rows[1].label)
        assertEquals("−30.000万", rows[1].value)
        assertEquals("一次性", rows[1].note)
        assertEquals("只有两行：净现金流 + 那一笔一次性", 2, rows.size)

        // 一笔都没填 → 不留空分区（老数据的报表形状不变）
        assertEquals(listOf("躺平进度", "关键结论", "攒钱策略", "资产分布", "收益 · 实时计算"),
            spec().sections.map { it.title })
        // 没填年龄的一次性：既不进净现金流，也不该冒出一行
        val bare = data.copy(cashFlows = listOf(flows[3].copy(onceAge = 0)))
        assertEquals(listOf("躺平进度", "关键结论", "攒钱策略", "资产分布", "收益 · 实时计算"),
            buildReport(bare, computePlan(bare), today, "x").sections.map { it.title })

        // 隐藏金额时这一分区只剩标签与说明，数字一律掩码
        Privacy.hideAmounts = true
        val masked = buildReport(withFlows, computePlan(withFlows), today, "x")
            .sections.first { it.title == "额外收支" }.rows
        assertEquals(Privacy.MASK, masked[0].value.trimStart('+', '−'))
        assertEquals(Privacy.MASK, masked[1].value.trimStart('+', '−'))
        Privacy.hideAmounts = false
    }

    /**
     * v3.3：报表「摊到每月的净现金流」只数**本月真在走账**的那些笔 ——
     * 半年后才开始的房贷、已经还完的车贷不能被算进这个月的净进出；
     * 达标时间那一条要注明月窗口折算，页脚跟着版本号走。
     */
    @Test
    fun cashflowNetCountsOnlyItemsLiveThisMonth() {
        val flows = listOf(
            CashFlowItem(id = "later", name = "二套房贷", monthlyAmount = 5000.0, isIncome = false,
                startAfterMonths = 6),
            CashFlowItem(id = "done", name = "车贷", monthlyAmount = 2000.0, isIncome = false,
                durationMonths = 3, startAfterMonths = 6),
            CashFlowItem(id = "fit", name = "装修分期", monthlyAmount = 3000.0, isIncome = false,
                durationMonths = 3),
            CashFlowItem(id = "rent", name = "房租", monthlyAmount = 2000.0, isIncome = true),
            CashFlowItem(id = "car", name = "买车", monthlyAmount = 300_000.0, isIncome = false,
                cycle = FlowCycle.ONCE, onceAge = 38)
        )
        val d = data.copy(cashFlows = flows)
        val r = buildReport(d, computePlan(d), today, "2026-11-17 09:30")
        val rows = r.sections.first { it.title == "额外收支" }.rows
        // 本月只有装修分期 3000 出 + 房租 2000 进在走账 → −1000 元
        assertEquals("摊到每月的净现金流", rows[0].label)
        assertEquals("−" + wan(1000.0), rows[0].value)
        assertTrue("进账只含房租：${rows[0].note}", (rows[0].note ?: "").contains("进 " + wan(2000.0)))
        assertTrue("出账只含装修分期：${rows[0].note}", (rows[0].note ?: "").contains("出 " + wan(3000.0)))
        assertTrue("说明要点明白只算本月：${rows[0].note}",
            (rows[0].note ?: "").contains("只算本月真在发生的那些笔"))
        // 一次性仍单独成行，没被摊进月均
        assertEquals("一次性 · 买车（38 岁）", rows[1].label)

        val target = r.sections.flatMap { it.rows }.first { it.label == "按现有节奏达标" }
        assertTrue("达标那条要注明按月折算：${target.note}", (target.note ?: "").contains("按月起止折算"))
        assertTrue("页脚版本号跟着 v4.0 走：${r.footer}", r.footer.contains("v4.0"))
    }

    /**
     * v3.5：报表现金页脚要说清利息是按什么天数计提的。
     * 这句话里没有金额，所以「隐藏金额」模式下也必须原样留着。
     */
    @Test
    fun footerExplainsTheAccrualBasisAndSurvivesMasking() {
        assertTrue("没填存入日期时提示可以填：${spec().footer}",
            spec().footer.contains("按区间已过天数计提"))
        val dated = data.copy(entries = data.entries.map {
            if (it.categoryId == Builtins.BANK) it.copy(startDate = "2026-11-16") else it
        })
        val f = buildReport(dated, computePlan(dated), today, "2026-11-17 09:30").footer
        assertTrue("填了就要写明真实持有天数：$f", f.contains("按真实持有天数计提") && f.contains("1 笔"))
        // 股票那条自己不算利息，不能被数进「已填存入日期」的笔数里
        val stockOnly = data.copy(entries = data.entries.filter { it.categoryId == Builtins.STOCK })
        assertTrue("只有股票时不提存入日期：${buildReport(stockOnly, computePlan(stockOnly), today, "x").footer}",
            buildReport(stockOnly, computePlan(stockOnly), today, "x").footer.contains("按区间已过天数计提"))
        Privacy.hideAmounts = true
        val masked = buildReport(dated, computePlan(dated), today, "x").footer
        assertTrue("掩码模式也留着口径说明", masked.contains("按真实持有天数计提"))
        assertFalse("说明里不能夹金额", masked.contains("万") || masked.contains("元"))
    }

    // ===== v3.6：股票按 A股 / 港股 / 美股分账进报表 =====

    /** 三市场混合的一份数据（美元 7.0 / 港元 0.9），基准与类目页用例同一套数 */
    private val multiMarket = AppData(
        settings = data.settings.copy(usdToCny = 7.0, hkdToCny = 0.9),
        entries = listOf(
            AssetEntry(categoryId = Builtins.STOCK, name = "贵州茅台", code = "600519", amount = 100_000.0,
                shares = 100.0, pricePerShare = 1500.0, prevClose = 1400.0, priceTime = "2026-11-17 15:00"),
            AssetEntry(categoryId = Builtins.STOCK, name = "腾讯控股", code = "00700", currency = Currency.HKD,
                market = StockMarket.HK_SHARE, amount = 50_000.0, shares = 200.0, pricePerShare = 400.0,
                prevClose = 380.0, priceTime = "2026-11-17 16:00"),
            AssetEntry(categoryId = Builtins.STOCK, name = "苹果", code = "AAPL", currency = Currency.USD,
                market = StockMarket.US_SHARE, amount = 3_000.0, shares = 20.0, pricePerShare = 210.0,
                prevClose = 200.0, priceTime = "2026-11-17 09:30")
        ),
        baselines = listOf(
            PriceBaseline("sh600519", 1420.0, "2026-11-16", 1400.0, "2026-11", 1310.0, "2026"),
            PriceBaseline("hk00700", 380.0, "2026-11-16", 370.0, "2026-11", 300.0, "2026"),
            PriceBaseline("usAAPL", 200.0, "2026-11-16", 195.0, "2026-11", 150.0, "2026")
        )
    )

    private fun allocationRows(d: AppData) =
        buildReport(d, computePlan(d), today, "2026-11-17 09:30").sections.first { it.title == "资产分布" }.rows

    /** 分市场两行一个市场，接在「资产分布」的类目行后面；分区数量与标题一个都没改 */
    @Test
    fun reportAddsPerMarketStockRowsToTheAllocationSection() {
        val r = buildReport(multiMarket, computePlan(multiMarket), today, "2026-11-17 09:30")
        assertEquals("不能为了分市场新增分区",
            listOf("躺平进度", "关键结论", "攒钱策略", "资产分布", "收益 · 实时计算"), r.sections.map { it.title })
        val rows = allocationRows(multiMarket)
        assertEquals("一行类目 + 三个市场各两行", 1 + 6, rows.size)
        assertEquals("股票投资 25.140万", rows[0].label + " " + rows[0].value)

        val a = rows.first { it.label == "A股盈亏（1 笔）" }
        assertEquals("+5.000万", a.value)
        assertEquals("比例 +50.000% · 市值 15.000万", a.note)
        val h = rows.first { it.label == "港股盈亏（1 笔）" }
        assertEquals("+2.700万", h.value)
        assertEquals("比例 +60.000% · 市值 7.200万 · 原币 HK\$80,000.000", h.note)
        assertEquals("比例 +40.000% · 市值 2.940万 · 原币 \$4,200.000",
            rows.first { it.label == "美股盈亏（1 笔）" }.note)

        // 区间收益那行：四个区间各给百分比，金额在 value 上（今日）
        assertEquals("+1.000万", rows.first { it.label == "A股区间收益" }.value)
        assertEquals("今日 +7.143% · 本周 +5.634% · 本月 +7.143% · 本年 +14.504%",
            rows.first { it.label == "A股区间收益" }.note)
        assertEquals("今日 +5.263% · 本周 +5.263% · 本月 +8.108% · 本年 +33.333%",
            rows.first { it.label == "港股区间收益" }.note)
        assertEquals("今日 +5.000% · 本周 +5.000% · 本月 +7.692% · 本年 +40.000%",
            rows.first { it.label == "美股区间收益" }.note)
    }

    /** 隐藏金额时：比例与百分比留着，一个「万」「元」都不许出现（沿用 v2.7 那条口径） */
    @Test
    fun perMarketReportRowsSurviveMasking() {
        Privacy.hideAmounts = true
        val rows = allocationRows(multiMarket)
        val text = rows.flatMap { listOf(it.label, it.value, it.note ?: "") }.joinToString("\n")
        assertFalse("掩码后不该有「万」：$text", text.contains("万"))
        assertFalse("掩码后不该有「元」：$text", text.contains("元"))
        assertEquals("••••", rows.first { it.label == "A股盈亏（1 笔）" }.value.replace("+", ""))
        assertTrue("比例要留着：$text", text.contains("+50.000%") && text.contains("+60.000%") && text.contains("+40.000%"))
        assertTrue("区间百分比要留着", text.contains("本年 +33.333%") && text.contains("今日 +7.143%"))
        assertTrue("原币那一份也得是掩码，只留币种符号", text.contains("原币 HK\$••••"))
        assertFalse("币种单位不能写成带「元」的词", text.contains("美元") || text.contains("港元"))
    }

    /** 只列真有持仓的市场；类目下一笔股票都没有时一行都不加（也不会多出一个空分区） */
    @Test
    fun perMarketReportRowsSkipMarketsWithoutHoldings() {
        val onlyA = allocationRows(data)
        assertEquals("一份数据只加两行", 2 + 2, onlyA.size)
        assertTrue(onlyA.any { it.label == "A股盈亏（1 笔）" })
        assertFalse("没有港股持仓就不许出现港股", onlyA.any { it.label.startsWith("港股") })
        assertFalse(onlyA.any { it.label.startsWith("美股") })

        val noStock = data.copy(entries = data.entries.filterNot { it.categoryId == Builtins.STOCK })
        val rows = allocationRows(noStock)
        assertTrue("一行类目，没有分市场行", rows.none { it.label.contains("盈亏") || it.label.contains("区间收益") })

        val two = data.copy(entries = data.entries.filter { it.categoryId == Builtins.STOCK } +
                AssetEntry(categoryId = Builtins.BANK, name = "定期", amount = 1_000.0))
        assertEquals("非股票类目不进分市场行", 2, stockMarketReportRows(two, today).size)
    }
}
