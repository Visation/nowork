package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FundSource
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import com.qoder.tangping.ui.Privacy
import com.qoder.tangping.ui.amountNum
import com.qoder.tangping.ui.numText
import com.qoder.tangping.ui.signedPct
import com.qoder.tangping.ui.wan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v3.4：股票清仓支持自定义清仓价格。
 *
 * 全部判据都在纯函数层（Funding.kt），弹窗只负责显示，所以这些用例不需要 Robolectric / 模拟器。
 * 锁死四件事：
 * ① 默认价（快照现价）与 v3.3 及以前的老函数逐字等价；
 * ② 三种币种的换汇链路守恒，不能重犯 v2.9 那个「把人民币数直接加进美元活期」的错；
 * ③ 非法单价 / 股数一律拒绝，而且**绝不回退成按买入成本清仓**；
 * ④ 偏离提示的判边（正好 ±20% 不算超，多一丝才提示）。
 */
class LiquidationPriceTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun stock(
        amount: Double = 100_000.0,
        price: Double = 120.0,
        shares: Double = 1000.0,
        currency: Currency = Currency.CNY
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = "贵州茅台", amount = amount,
        shares = shares, pricePerShare = price, currency = currency
    )

    private fun fund(amount: Double = 50_000.0, currency: Currency = Currency.CNY) =
        AssetEntry(
            categoryId = Builtins.ALIPAY, name = "余额宝", amount = amount,
            annualRate = 2.0, currency = currency
        )

    private fun cash(amount: Double, currency: Currency = Currency.CNY) = AssetEntry(
        categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = amount,
        currency = currency, interestMode = InterestMode.NONE
    )

    private fun total(d: AppData) = d.entries.sumOf { it.valueCny(s) }

    /** 把这条持仓的现价改成 p —— 等价于「用户就按 p 成交」的老口径，用它对照新函数 */
    private fun AppData.withSnapshotPrice(id: String, p: Double) =
        copy(entries = entries.map { if (it.id == id) it.copy(pricePerShare = p) else it })

    // ===== ① 回款与盈亏 =====

    @Test
    fun customPriceDrivesProceedsAndRealisedPnl() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 1000.0)
        val d = AppData(entries = listOf(e))

        assertEquals("1000 股 × 110", 110_000.0, e.liquidationCnyAt(110.0, s), 0.5)
        assertEquals("赚到 1 万", 10_000.0, e.liquidationPnlCnyAt(110.0, s), 0.5)
        assertEquals(10.0, e.liquidationPnlPctAt(110.0, s)!!, 1e-9)

        assertEquals("1000 股 × 90", 90_000.0, e.liquidationCnyAt(90.0, s), 0.5)
        assertEquals("亏掉 1 万", -10_000.0, e.liquidationPnlCnyAt(90.0, s), 0.5)
        assertEquals(-10.0, e.liquidationPnlPctAt(90.0, s)!!, 1e-9)

        val (next, liq) = d.withLiquidationAt(e.id, 110.0, s)!!
        assertEquals(110_000.0, liq.proceedsCny, 0.5)
        assertEquals(100_000.0, liq.costCny, 0.5)
        assertEquals(10_000.0, liq.pnlCny, 0.5)
        assertEquals("结果要带上这次实际用的单价", 110.0, liq.priceUsed!!, 0.0)
        assertEquals("回款全额进 0 利息活期", 110_000.0, next.cashBalanceCny(s), 0.5)
        assertNull("持仓已删除", next.entries.firstOrNull { it.id == e.id })
        assertEquals("只剩活期这一条", 1, next.entries.size)
    }

    /** 没填买入成本的持仓：回款照算，盈亏比例没分母 → null（界面显示「—」，不能编一个数） */
    @Test
    fun pnlPctNeedsACostDenominator() {
        val noCost = stock(amount = 0.0, price = 120.0, shares = 1000.0)
        assertEquals("成本 0 也照样算得出回款", 110_000.0, noCost.liquidationCnyAt(110.0, s), 0.5)
        assertEquals("没成本就没百分比", null, noCost.liquidationPnlPctAt(110.0, s))
        assertEquals("盈亏金额按 0 成本算就是回款本身", 110_000.0, noCost.liquidationPnlCnyAt(110.0, s), 0.5)
        assertNull("没填成本不影响能不能清", noCost.liquidationPriceProblem(110.0, s))
    }

    // ===== ② 默认价 = 现价，与老函数逐字等价 =====

    @Test
    fun defaultPriceIsExactlyTheOldFunction() {
        val cases = listOf(
            stock(),
            stock(amount = 0.0),
            stock(price = 0.0),
            stock(shares = 0.0),
            stock(shares = 0.0, price = 0.0),
            stock(price = -3.0),
            stock(currency = Currency.USD),
            stock(currency = Currency.HKD),
            fund(),
            fund(amount = 0.0),
            cash(1000.0)
        )
        cases.forEach { e ->
            assertEquals(
                "${e.name} ${e.currency} 现价 ${e.pricePerShare}：新函数按现价必须等于老函数",
                e.liquidationCny(s), e.liquidationCnyAt(e.pricePerShare, s), 0.0
            )

            val old = AppData(entries = listOf(cash(5_000.0), e)).withLiquidation(e.id, s)
            val new = AppData(entries = listOf(cash(5_000.0), e)).withLiquidationAt(e.id, e.pricePerShare, s)
            assertEquals("两条路要么都清不了、要么都能清", old == null, new == null)
            if (old != null && new != null) {
                assertEquals(old.second.proceedsCny, new.second.proceedsCny, 0.0)
                assertEquals(old.second.costCny, new.second.costCny, 0.0)
                assertEquals(old.second.pnlCny, new.second.pnlCny, 0.0)
                assertEquals(
                    "落账后的活期余额也得一样",
                    old.first.cashBalanceCny(s), new.first.cashBalanceCny(s), 0.0
                )
                assertEquals("条目数也得一样", old.first.entries.size, new.first.entries.size)
            }
        }
    }

    /** 按成交价清仓 ≡ 先把现价改成成交价、再按默认价清仓（两条路彻底同源，不留两套算法） */
    @Test
    fun liquidatingAtPriceEqualsRepricingThenUsingOldPath() {
        val triples = listOf(
            stock(amount = 15_000.0, price = 200.0, shares = 100.0, currency = Currency.USD) to 210.0,
            stock(amount = 25_000.0, price = 30.0, shares = 1000.0, currency = Currency.HKD) to 24.0,
            stock(amount = 10_000.0, price = 12.0, shares = 1000.0) to 15.0,
            // 比现价低的一档（割肉）也要对上
            stock(amount = 10_000.0, price = 12.0, shares = 1000.0) to 9.5
        )
        triples.forEach { (e, p) ->
            val d = AppData(entries = listOf(cash(30_000.0, e.currency), e))
            val viaNew = d.withLiquidationAt(e.id, p, s)!!
            val viaOld = d.withSnapshotPrice(e.id, p).withLiquidation(e.id, s)!!
            assertEquals("回款人民币", viaOld.second.proceedsCny, viaNew.second.proceedsCny, 0.0)
            assertEquals("盈亏", viaOld.second.pnlCny, viaNew.second.pnlCny, 0.0)
            assertEquals("活期原币余额", viaOld.first.cashAccount()!!.amount, viaNew.first.cashAccount()!!.amount, 0.0)
            assertEquals("折人民币的活期余额", viaOld.first.cashBalanceCny(s), viaNew.first.cashBalanceCny(s), 0.0)
            assertEquals("总资产", total(viaOld.first), total(viaNew.first), 0.0)
        }
    }

    // ===== ③ 三种币种换汇守恒 =====

    @Test
    fun customPriceConservesRenminbiAcrossCurrencies() {
        val fx = mapOf(Currency.CNY to 1.0, Currency.USD to 7.0, Currency.HKD to 0.9)
        val cases = listOf(
            // 币种, 活期原币余额, 股数, 快照现价, 成交价, 买入总成本（原币）
            Triple(Currency.CNY, 30_000.0, listOf(Triple(1000.0, 12.0, 15.0))),
            Triple(Currency.USD, 1_000.0, listOf(Triple(100.0, 200.0, 210.0))),
            Triple(Currency.HKD, 2_000.0, listOf(Triple(1000.0, 30.0, 24.0)))
        )
        cases.forEach { (cur, cashOwn, rows) ->
            val rate = fx[cur]!!
            rows.forEach { (shares, snapshot, deal) ->
                val e = stock(amount = shares * snapshot * 0.8, price = snapshot, shares = shares, currency = cur)
                val d = AppData(entries = listOf(cash(cashOwn, cur), e))
                val cashBefore = d.cashBalanceCny(s)
                val totalBefore = total(d)
                val proceedsOwn = shares * deal
                val proceedsCny = proceedsOwn * rate
                val marketCny = shares * snapshot * rate

                val (next, liq) = d.withLiquidationAt(e.id, deal, s)!!
                assertEquals("$cur 回款 = 股数 × 单价 × 汇率", proceedsCny, liq.proceedsCny, 1e-6)
                assertEquals(
                    "$cur 活期入账要换成这条账户自己的币种（v2.9 那条口径）",
                    cashOwn + proceedsCny / rate, next.cashAccount()!!.amount, 1e-6
                )
                assertEquals(
                    "$cur 人民币余额只该多出这笔回款",
                    cashBefore + proceedsCny, next.cashBalanceCny(s), 1e-6
                )
                assertEquals(
                    "$cur 总资产的变化 = 成交价与快照价的差（不会凭空放大）",
                    totalBefore + (proceedsCny - marketCny), total(next), 1e-6
                )
                assertTrue("$cur 落账后金额必须有限", next.entries.all { it.amount.isFinite() })
                assertEquals("$cur 币种不能被搬钱搬掉", cur, next.cashAccount()!!.currency)
            }
        }
    }

    /** 一笔外币持仓按自定义价清掉，再拿回活期去买回同一笔：全程人民币总额只能差在成交价与成本之间 */
    @Test
    fun foreignRoundTripThroughCashStaysInRenminbi() {
        val us = stock(amount = 1_200.0, price = 12.0, shares = 100.0, currency = Currency.USD)
        val d = AppData(entries = listOf(cash(10_000.0, Currency.USD), us))
        assertEquals("7 万 + 8400", 78_400.0, total(d), 0.5)

        val (next, liq) = d.withLiquidationAt(us.id, 15.0, s)!!
        assertEquals("100 股 × 15 美元 × 7 = 10500 元", 10_500.0, liq.proceedsCny, 0.5)
        assertEquals("入账按原币：10000 + 1500 美元", 10_000.0 + 1_500.0, next.cashAccount()!!.amount, 0.001)
        assertEquals("折人民币 70000 + 10500", 80_500.0, next.cashBalanceCny(s), 0.5)
        assertEquals("总资产就是活期余额", next.cashBalanceCny(s), total(next), 0.5)
    }

    /**
     * 汇率填 0（配置页允许）时，外币持仓按自定义价也必须被拒绝 —— 折不出人民币就是不能清，
     * 绝不能把人民币数字塞进美元活期（v2.9 那个「29.4 万变 163.8 万」的现场）。
     */
    @Test
    fun zeroFxRejectsForeignCustomPriceInsteadOfCorruptingCash() {
        val z = Settings(usdToCny = 0.0, hkdToCny = 0.0)
        val us = stock(amount = 2_000.0, price = 32.0, shares = 100.0, currency = Currency.USD)
        val d = AppData(entries = listOf(cash(1_000.0, Currency.USD), us))
        assertEquals(0.0, us.liquidationCnyAt(35.0, z), 0.0)
        assertNull(d.withLiquidationAt(us.id, 35.0, z))
        assertNotNull("非法单价要给中文原因", us.liquidationPriceProblem(35.0, z))
        assertEquals("没成交，活期一分没动", 1_000.0, d.cashAccount()!!.amount, 0.0)
        assertEquals("条数也没变", 2, d.entries.size)

        val fixed = Settings(usdToCny = 7.0, hkdToCny = 0.0)
        val (next, liq) = d.withLiquidationAt(us.id, 35.0, fixed)!!
        assertEquals("汇率补上就能按 3500 美元 × 7 清仓", 24_500.0, liq.proceedsCny, 0.5)
        assertEquals("入账折成美元", 1_000.0 + 3_500.0, next.cashAccount()!!.amount, 0.5)
    }

    // ===== ④ 非法单价 / 股数：拒绝，且不回退按买入成本 =====

    @Test
    fun illegalPricesAreRejectedAndNeverFallBackToCost() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 1000.0)
        val d = AppData(entries = listOf(e))
        val bad = listOf(
            0.0, -0.001, -1.0, -1e6, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            1e300, LIQUIDATION_PRICE_MAX + 1.0, 1e18
        )
        val before = d.cashBalanceCny(s)
        bad.forEach { p ->
            assertEquals("单价 $p 的回款必须是 0", 0.0, e.liquidationCnyAt(p, s), 0.0)
            assertNull("单价 $p 不许清仓", d.withLiquidationAt(e.id, p, s))
            assertNotNull("非法单价要给中文原因", e.liquidationPriceProblem(p, s))
            // 最要紧的一条：拒绝归拒绝，绝不能变成「按 10 万买入成本清仓」
            assertFalse("绝不能回退成买入成本", e.liquidationCnyAt(p, s) == e.costCny(s))
        }
        assertEquals("什么都没改：持仓还在", 1, d.entries.size)
        assertEquals("活期一分没动", before, d.cashBalanceCny(s), 0.0)
        assertNull("没填单价同样不许清", d.withLiquidationAt(e.id, null, s))
        assertEquals(0.0, e.liquidationCnyAt(null, s), 0.0)
        assertNotNull(e.liquidationPriceProblem(null, s))
    }

    @Test
    fun zeroOrMissingSharesIsRejectedEvenWithAGoodPrice() {
        val noShares = stock(shares = 0.0)
        assertEquals("股数 0：单价填得再好也不算回款", 0.0, noShares.liquidationCnyAt(99.0, s), 0.0)
        assertNull(AppData(entries = listOf(noShares)).withLiquidationAt(noShares.id, 99.0, s))
        assertTrue("原因要点明是股数的问题", noShares.liquidationPriceProblem(99.0, s)!!.contains("股数"))
        assertTrue(noShares.parseLiquidationPrice("99", s).reason!!.contains("股数"))

        val negShares = stock(shares = -500.0)
        assertNull(AppData(entries = listOf(negShares)).withLiquidationAt(negShares.id, 99.0, s))
        assertEquals(0.0, negShares.liquidationCnyAt(99.0, s), 0.0)

        val nanShares = stock(shares = Double.NaN)
        assertNull(AppData(entries = listOf(nanShares)).withLiquidationAt(nanShares.id, 99.0, s))
    }

    /** 每股上限本身（10 亿）还能清，超一点就拦 —— 拦的是「把总成交额当每股价」这种填错 */
    @Test
    fun priceCapBoundary() {
        val e = stock(amount = 100_000.0, price = 100.0, shares = 1.0)
        assertEquals(
            "上限这个数本身还能成交",
            LIQUIDATION_PRICE_MAX, e.liquidationCnyAt(LIQUIDATION_PRICE_MAX, s), 1.0
        )
        assertNull(e.liquidationPriceProblem(LIQUIDATION_PRICE_MAX, s))
        assertNotNull(e.liquidationPriceProblem(LIQUIDATION_PRICE_MAX * 1.01, s))
        assertEquals(0.0, e.liquidationCnyAt(LIQUIDATION_PRICE_MAX * 1.01, s), 0.0)
        assertEquals(1_000_000_000.0, LIQUIDATION_PRICE_MAX, 0.0)
    }

    /**
     * v4.2 口径变更（工单：每个理财产品增加清仓）：银行储蓄 / 养老金 / 公积金都能按当前本息赎回，
     * 但没有「每股单价」这一栏（传什么价都不看）；唯一仍被拦下的是活期账户自己。
     */
    @Test
    fun productCategoriesRedeemAtCurrentValueWithoutUnitPrice() {
        val today = LocalDate.of(2026, 12, 16)
        listOf(Builtins.BANK, Builtins.PENSION, Builtins.HOUSING).forEach { cat ->
            val e = AssetEntry(categoryId = cat, name = "钱", amount = 10_000.0)
            assertTrue("$cat 现在能清仓", e.canLiquidate())
            assertFalse("$cat 没有单价这一栏", e.hasCustomLiquidationPrice())
            assertNull("$cat 不看单价，没有单价问题", e.liquidationPriceProblem(123.0, s))
            val (next, liq) = AppData(entries = listOf(e)).withLiquidationAt(e.id, 123.0, s, today)!!
            assertEquals("$cat 没利率没日期 → 按本金赎回", 10_000.0, liq.proceedsCny, 0.5)
            assertNull("$cat 的单价不进结果", liq.priceUsed)
            assertEquals(10_000.0, next.cashBalanceCny(s), 0.5)
        }
        val pocket = AssetEntry(
            categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = 5_000.0,
            interestMode = InterestMode.NONE
        )
        assertFalse("活期账户自己不能清给自己", pocket.canLiquidate())
        assertNull(AppData(entries = listOf(pocket)).withLiquidationAt(pocket.id, null, s, today))
        assertTrue(pocket.liquidationPriceProblem(null, s)!!.contains("清仓"))
        assertNull(AppData().withLiquidationAt("不存在的 id", 10.0, s))
    }

    // ===== 无现价：填了成交价就能清（这正是 v3.3 做不到的） =====

    @Test
    fun unpricedHoldingBecomesLiquidatableOncePriceIsTyped() {
        val e = stock(amount = 60_000.0, price = 0.0, shares = 500.0)
        val d = AppData(entries = listOf(e))
        assertNull("v3.3 的老口径：没现价就是清不了", d.withLiquidation(e.id, s))
        assertEquals(0.0, e.liquidationCny(s), 0.0)
        assertTrue("必须手填成交价的中文提示", e.liquidationPriceProblem(null, s)!!.contains("单价"))

        val (next, liq) = d.withLiquidationAt(e.id, 88.0, s)!!
        assertEquals("500 × 88", 44_000.0, liq.proceedsCny, 0.5)
        assertEquals("相对成本亏 1.6 万", -16_000.0, liq.pnlCny, 0.5)
        assertEquals(-26.6667, liq.pnlCny / liq.costCny * 100.0, 1e-3)
        assertEquals("回款进活期", 44_000.0, next.cashBalanceCny(s), 0.5)
        assertEquals("成交价进了结果，不写回持仓", 88.0, liq.priceUsed!!, 0.0)
        assertEquals("这条持仓本来就没现价", 0.0, e.pricePerShare, 0.0)

        // 港美股（外币）同理：现价没刷到也能按成交价清
        val hk = stock(amount = 20_000.0, price = 0.0, shares = 2000.0, currency = Currency.HKD)
        val hkRun = AppData(entries = listOf(hk)).withLiquidationAt(hk.id, 12.5, s)!!
        assertEquals("2000 × 12.5 × 0.9", 22_500.0, hkRun.second.proceedsCny, 0.5)
        assertEquals("2000 股 × 12.5 港元", 25_000.0, hkRun.first.cashBalanceCny(s) / 0.9, 0.5)
        assertFalse("没有现价就没有参照物，偏离不提示", liquidationDeviationWarn(12.5, hk.pricePerShare))
        assertNull(liquidationDeviationPct(12.5, hk.pricePerShare))
    }

    // ===== 偏离提示阈值 =====

    @Test
    fun deviationPercentageAndWarnThreshold() {
        assertEquals(0.0, liquidationDeviationPct(100.0, 100.0)!!, 1e-12)
        assertEquals(20.0, liquidationDeviationPct(120.0, 100.0)!!, 1e-12)
        assertEquals(-20.0, liquidationDeviationPct(80.0, 100.0)!!, 1e-12)
        assertEquals(10.0, liquidationDeviationPct(110.0, 100.0)!!, 1e-12)
        assertEquals(-30.0, liquidationDeviationPct(70.0, 100.0)!!, 1e-12)
        // 非整除的参考价也不能把 20% 这一档浮出误差来
        assertEquals(20.0, liquidationDeviationPct(72.0, 60.0)!!, 1e-12)
        assertEquals(-20.0, liquidationDeviationPct(48.0, 60.0)!!, 1e-12)

        // 判边：正好 ±20% 算「没超过」，多一丝才提示
        assertFalse("正好 +20% 不提示", liquidationDeviationWarn(120.0, 100.0))
        assertFalse("正好 −20% 不提示", liquidationDeviationWarn(80.0, 100.0))
        assertFalse("正好 ±20%（非整除参考价）不提示", liquidationDeviationWarn(72.0, 60.0))
        assertTrue("+20.01% 提示", liquidationDeviationWarn(120.01, 100.0))
        assertTrue("−20.01% 提示", liquidationDeviationWarn(79.99, 100.0))
        assertTrue("+21% 提示", liquidationDeviationWarn(121.0, 100.0))
        assertFalse("没现价可比 → 不提示", liquidationDeviationWarn(88.0, 0.0))
        assertFalse("没填单价 → 不提示", liquidationDeviationWarn(null, 100.0))
        assertFalse("单价非法 → 不提示", liquidationDeviationWarn(Double.NaN, 100.0))
        assertFalse("单价是 0 → 不提示", liquidationDeviationWarn(0.0, 100.0))
        assertNull(liquidationDeviationPct(-5.0, 100.0))
        assertNull(liquidationDeviationPct(120.0, -1.0))
        assertNull(liquidationDeviationPct(120.0, null))
        assertEquals("阈值就是 ±20%", 20.0, LIQUIDATION_DEVIATION_WARN_PCT, 0.0)
    }

    /** 偏离只是提示，不影响能不能确认清仓：−90% 照样能成交 */
    @Test
    fun bigDeviationIsWarnedButNeverBlocks() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 1000.0)
        assertTrue("偏离远超阈值要提示", liquidationDeviationWarn(12.0, e.pricePerShare))
        assertNull("但提示不算关卡", e.liquidationPriceProblem(12.0, s))
        assertTrue("输入框那一关也过得去", e.parseLiquidationPrice("12", s).usable)
        val (_, liq) = AppData(entries = listOf(e)).withLiquidationAt(e.id, 12.0, s)!!
        assertEquals(12_000.0, liq.proceedsCny, 0.5)
        assertEquals(-88_000.0, liq.pnlCny, 0.5)
        assertEquals(-88.0, e.liquidationPnlPctAt(12.0, s)!!, 1e-9)
    }

    // ===== 理财不受影响 =====

    @Test
    fun alipayStillLiquidatesByPrincipalIgnoringAnyPrice() {
        val f = fund(amount = 50_000.0)
        assertFalse("理财没有单价这个概念", f.hasCustomLiquidationPrice())
        val d = AppData(entries = listOf(f))

        listOf(999.0, 0.0, -3.0, Double.NaN, null, 1e300).forEach { p ->
            assertEquals("随便传什么都不影响理财回款", 50_000.0, f.liquidationCnyAt(p, s), 0.5)
            assertEquals("理财不设关卡", null, f.liquidationPriceProblem(p, s))
            val (next, liq) = d.withLiquidationAt(f.id, p, s)!!
            assertEquals(50_000.0, liq.proceedsCny, 0.5)
            assertEquals("理财结果不带成交价", null, liq.priceUsed)
            assertEquals(50_000.0, next.cashBalanceCny(s), 0.5)
            assertEquals("和老函数逐字等价", d.withLiquidation(f.id, s)!!.second.proceedsCny, liq.proceedsCny, 0.0)
        }

        val usFund = fund(amount = 8_000.0, currency = Currency.USD)
        val (_, usLiq) = AppData(entries = listOf(usFund)).withLiquidationAt(usFund.id, 77.0, s)!!
        assertEquals("外币理财仍按本金 × 汇率", 56_000.0, usLiq.proceedsCny, 0.5)

        val empty = fund(amount = 0.0)
        assertNull("本金为 0 的理财照样清不了", AppData(entries = listOf(empty)).withLiquidationAt(empty.id, 5.0, s))
        assertNull("老函数也清不了", AppData(entries = listOf(empty)).withLiquidation(empty.id, s))

        // 买入 → 清仓这条资金来源链路也没变：清回来的钱全额回活期
        val bought = AppData(entries = listOf(cash(100_000.0)))
            .withPurchase(fund(80_000.0).copy(fundSource = FundSource.CASH), s)!!
        assertEquals("买入从活期扣掉 8 万", 20_000.0, bought.cashBalanceCny(s), 0.5)
        val alipayId = bought.entries.first { it.categoryId == Builtins.ALIPAY }.id
        val sold = bought.withLiquidationAt(alipayId, 42.0, s)!!
        assertEquals("理财不看这个 42，按本金赎回", 100_000.0, sold.first.cashBalanceCny(s), 0.5)
        assertEquals("总资产回到买入前", 100_000.0, total(sold.first), 0.5)
    }

    // ===== 输入框文本 → 单价（弹窗的校验全在这一层） =====

    @Test
    fun priceTextFieldParsesAndRejectsWithChineseReasons() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 1000.0)

        val ok = e.parseLiquidationPrice(" 110.5 ", s)
        assertTrue(ok.usable)
        assertEquals(110.5, ok.price!!, 0.0)
        assertNull(ok.reason)
        assertFalse(ok.unparsable)

        val blank = e.parseLiquidationPrice("", s)
        assertFalse("空白不能用", blank.usable)
        assertNull(blank.price)
        assertFalse("空白不算「填错」，提示语气不一样", blank.unparsable)
        assertTrue(blank.reason!!.contains("清仓单价"))
        assertTrue(e.parseLiquidationPrice("   ", s).reason != null)

        listOf("abc", "12.5.5", "-", ".", "--3", "..1").forEach { raw ->
            val r = e.parseLiquidationPrice(raw, s)
            assertFalse("$raw 不能用", r.usable)
            assertNull("$raw 不能产出可用单价", r.price)
            assertNotNull("$raw 要给原因", r.reason)
            assertTrue("$raw 属于填了但不是数字", r.unparsable)
            assertTrue("$raw 的原因说清了要填数字", r.reason!!.contains("数字"))
        }

        val zero = e.parseLiquidationPrice("0", s)
        assertFalse(zero.usable)
        assertFalse(zero.unparsable)
        assertTrue(zero.reason!!.contains("大于 0"))

        val neg = e.parseLiquidationPrice("-8", s)
        assertFalse(neg.usable)
        assertTrue(neg.reason!!.contains("负数"))

        val huge = e.parseLiquidationPrice("1000000000000", s)
        assertFalse(huge.usable)
        assertTrue(huge.reason!!.contains("离谱"))

        listOf("NaN", "Infinity", "-Infinity", "1e400").forEach { raw ->
            val r = e.parseLiquidationPrice(raw, s)
            assertFalse("$raw 不许通过", r.usable)
            assertTrue("$raw 属于不是正常数字", r.unparsable)
        }

        // 现价 120 → 默认就填 120，读回来必须能用，且回款等于老函数
        val prefilled = e.parseLiquidationPrice(numText(e.pricePerShare), s)
        assertTrue(prefilled.usable)
        assertEquals(e.liquidationCny(s), e.liquidationCnyAt(prefilled.price, s), 0.0)

        // 股数缺失这条原因优先于单价
        assertTrue(e.copy(shares = 0.0).parseLiquidationPrice("110", s).reason!!.contains("股数"))
        // 理财那一栏根本不存在，文本填什么都不拦（弹窗只在股票上显示这一栏）
        val f = fund()
        assertTrue(f.parseLiquidationPrice("999", s).usable)
        assertTrue(f.parseLiquidationPrice("", s).usable == false || !f.hasCustomLiquidationPrice())
        assertEquals(50_000.0, f.liquidationCnyAt(999.0, s), 0.5)
    }

    // ===== 隐私：金额掩码，价格 / 股数 / 百分比可见（沿用 v2.7 口径，不开新例外） =====

    @Test
    fun amountPreviewsFollowTheMaskingRule() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 100.0, currency = Currency.USD)
        val proceeds = e.liquidationCnyAt(210.0, s)   // 100 × 210 × 7 = 147000
        val own = e.shares * 210.0                    // 21000 美元
        val dev = liquidationDeviationPct(210.0, e.pricePerShare)!!
        assertEquals(147_000.0, proceeds, 0.5)
        val shownBefore = wan(proceeds)

        Privacy.hideAmounts = true
        try {
            assertEquals("回款（折人民币）要掩码", Privacy.MASK, wan(proceeds))
            assertEquals("回款（原币）要掩码", Privacy.MASK, amountNum(own))
            assertEquals("买入成本要掩码", Privacy.MASK, wan(e.costCny(s)))
            assertEquals("盈亏金额要掩码", Privacy.MASK, wan(e.liquidationPnlCnyAt(210.0, s)))
            assertEquals("清仓后活期余额要掩码", Privacy.MASK, wan(70_000.0 + proceeds))
            assertEquals("成交单价是公开行情，照常显示", "210", numText(210.0))
            assertEquals("股数是公开行情，照常显示", "100", numText(e.shares))
            assertEquals("现价照常显示", "120", numText(e.pricePerShare))
            assertEquals("百分比永远不掩码", "+75.00%", signedPct(dev))
        } finally {
            Privacy.hideAmounts = false
        }
        assertEquals("关掉开关后金额回到原样", shownBefore, wan(proceeds))
        assertEquals("14.700万", shownBefore)
    }

    // ===== 旧 JSON 兼容：v3.4 没有新增任何持久化字段 =====

    @Test
    fun oldJsonWithoutAnyPriceFieldStillLiquidatesAtACustomPrice() {
        // 这就是 v3.3 及以前真实写出的形状：没有成交价、也没有任何清仓相关的新键
        val legacy = """
            {"settings":{"currentAge":35,"usdToCny":7.0,"hkdToCny":0.9},
             "entries":[
               {"id":"s1","categoryId":"stock","name":"老持仓","amount":100000,
                "shares":1000,"pricePerShare":120},
               {"id":"s2","categoryId":"stock","name":"没刷到价","amount":20000,
                "shares":200,"pricePerShare":0,"currency":"USD"},
               {"id":"f1","categoryId":"alipay","name":"老理财","amount":30000}
             ]}
        """.trimIndent()
        val d = Store.decode(legacy)!!
        assertEquals(3, d.entries.size)
        val s1 = d.entries[0]
        val s2 = d.entries[1]
        val f1 = d.entries[2]
        assertEquals("旧条目读进来就是人民币", Currency.CNY, s1.currency)
        assertEquals("旧文件里没写 fundSource → 其他新增", FundSource.NEW_MONEY, s1.fundSource)
        assertEquals("写出去再读回来必须完全一致", d, Store.decode(Store.encode(d)))

        val (after1, liq1) = d.withLiquidationAt(s1.id, 95.0, d.settings)!!
        assertEquals("1000 × 95", 95_000.0, liq1.proceedsCny, 0.5)
        assertEquals(-5_000.0, liq1.pnlCny, 0.5)
        assertNull("持仓被删掉", after1.entries.firstOrNull { it.id == "s1" })
        assertEquals("没被清的那几笔现价不动", 0.0,
            after1.entries.first { it.id == "s2" }.pricePerShare, 0.0)
        assertEquals(120.0, s1.pricePerShare, 0.0)

        val (_, liq2) = after1.withLiquidationAt(s2.id, 150.0, d.settings)!!
        assertEquals("200 × 150 × 7.0", 210_000.0, liq2.proceedsCny, 0.5)
        assertNull("老口径下这笔根本清不了", d.withLiquidation(s2.id, d.settings))

        val after2 = after1.withLiquidationAt(s2.id, 150.0, d.settings)!!.first
        val (all, liq3) = after2.withLiquidationAt(f1.id, 8.8, d.settings)!!
        assertEquals("理财按本金", 30_000.0, liq3.proceedsCny, 0.5)
        assertEquals("只剩一条活期", 1, all.entries.size)
        assertEquals(1, all.entries.count { it.name == CASH_ACCOUNT_NAME })
        assertEquals("三笔回款全落进活期", 95_000.0 + 210_000.0 + 30_000.0, all.cashBalanceCny(d.settings), 1.0)
        assertEquals("人民币总额与活期余额对得上", all.cashBalanceCny(d.settings), total(all), 1.0)
        assertEquals(InterestMode.NONE, all.cashAccount()!!.interestMode)
        assertEquals("0 利息", 0.0, all.cashAccount()!!.annualRate, 0.0)
    }

    /** 清仓之后首页 / 推演的钱要跟着走，不能「持仓没了、总资产还留着市值」 */
    @Test
    fun planSeesTheCashAfterACustomPriceLiquidation() {
        val e = stock(amount = 100_000.0, price = 120.0, shares = 1000.0)
        val d = AppData(entries = listOf(e))
        assertEquals("清仓前按市值算总资产", 120_000.0, computePlan(d).totalNow, 1.0)

        val next = d.withLiquidationAt(e.id, 100.0, s)!!.first
        assertEquals("按 100 成交，总资产就剩这 10 万活期", 100_000.0, computePlan(next).totalNow, 1.0)
        assertNotNull(next.cashAccount())
        assertEquals(InterestMode.NONE, next.cashAccount()!!.interestMode)
        assertEquals("0 利息", 0.0, next.cashAccount()!!.annualRate, 0.0)
        assertEquals("活期不产生利息", 0.0, monthlyInterestCny(next.cashAccount()!!, s), 0.0)
    }
}
