package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.AssetLot
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * v4.3：清仓支持自定义数量减仓 + 全部清仓。
 *
 * 核心不变量：
 * ① 数量留空（= 总量）走 v4.2 的全额清仓链路，一个数字不变；
 * ② 部分减仓等比缩减：剩余价值 = (1 − qty/value) × 当前本息（复利 / 单利 / 不计息都是线性缩放），
 *    每笔加仓保留自己的起息日与单价，剩下的钱继续按各自的日期滚；
 * ③ 股票部分卖出按加权平均成本拆成本，盈亏 = 回款 − 对应成本；
 * ④ 非法数量 / 超量 / 汇率没填一律拦住，什么都不改。
 */
class PartialSaleTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)
    private val today = LocalDate.of(2026, 12, 16)

    private fun fund(
        amount: Double = 10_000.0,
        rate: Double = 3.65,
        mode: InterestMode = InterestMode.SIMPLE,
        start: String = "2026-01-01",
        monthlyAdd: Double = 0.0,
        currency: Currency = Currency.CNY
    ) = AssetEntry(
        categoryId = Builtins.ALIPAY, name = "余额宝", currency = currency, amount = amount,
        annualRate = rate, interestMode = mode, startDate = start, monthlyAdd = monthlyAdd
    )

    private fun stock(
        shares: Double = 1000.0,
        price: Double = 120.0,
        cost: Double = 100_000.0
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = "贵州茅台", code = "600519",
        amount = cost, shares = shares, pricePerShare = price, prevClose = 100.0
    )

    private fun dataOf(vararg e: AssetEntry) = AppData(settings = s, entries = e.toList())

    // ===== 1. 全部清仓 = v4.2 行为不变 =====

    @Test
    fun fullQuantitiesTakeTheExistingLiquidationPath() {
        val f = fund()
        val d = dataOf(f)
        val (viaSale, sale) = d.withSale(f.id, f.redeemableRaw(s, today), null, s, today)!!
        val (viaLiq, liq) = d.withLiquidationAt(f.id, null, s, today)!!
        assertEquals("全额赎回与 v4.2 清仓逐分相同", liq.proceedsCny, sale.proceedsCny, 1e-9)
        assertEquals(viaLiq.cashBalanceCny(s), viaSale.cashBalanceCny(s), 1e-9)
        assertNull("持仓整条删除", viaSale.entries.firstOrNull { it.id == f.id })
        assertNull("remaining null = 清仓", sale.remaining)

        val st = stock()
        val (next, ss) = dataOf(st).withSale(st.id, st.shares, 95.0, s, today)!!
        assertEquals("股票全卖走成交价", 95_000.0, ss.proceedsCny, 0.5)
        assertNull(next.entries.firstOrNull { it.id == st.id })
        assertEquals(95_000.0 - 100_000.0, ss.pnlCny, 0.5)
    }

    // ===== 2. 理财部分减仓：等比缩减、起息日保留 =====

    @Test
    fun partialRedeemScalesTheFundProportionally() {
        val f = fund() // 10000，单利 3.65%，Jan 1 → Dec 16 = 349 天利息 349
        val value = f.redeemableRaw(s, today)
        assertEquals(10_349.0, value, 1e-6)
        val (next, sale) = dataOf(f).withSale(f.id, value / 2.0, null, s, today)!!
        assertTrue("剩余持仓保留", sale.partial && sale.remaining != null)
        assertEquals("回款 = 一半本息", value / 2.0, sale.proceedsCny, 1e-6)
        assertEquals("对应本金 = 总本金的一半", 5_000.0, sale.costCny, 1e-6)
        assertEquals("已实现收益 = 利息的一半", 174.5, sale.pnlCny, 1e-6)
        val rem = sale.remaining!!
        assertEquals(5_000.0, rem.amount, 1e-6)
        assertEquals("起息日原样保留", f.startDate, rem.startDate)
        assertEquals("剩余继续按同一条链滚：剩一半", value / 2.0, rem.redeemableRaw(s, today), 1e-6)
        assertEquals("钱进活期", value / 2.0, next.cashBalanceCny(s), 1e-6)
        assertEquals("总资产守恒：减仓前 = 减仓后（活期 + 剩余本息）", value, rem.redeemableRaw(s, today) + next.cashBalanceCny(s), 1e-6)
    }

    @Test
    fun partialRedeemScalesLotsAndMonthlyAdd() {
        val f = fund(rate = 3.65, monthlyAdd = 1_000.0)
            .withTopUpLot(AssetLot(date = "2026-07-01", amount = 10_000.0))
        val value = f.redeemableRaw(s, today)
        val (next, sale) = dataOf(f).withSale(f.id, value / 3.0, null, s, today)!!
        val rem = sale.remaining!!
        assertEquals("每月新增按剩余比例缩", 2_000.0 / 3.0, rem.monthlyAdd, 1e-6)
        assertEquals("加仓金额等比缩", 10_000.0 * 2 / 3.0, rem.lots[0].amount, 1e-6)
        assertEquals("加仓起息日不动", "2026-07-01", rem.lots[0].date)
        assertEquals("剩余本息 = 2/3", value * 2 / 3.0, rem.redeemableRaw(s, today), 1e-6)
        assertEquals("复利同样线性缩放", value * 2 / 3.0, rem.currentValueCny(s, today), 1e-6)
        assertEquals(value / 3.0, next.cashBalanceCny(s), 1e-6)
    }

    @Test
    fun compoundFundPartialRedeemIsLinearToo() {
        val f = fund(rate = 3.0, mode = InterestMode.COMPOUND)
        val value = f.redeemableRaw(s, today)
        val (next, sale) = dataOf(f).withSale(f.id, value * 0.25, null, s, today)!!
        val rem = sale.remaining!!
        assertEquals("复利剩余 = 75%", value * 0.75, rem.redeemableRaw(s, today), 1e-6)
        assertEquals("本金缩到 75%", 7_500.0, rem.amount, 1e-6)
        assertEquals("已实现收益 = 总收益的 25%", (value - 10_000.0) * 0.25, sale.pnlCny, 1e-6)
        assertEquals(value * 0.25, next.cashBalanceCny(s), 1e-6)
    }

    // ===== 3. 股票部分卖出：加权平均成本拆成本 =====

    @Test
    fun stockPartialSaleUsesWeightedAverageCost() {
        val base = stock(shares = 1000.0, price = 120.0, cost = 100_000.0)
            .withTopUpLot(AssetLot(date = "2026-12-16", amount = 75_000.0, shares = 500.0, price = 150.0))
        // 持仓 1500 股，总成本 175,000，均价 116.6667
        val (next, sale) = dataOf(base).withSale(base.id, 500.0, 130.0, s, today)!!
        assertEquals("回款 = 500 × 130", 65_000.0, sale.proceedsCny, 0.5)
        assertEquals("成本 = 500 × 均价", 500.0 * (175_000.0 / 1500.0), sale.costCny, 0.5)
        assertEquals("盈亏 = 回款 − 成本", 65_000.0 - 58_333.33, sale.pnlCny, 1.0)
        val rem = sale.remaining!!
        assertEquals(1000.0, rem.shares, 1e-6)
        assertEquals(175_000.0 * 2 / 3.0, rem.amount, 0.5)
        assertEquals("加仓凭据等比缩（股数）", 500.0 * 2 / 3.0, rem.lots[0].shares, 1e-6)
        assertEquals("加仓凭据等比缩（金额）", 75_000.0 * 2 / 3.0, rem.lots[0].amount, 1e-6)
        assertEquals("购入价不动", 150.0, rem.lots[0].price, 0.0)
        assertEquals("买入日期不动", "2026-12-16", rem.lots[0].date)
        assertEquals("持仓还在", 1, next.entries.count { it.id == base.id })
        assertEquals(65_000.0, next.cashBalanceCny(s), 0.5)
        assertEquals("剩余市值 + 活期 = 原市值 + 溢价卖出多赚的 5000",
            base.shares * base.pricePerShare + 500.0 * (130.0 - 120.0),
            rem.shares * rem.pricePerShare + next.cashBalanceCny(s), 1.0)
    }

    // ===== 4. 输入拦截 =====

    @Test
    fun badQuantitiesAreRejectedWithChineseReasons() {
        val f = fund()
        val value = f.redeemableRaw(s, today)
        assertTrue(f.saleQtyProblem(0.0, null, s, today)!!.contains("大于 0"))
        assertTrue(f.saleQtyProblem(-5.0, null, s, today)!!.contains("大于 0"))
        assertTrue(f.saleQtyProblem(value * 2, null, s, today)!!.contains("超过当前本息"))
        // 刚起息一天也能减：qty 100 远小于本息，合法
        assertNull(f.saleQtyProblem(100.0, null, s, LocalDate.of(2026, 1, 2)))

        val st = stock()
        assertTrue(st.saleQtyProblem(2000.0, 100.0, s, today)!!.contains("超过持仓"))
        assertNotNull(st.saleQtyProblem(500.0, null, s, today))
        assertNull(st.saleQtyProblem(500.0, 100.0, s, today))

        // 活期账户自己不能减
        val pocket = AssetEntry(
            categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = 5_000.0,
            interestMode = InterestMode.NONE
        )
        assertNotNull(pocket.saleQtyProblem(100.0, null, s, today))

        // 汇率填 0 的外币理财拦下来
        val us = fund(currency = Currency.USD)
        val zeroFx = Settings(usdToCny = 0.0)
        assertTrue(us.saleQtyProblem(100.0, null, zeroFx, today)!!.contains("汇率"))

        // 落库层同样拦住，什么都不改
        val d = dataOf(f)
        assertNull(d.withSale(f.id, value * 2, null, s, today))
        assertEquals(d, d.withSale(f.id, value * 2, null, s, today) ?: d)
    }

    // ===== 5. 预览与落库同源 =====

    @Test
    fun previewMatchesWhatSaleApplies() {
        val f = fund(rate = 3.0, mode = InterestMode.COMPOUND)
            .withTopUpLot(AssetLot(date = "2026-07-01", amount = 5_000.0))
        val qty = f.redeemableRaw(s, today) * 0.4
        val pv = f.salePreview(qty, null, s, today)!!
        val (next, sale) = dataOf(f).withSale(f.id, qty, null, s, today)!!
        assertEquals(pv.proceedsCny, sale.proceedsCny, 1e-9)
        assertEquals(pv.costCny, sale.costCny, 1e-9)
        assertEquals(pv.partial, sale.partial)
        assertEquals(pv.remaining!!.amount, sale.remaining!!.amount, 1e-9)
        assertEquals("预览的剩余仓位就是落库后的仓位",
            pv.remaining!!.currentValueCny(s, today), sale.remaining!!.currentValueCny(s, today), 1e-9)
        assertEquals(next.entries.first { it.id == f.id }.amount, sale.remaining!!.amount, 1e-9)
    }

    // ===== 6. 无锚点 / 不计息条目的减仓 =====

    @Test
    fun nonAccruingEntriesReduceByPrincipalShare() {
        val f = fund(rate = 5.0, start = "") // 有利率但没有存入日 / 创建时间 → 不参与累加，价值 = 本金
        val (next, sale) = dataOf(f).withSale(f.id, f.amount / 2.0, null, s, today)!!
        assertEquals(5_000.0, sale.remaining!!.amount, 1e-6)
        assertEquals(5_000.0, sale.proceedsCny, 1e-6)
        assertEquals("没起息的条目减仓没有收益部分", 0.0, sale.pnlCny, 1e-6)
        assertEquals(5_000.0, next.cashBalanceCny(s), 1e-6)
    }

    @Test
    fun foreignCurrencyRedeemConvertsAtConfiguredRate() {
        val us = fund(amount = 1_000.0, currency = Currency.USD)
        val value = us.redeemableRaw(s, today)
        val d = dataOf(us)
        val (next, sale) = d.withSale(us.id, value / 2.0, null, s, today)!!
        assertEquals(value / 2.0 * 7.0, sale.proceedsCny, 1e-6)
        val cash = next.cashAccount()!!
        assertEquals("折人民币后按活期币种入账（CNY 活期 = 原样人民币）",
            value / 2.0 * 7.0, cash.amount, 1e-6)
    }

    // ===== 7. redeemableRaw 口径 =====

    @Test
    fun redeemableRawMirrorsTheDisplayValue() {
        val f = fund(rate = 3.0, mode = InterestMode.COMPOUND)
        assertEquals(f.accruedValueRaw(today), f.redeemableRaw(s, today), 1e-9)
        val st = stock()
        assertEquals(st.shares * st.pricePerShare, st.redeemableRaw(s, today), 1e-9)
        val days = ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt()
        assertTrue("持有越久可赎回越多", days > 300)
    }
}