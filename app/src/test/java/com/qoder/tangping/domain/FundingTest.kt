package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FundSource
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.3：股票 / 理财清仓进 0 利息活期，买入时选资金来源 */
class FundingTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun stock(amount: Double = 100_000.0, price: Double = 120.0, shares: Double = 1000.0) =
        AssetEntry(
            categoryId = Builtins.STOCK, name = "贵州茅台", amount = amount,
            shares = shares, pricePerShare = price
        )

    private fun fund(amount: Double = 50_000.0) =
        AssetEntry(categoryId = Builtins.ALIPAY, name = "余额宝", amount = amount, annualRate = 2.0)

    private fun cash(amount: Double) = AssetEntry(
        categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = amount,
        interestMode = InterestMode.NONE
    )

    private fun total(d: AppData) = d.entries.sumOf { it.valueCny(s) }

    @Test
    fun liquidatingStockMovesMarketValueIntoZeroInterestCash() {
        val d = AppData(entries = listOf(stock()))
        val (next, liq) = d.withLiquidation(d.entries[0].id, s)!!
        assertEquals(120_000.0, liq.proceedsCny, 0.5)
        assertEquals(100_000.0, liq.costCny, 0.5)
        assertEquals(20_000.0, liq.pnlCny, 0.5)
        assertNull("持仓应该整条消失", next.entries.firstOrNull { it.categoryId == Builtins.STOCK })

        val account = next.cashAccount()
        assertNotNull("没有活期账户时自动建一条", account)
        assertEquals(CASH_ACCOUNT_NAME, account!!.name)
        assertEquals(Builtins.BANK, account.categoryId)
        assertEquals(120_000.0, account.amount, 0.5)
        assertEquals(InterestMode.NONE, account.interestMode)
        assertEquals(0.0, account.annualRate, 0.0)
        assertEquals("0 利息就不该长出利息", 0.0, monthlyInterestCny(account, s), 0.0)
        assertEquals(120_000.0, account.maturityCny(s), 0.5)
        assertEquals("清仓只是换口袋，总资产等于卖出市值", 120_000.0, total(next), 0.5)
    }

    @Test
    fun liquidatingForeignStockConvertsAtTheConfiguredRate() {
        val us = stock(amount = 10_000.0, price = 200.0, shares = 100.0).copy(currency = Currency.USD)
        val d = AppData(entries = listOf(us))
        val (_, liq) = d.withLiquidation(us.id, s)!!
        assertEquals("2000 美元 × 7.0", 140_000.0, liq.proceedsCny, 0.5)
        assertEquals(70_000.0, liq.costCny, 0.5)
    }

    @Test
    fun liquidatingTwiceAccumulatesIntoTheSameCashAccount() {
        val d = AppData(entries = listOf(stock(), fund()))
        val (once, _) = d.withLiquidation(d.entries[0].id, s)!!
        val (twice, _) = once.withLiquidation(d.entries[1].id, s)!!
        assertEquals("只留一条活期账户", 1, twice.entries.count { it.name == CASH_ACCOUNT_NAME })
        assertEquals(170_000.0, twice.cashBalanceCny(s), 0.5)
        assertTrue("清完两条持仓，只剩活期", twice.entries.all { it.categoryId == Builtins.BANK })
    }

    @Test
    fun liquidatingKeepsTheExistingCashBalance() {
        val d = AppData(entries = listOf(cash(30_000.0), fund()))
        val (next, _) = d.withLiquidation(d.entries[1].id, s)!!
        assertEquals(80_000.0, next.cashBalanceCny(s), 0.5)
        assertEquals("理财清掉了，只剩原来那条活期", 1, next.entries.size)
    }

    @Test
    fun unpricedOrNonPositionEntriesCannotBeLiquidated() {
        val noPrice = stock(price = 0.0)
        val d = AppData(entries = listOf(noPrice, fund(amount = 0.0)))
        assertNull("没查到现价不许清仓，免得清成 0 元", d.withLiquidation(noPrice.id, s))
        assertNull("赎回 0 元没有意义", d.withLiquidation(d.entries[1].id, s))

        // v4.2 口径变更（工单：每个理财产品增加清仓）：银行储蓄也能赎回，
        // 没利率 / 没日期时按本金赎回，金额与旧口径一致；唯一不能清的是活期账户自己
        val bank = AssetEntry(categoryId = Builtins.BANK, name = "定期", amount = 10_000.0)
        assertTrue("银行储蓄现在能按当前本息赎回", bank.canLiquidate())
        val (next, liq) = AppData(entries = listOf(bank))
            .withLiquidation(bank.id, s, java.time.LocalDate.of(2026, 12, 16))!!
        assertEquals("没利率没日期 → 还是本金", 10_000.0, liq.proceedsCny, 0.5)
        assertEquals(10_000.0, next.cashBalanceCny(s), 0.5)

        val pocket = cash(5_000.0)
        assertFalse("活期账户自己不能清给自己", pocket.canLiquidate())
        assertNull(AppData(entries = listOf(pocket)).withLiquidation(pocket.id, s))
        assertNull(AppData().withLiquidation("不存在的 id", s))
    }

    @Test
    fun buyingFromCashIsJustMovingMoneyBetweenPockets() {
        val d = AppData(entries = listOf(cash(200_000.0)))
        val before = total(d)
        val buy = fund(80_000.0).copy(fundSource = FundSource.CASH)
        val next = d.withPurchase(buy, s)!!
        assertEquals("从活期划过去，总资产一分不变", before, total(next), 0.5)
        assertEquals(120_000.0, next.cashBalanceCny(s), 0.5)
        assertEquals(80_000.0, next.entries.first { it.id == buy.id }.amount, 0.5)
    }

    @Test
    fun buyingStockDeductsTheCostNotTheMarketValue() {
        val d = AppData(entries = listOf(cash(200_000.0)))
        val buy = stock(amount = 70_000.0, price = 100.0, shares = 700.0).copy(fundSource = FundSource.CASH)
        val next = d.withPurchase(buy, s)!!
        assertEquals("扣的是买入成本 7 万，不是市值", 130_000.0, next.cashBalanceCny(s), 0.5)
    }

    @Test
    fun buyingForeignStockDeductsRenminbiAtTheConfiguredRate() {
        val d = AppData(entries = listOf(cash(200_000.0)))
        val buy = stock(amount = 10_000.0, price = 100.0, shares = 100.0)
            .copy(currency = Currency.USD, fundSource = FundSource.CASH)
        val next = d.withPurchase(buy, s)!!
        assertEquals("1 万美元 × 7.0 = 7 万人民币", 130_000.0, next.cashBalanceCny(s), 0.5)
    }

    @Test
    fun salaryAndOtherNewMoneyDoNotTouchTheCashAccount() {
        val d = AppData(entries = listOf(cash(50_000.0)))
        listOf(FundSource.SALARY, FundSource.NEW_MONEY).forEach { src ->
            val next = d.withPurchase(fund(20_000.0).copy(fundSource = src), s)!!
            assertEquals("$src 不该动活期", 50_000.0, next.cashBalanceCny(s), 0.5)
            assertEquals("$src 是新钱，总资产变多", 70_000.0, total(next), 0.5)
        }
    }

    @Test
    fun cashPurchaseIsBlockedWhenTheAccountCannotCoverIt() {
        val d = AppData(entries = listOf(cash(10_000.0)))
        val buy = fund(30_000.0).copy(fundSource = FundSource.CASH)
        assertEquals(20_000.0, d.purchaseShortfallCny(buy, s), 0.5)
        assertNull("钱不够就不许买，也不能让活期变成负数", d.withPurchase(buy, s))

        val empty = AppData()
        assertEquals(30_000.0, empty.purchaseShortfallCny(buy, s), 0.5)
        assertNull(empty.withPurchase(buy, s))

        assertEquals("薪资来源不受活期余额限制", 0.0,
            empty.purchaseShortfallCny(buy.copy(fundSource = FundSource.SALARY), s), 0.0)
    }

    @Test
    fun buyThenLiquidateRoundTripsThroughTheCashAccount() {
        val d = AppData(entries = listOf(cash(100_000.0)))
        val buy = stock(amount = 60_000.0, price = 90.0, shares = 1000.0).copy(fundSource = FundSource.CASH)
        val bought = d.withPurchase(buy, s)!!
        assertEquals(40_000.0, bought.cashBalanceCny(s), 0.5)
        val (sold, liq) = bought.withLiquidation(buy.id, s)!!
        assertEquals(90_000.0, liq.proceedsCny, 0.5)
        assertEquals("赚了 3 万，回到活期", 130_000.0, sold.cashBalanceCny(s), 0.5)
        assertEquals(1, sold.entries.size)
    }

    @Test
    fun legacyJsonWithoutFundSourceKeepsTheOldBehaviour() {
        val legacy = """
            {"settings":{"currentAge":35},
             "entries":[{"id":"s1","categoryId":"stock","name":"老持仓","amount":10000,
                         "shares":100,"pricePerShare":120}]}
        """.trimIndent()
        val d = Store.decode(legacy)!!
        val e = d.entries[0]
        assertEquals(FundSource.NEW_MONEY, e.fundSource)
        assertEquals("其他新增", e.fundSource.label())
        // 旧数据照样能清仓，钱进 0 利息活期
        val (next, liq) = d.withLiquidation(e.id, d.settings)!!
        assertEquals(12_000.0, liq.proceedsCny, 0.5)
        assertEquals(12_000.0, next.cashBalanceCny(d.settings), 0.5)
    }

    /**
     * v2.9 修复二：「银行储蓄」的编辑弹窗里有币种选择，那条 0 利息活期完全可能是美元 / 港元记的。
     * 以前 `cashBalanceCny()` 直接取 `amount`，于是同一个口袋在三处是三种单位：
     * 总资产按 `valueCny` 折了汇率、活期余额按原币数字报、清仓回款又把人民币塞进美元余额。
     */
    @Test
    fun cashBalanceIsReportedInRenminbi() {
        val d = AppData(entries = listOf(cash(10_000.0).copy(currency = Currency.USD)))
        assertEquals("1 万美元 × 7.0 = 7 万人民币", 70_000.0, d.cashBalanceCny(s), 0.5)
        assertEquals(70_000.0, d.cashAccount()!!.valueCny(s), 0.5)

        val hkd = AppData(entries = listOf(cash(10_000.0).copy(currency = Currency.HKD)))
        assertEquals("港元同样要折算", 9_000.0, hkd.cashBalanceCny(s), 0.5)
    }

    /** 清仓回款要按活期自己的币种记账，人民币总额不能被搬钱搬出来 */
    @Test
    fun liquidationIntoForeignCashKeepsTheCnyTotal() {
        val usCash = cash(10_000.0).copy(currency = Currency.USD)
        val us = stock(amount = 2_000.0, price = 32.0, shares = 100.0).copy(currency = Currency.USD)
        val d = AppData(entries = listOf(usCash, us))
        val before = total(d)
        assertEquals("7 万 + 2.24 万", 92_400.0, before, 0.5)

        val (next, liq) = d.withLiquidation(us.id, s)!!
        assertEquals("市值 3200 美元 × 7.0", 22_400.0, liq.proceedsCny, 0.5)
        assertEquals("搬口袋不该搬出钱来", before, total(next), 0.5)
        val acc = next.cashAccount()!!
        assertEquals("入账的是美元数额：10000 + 22400 ÷ 7", 13_200.0, acc.amount, 0.5)
        assertEquals(Currency.USD, acc.currency)
        assertEquals(92_400.0, next.cashBalanceCny(s), 0.5)
    }

    /** 活期是外币时，按人民币算的买入成本要够付就得放它过去（老代码把 1000 当成 1000 人民币，误判不够） */
    @Test
    fun foreignCashCanCoverARenminbiPurchase() {
        val d = AppData(entries = listOf(cash(1_000.0).copy(currency = Currency.USD)))
        val buy = fund(5_000.0).copy(fundSource = FundSource.CASH)
        assertEquals("口袋里 7000 人民币，买 5000 的理财不该被拦", -2_000.0, d.purchaseShortfallCny(buy, s), 0.5)
        val next = d.withPurchase(buy, s)
        assertNotNull("老代码在这里返回 null：钱明明够", next)
        assertEquals("总资产不变", 7_000.0, total(next!!), 0.5)
        assertEquals("扣的也是美元：1000 − 5000 ÷ 7", 1_000.0 - 5_000.0 / 7.0, next.cashAccount()!!.amount, 0.001)
        assertEquals(5_000.0, next.entries.first { it.id == buy.id }.amount, 0.5)
    }

    /** 真买不起的时候仍然拦得住 —— 折算之后不够就是不够 */
    @Test
    fun foreignCashStillBlocksAGenuinelyUnaffordablePurchase() {
        val d = AppData(entries = listOf(cash(100.0).copy(currency = Currency.USD)))
        val buy = fund(5_000.0).copy(fundSource = FundSource.CASH)
        assertEquals("100 美元 = 700 人民币，还差 4300", 4_300.0, d.purchaseShortfallCny(buy, s), 0.5)
        assertNull(d.withPurchase(buy, s))
        assertEquals("没成交，活期一分没动", 100.0, d.cashAccount()!!.amount, 0.0)
    }

    /** 外币活期买入再清仓，全程人民币总额守恒 */
    @Test
    fun foreignCashRoundTripConservesRenminbi() {
        val d = AppData(entries = listOf(cash(10_000.0).copy(currency = Currency.USD)))
        // 成本 = 市值（100 股 × 12 美元），买入这一步纯粹是换口袋
        val buy = stock(amount = 1_200.0, price = 12.0, shares = 100.0)
            .copy(currency = Currency.USD, fundSource = FundSource.CASH)
        val bought = d.withPurchase(buy, s)!!
        assertEquals("买入不产生钱", 70_000.0, total(bought), 0.5)
        assertEquals("扣掉 1200 美元", 8_800.0, bought.cashAccount()!!.amount, 0.5)

        val up = bought.copy(entries = bought.entries.map {
            if (it.id == buy.id) it.copy(pricePerShare = 15.0) else it
        })
        val (sold, liq) = up.withLiquidation(buy.id, s)!!
        assertEquals("市值涨到 1500 美元 = 10500 人民币", 10_500.0, liq.proceedsCny, 0.5)
        assertEquals("赚的 2100 人民币回到活期", 72_100.0, total(sold), 0.5)
        assertEquals(72_100.0, sold.cashBalanceCny(s), 0.5)
    }

    /** 汇率填 0（配置页允许）时不能炸出 NaN / Infinity —— 按原样入账，绝不除以 0 */
    @Test
    fun zeroExchangeRateDoesNotBreakTheCashLedger() {
        val z = Settings(usdToCny = 0.0, hkdToCny = 0.0)
        val usCash = cash(1_000.0).copy(currency = Currency.USD)
        val cn = stock(amount = 10_000.0, price = 12.0, shares = 1_000.0)
        val d = AppData(entries = listOf(usCash, cn))
        assertEquals("汇率 0 时这条活期折人民币就是 0", 0.0, d.cashBalanceCny(z), 0.0)

        val (next, liq) = d.withLiquidation(cn.id, z)!!
        assertEquals("人民币持仓不受汇率影响", 12_000.0, liq.proceedsCny, 0.5)
        assertEquals("除不了就按原样入账，重点是别炸", 13_000.0, next.cashAccount()!!.amount, 0.5)
        assertTrue(next.entries.all { it.amount.isFinite() })
        val buy = fund(3_000.0).copy(fundSource = FundSource.CASH)
        assertTrue(next.purchaseShortfallCny(buy, z).isFinite())
        assertTrue(next.cashBalanceCny(z).isFinite())
    }
}