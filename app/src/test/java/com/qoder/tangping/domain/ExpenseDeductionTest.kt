package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.pow

/**
 * v4.4：支出挂资金来源，按周期真实滚扣资金池。
 *
 * 锁住工单口径：扣减当日先把池子连本带息滚到当天再出账，剩下的钱从扣减日的新余额继续滚
 * （不从最初存入时间倒算）；循环 + 一次性都自动滚扣；默认不挂池 = 账本一个数字不变；
 * 扣穿允许负数。全是纯函数 + 固定日期。
 */
class ExpenseDeductionTest {

    private val today = LocalDate.of(2026, 12, 16)
    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9, currentAge = 30)

    private fun fund(
        amount: Double = 10_000.0,
        rate: Double = 0.0,
        mode: InterestMode = InterestMode.NONE,
        start: String = "2026-01-01",
        currency: Currency = Currency.CNY,
        categoryId: String = Builtins.ALIPAY,
        id: String = "pool1"
    ) = AssetEntry(
        id = id, categoryId = categoryId, name = "测试池", currency = currency, amount = amount,
        annualRate = rate, interestMode = mode, startDate = start
    )

    private fun outgo(
        amount: Double,
        cycle: FlowCycle = FlowCycle.MONTHLY,
        poolId: String = "pool1",
        start: String = "2026-10-01",
        startAge: Int = 0,
        endAge: Int = 0
    ) = CashFlowItem(
        name = "房租", monthlyAmount = amount, isIncome = false,
        cycle = cycle, sourceEntryId = poolId, deductStart = start,
        startAge = startAge, endAge = endAge
    )

    private fun dataOf(f: AssetEntry, vararg flows: CashFlowItem) =
        AppData(settings = s, entries = listOf(f), cashFlows = flows.toList())

    // ===== 1. 排期 =====

    @Test
    fun schedulesComeFromRealDatesOnly() {
        val f = fund()
        // 没定扣款起始日 = 一笔不扣（哪怕挂了池）
        val noDate = outgo(1000.0, start = "")
        assertTrue(AppData(settings = s, entries = listOf(f), cashFlows = listOf(noDate))
            .poolDeductions(f.id, today).isEmpty())
        // 每月：10-01 / 11-01 / 12-01（12-16 还没到下一期）
        val d = dataOf(f, outgo(1000.0))
        assertEquals(listOf(
            LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1)
        ), d.poolDeductions(f.id, today).map { it.first })
        // 每季：季季一笔
        val q = dataOf(f, outgo(3000.0, FlowCycle.QUARTERLY, start = "2026-01-15"))
        assertEquals(4, q.poolDeductions(f.id, today).size)
        // 每年：两个周年
        val y = dataOf(f, outgo(12_000.0, FlowCycle.YEARLY, start = "2025-03-10"))
        assertEquals(listOf(LocalDate.of(2025, 3, 10), LocalDate.of(2026, 3, 10)),
            y.poolDeductions(f.id, today).map { it.first })
        // 一次性：只在起始日扣一笔；未来日期一笔不扣
        val once = dataOf(f, outgo(5000.0, FlowCycle.ONCE, start = "2026-05-05"))
        assertEquals(1, once.poolDeductions(f.id, today).size)
        val future = dataOf(f, outgo(5000.0, FlowCycle.ONCE, start = "2027-05-05"))
        assertTrue(future.poolDeductions(f.id, today).isEmpty())
    }

    @Test
    fun ageGateBoundsTheRealRollout() {
        val f = fund()
        // startAge 31：今天的估岁 30，2026 年的发生日都还没到 31 岁 → 一笔不扣
        val later = outgo(1000.0, start = "2026-01-01", startAge = 31)
        assertTrue(dataOf(f, later).poolDeductions(f.id, today).isEmpty())
        // endAge 29：30 + floorDiv(距今月数, 12) 超过 29 的那年起不再扣 —— 最后一笔落在 2026-11-01
        val ended = outgo(1000.0, start = "2024-01-01", endAge = 29)
        val dates = dataOf(f, ended).poolDeductions(f.id, today).map { it.first }
        assertEquals(LocalDate.of(2024, 1, 1), dates.first())
        assertEquals(LocalDate.of(2026, 11, 1), dates.last())
        assertEquals(35, dates.size)
    }

    // ===== 2. 不计息池：只减钱 =====

    @Test
    fun zeroInterestPoolJustShrinks() {
        val f = fund(amount = 50_000.0)
        val d = dataOf(f, outgo(3000.0))
        assertEquals(41_000.0, f.currentValueCnyDeducted(d, today, today), 1e-6)
        val (n, sum) = d.deductedSoFar(f.id, today)
        assertEquals(3, n)
        assertEquals(9000.0, sum, 1e-6)
        // 没挂池的老条目：逐分不变
        val plain = fund(amount = 50_000.0, id = "other")
        val d2 = AppData(settings = s, entries = listOf(plain), cashFlows = listOf(outgo(3000.0, poolId = "pool1")))
        assertEquals(50_000.0, plain.currentValueCnyDeducted(d2, today, today), 1e-9)
    }

    @Test
    fun overdraftStaysNegativeAndIsVisible() {
        val f = fund(amount = 3000.0)
        val d = dataOf(f, outgo(2000.0))
        assertEquals("扣穿不截断", -3000.0, f.currentValueCnyDeducted(d, today, today), 1e-6)
        val (n, sum) = d.deductedSoFar(f.id, today)
        assertEquals(3, n)
        assertEquals(6000.0, sum, 1e-6)
        assertNull("负余额清不了仓（赎回 ≤ 0 没意义）", d.withLiquidationAt(f.id, null, s, today))
    }

    // ===== 3. 计息池：扣减当日结息、剩余从新余额续滚 =====

    @Test
    fun simpleInterestPoolDeductsProportionallyAtEachDate() {
        // 单利 3.65%（每天万分之一），10-01 起每月扣 1027.3（当期本息的 10%）
        val f = fund(rate = 3.65, mode = InterestMode.SIMPLE)
        val d = dataOf(f, outgo(1027.3))
        // 手工独立滚一遍：Jan1→Oct1 273 天利息 273 → v 10273 → 扣 1027.3 → keep 0.9
        // Oct1→Nov1: 本 9000 + 息 245.7 + 9000×0.0001×31 = 27.9 → v 9273.6 → 扣 1027.3
        // 逐步照 [valueAfterDeductionsRaw] 断言：与显式分段计算一致
        var base = 10_000.0
        var interest = 0.0
        var cursor = LocalDate.of(2026, 1, 1)
        for (k in 0..2) {
            val dt = LocalDate.of(2026, 10 + k, 1)
            interest += base * 0.0365 / 365.0 * ChronoUnit.DAYS.between(cursor, dt)
            val v = base + interest
            val keep = (v - 1027.3) / v
            base *= keep
            interest *= keep
            cursor = dt
        }
        interest += base * 0.0365 / 365.0 * ChronoUnit.DAYS.between(cursor, today)
        assertEquals(base + interest, f.valueAfterDeductionsRaw(d, today, today), 1e-6)
        assertTrue("剩余继续按日计提（比整段倒算小）", f.valueAfterDeductionsRaw(d, today, today) < 10_000.0 + 349 * 0.365)
    }

    @Test
    fun compoundPoolGrowsFromThePostDeductionBalance() {
        val f = fund(rate = 3.0, mode = InterestMode.COMPOUND)
        val d = dataOf(f, outgo(1000.0))
        var v = 10_000.0
        var cursor = LocalDate.of(2026, 1, 1)
        for (dt in listOf(
            LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1)
        )) {
            v *= (1.03).pow(ChronoUnit.DAYS.between(cursor, dt) / 365.0)
            v -= 1000.0
            cursor = dt
        }
        v *= (1.03).pow(ChronoUnit.DAYS.between(cursor, today) / 365.0)
        assertEquals(v, f.valueAfterDeductionsRaw(d, today, today), 1e-6)
        // 与「整段滚满再减 6000…」式的错误倒算不同（扣走的钱不该继续生息到月末之后）
        val wrong = 10_000.0 * 1.03.pow(ChronoUnit.DAYS.between(cursor.minusMonths(3), today) / 365.0) - 3000.0
        assertTrue(kotlin.math.abs(v - wrong) > 1.0)
    }

    // ===== 4. 外币池按配置汇率折算扣款 =====

    @Test
    fun foreignPoolConvertsCnyExpense() {
        val f = fund(amount = 1000.0, currency = Currency.USD)
        val d = dataOf(f, outgo(700.0, start = "2026-11-01"))
        assertEquals(800.0, f.valueAfterDeductionsRaw(d, today, today), 1e-6)
        assertEquals(5600.0, f.currentValueCnyDeducted(d, today, today), 1e-6)
        // 汇率填 0：折不出来，跳过（但界面上要看得见这个落空）
        val zero = AppData(settings = s.copy(usdToCny = 0.0), entries = listOf(f), cashFlows = listOf(outgo(700.0)))
        assertTrue(zero.poolDeductions(f.id, today).isEmpty())
        assertTrue(zero.hasSkippedPoolDeductions(f.id))
    }

    // ===== 5. 全站同一口径 =====

    @Test
    fun planLiquidationAndPreviewAllFollowTheDeductedChain() {
        val f = fund(rate = 3.65, mode = InterestMode.SIMPLE)
        val d = dataOf(f, outgo(1000.0))
        val plan = computePlan(d, today)
        assertEquals(d.totalCnyDeducted(today), plan.totalNow, 1e-6)
        assertTrue("总额确实变小了",
            plan.totalNow < f.amount + f.interestPortionRaw(today))
        // 清仓按扣减后的余额回款
        val (next, liq) = d.withLiquidationAt(f.id, null, s, today)!!
        assertEquals(f.currentValueCnyDeducted(d, today, today), liq.proceedsCny, 1e-6)
        assertEquals(liq.proceedsCny, next.cashBalanceCny(s), 1e-6)
        // 到期预览从扣减后的基数续滚（没挂池的条目与旧式逐分相同）
        val plain = fund(id = "p2")
        val pd = AppData(settings = s, entries = listOf(plain))
        assertEquals(plain.maturityCny(s, today), pd.maturityCnyDeducted(plain, today), 1e-9)
        val fDue = fund(amount = 10_000.0, rate = 3.65, mode = InterestMode.SIMPLE, categoryId = Builtins.BANK)
            .copy(years = 1.0, id = "pool1")
        val dd = dataOf(fDue, outgo(1000.0))
        assertTrue("到期预览 ≤ 无扣减预览",
            dd.maturityCnyDeducted(fDue, today) < fDue.maturityCny(s, today))
    }

    @Test
    fun partialSaleAfterDeductionsUsesDeductedValue() {
        val f = fund(amount = 50_000.0)
        val d = dataOf(f, outgo(3000.0))
        val value = d.redeemableRawFor(f, s, today)
        assertEquals(41_000.0, value, 1e-6)
        // 赎一半：按扣减后余额的一半
        val (next, sale) = d.withSale(f.id, value / 2.0, null, s, today)!!
        assertTrue(sale.partial)
        assertEquals(20_500.0, sale.proceedsCny, 1e-6)
        assertEquals(25_000.0, sale.remaining!!.amount, 1e-6)
        // 池子继续挂支出滚扣：扣款日程不受减仓影响（同 id 同池）
        assertEquals(3, next.poolDeductions(f.id, today).size)
        // 超过扣减后余额的赎回被拦住
        assertNotNullProblem(d, f, value + 1.0)
    }

    private fun assertNotNullProblem(d: AppData, f: AssetEntry, qty: Double) {
        val problem = d.saleQtyProblemFor(f, qty, null, s, today)
        assertTrue(problem != null && problem.contains("超过当前本息"))
        assertNull(d.withSale(f.id, qty, null, s, today))
    }

    // ===== 6. 区间收益不再把扣减算成亏损 =====

    @Test
    fun deductionIsNotReportedAsPeriodLoss() {
        // 12-01 存入 10000，单利 3.65%，12-01 起每月扣 1000
        val f = fund(amount = 10_000.0, rate = 3.65, mode = InterestMode.SIMPLE, start = "2026-12-01")
        val d = dataOf(f, outgo(1000.0, start = "2026-12-01"))
        val g = f.periodGain(GainPeriod.MONTH, d, today)!!
        // 剩余本金 9000 × 万分之一 × 15 天（12-01 扣款后）≈ 13.5，绝不是 −998.5
        assertEquals(9000.0 * 0.0001 * 15.0, g.amountCny, 1e-6)
        val base = f.periodBaseCny(GainPeriod.MONTH, d, today)!!
        assertEquals(9000.0, base, 1e-6)
    }

    @Test
    fun incomeAndUnlinkedFlowsNeverDeduct() {
        val f = fund(amount = 20_000.0)
        val income = CashFlowItem(
            name = "稿酬", monthlyAmount = 500.0, isIncome = true,
            sourceEntryId = f.id, deductStart = "2026-10-01"
        )
        val other = outgo(1000.0, poolId = "no-such-pool")
        val d = AppData(settings = s, entries = listOf(f), cashFlows = listOf(income, other))
        assertEquals(20_000.0, f.currentValueCnyDeducted(d, today, today), 1e-9)
        assertFalse(f.hasDeductionsOn(d, today, today))
        // 股票池不挂支出
        val st = AssetEntry(
            id = "stk", categoryId = Builtins.STOCK, name = "茅台",
            amount = 100_000.0, shares = 1000.0, pricePerShare = 120.0
        )
        assertFalse(st.canBeExpensePool())
        val ds = AppData(settings = s, entries = listOf(st),
            cashFlows = listOf(outgo(1000.0, poolId = "stk")))
        assertTrue(ds.poolDeductions("stk", today).isEmpty())
    }
}