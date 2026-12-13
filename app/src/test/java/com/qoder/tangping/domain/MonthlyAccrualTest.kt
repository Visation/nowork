package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import com.qoder.tangping.data.withCreatedAtFilled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v4.1：资产展示值按月累加（工单 #10004）。
 *
 * 全是纯函数 + 固定日期，没有一处读系统时钟；`today` 一律显式注入。
 * 覆盖：累加日（次月同日 / 短月 / 创建次月 1 号 / 当天计入 / 只算到今天）、三种计息方式的逐期滚存、
 * 回溯补算、到期停投与无限期、股票不参与、总额与类目合计同源、精度与掩码留在展示层、
 * 旧 JSON 兼容与创建时间补记。
 */
class MonthlyAccrualTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun dep(
        amount: Double = 10_000.0,
        rate: Double = 0.0,
        mode: InterestMode = InterestMode.NONE,
        start: String = "",
        created: String = "",
        years: Double = 0.0,
        monthlyAdd: Double = 1_000.0,
        currency: Currency = Currency.CNY,
        categoryId: String = Builtins.BANK
    ) = AssetEntry(
        categoryId = categoryId, name = "测试账户", currency = currency, amount = amount,
        annualRate = rate, years = years, interestMode = mode, monthlyAdd = monthlyAdd,
        startDate = start, createdAt = created
    )

    private fun data(vararg e: AssetEntry) = AppData(settings = s, entries = e.toList())

    // ===== 1. 累加日 =====

    /** AC1：没填存入时间 → 创建次月 1 号开始累加，累加日当天就计入 */
    @Test
    fun accrualStartsOnTheFirstOfTheMonthAfterCreationAndCountsThatDay() {
        val e = dep(created = "2026-01-15")
        assertEquals("1 月里还是本金", 10_000.0, e.currentValueCny(s, LocalDate.of(2026, 1, 31)), 1e-9)
        assertEquals("2 月 1 日当天计入", 11_000.0, e.currentValueCny(s, LocalDate.of(2026, 2, 1)), 1e-9)
        assertEquals("2 月 28 日还是这一档", 11_000.0, e.currentValueCny(s, LocalDate.of(2026, 2, 28)), 1e-9)
        assertEquals("3 月 1 日再上一档", 12_000.0, e.currentValueCny(s, LocalDate.of(2026, 3, 1)), 1e-9)
        assertEquals("只算到今天：明天那一期不算", 1, e.accrualPeriods(LocalDate.of(2026, 2, 28)))
        assertEquals(2, e.accrualPeriods(LocalDate.of(2026, 3, 1)))
        // 第一个累加日就是创建次月 1 号
        assertEquals(LocalDate.of(2026, 2, 1), e.accrualDateAt(1))
    }

    /** AC2：存入日 31 号 → 短月取当月最后一天，下个月又回到 31 号 */
    @Test
    fun shortMonthsClampToTheLastDayAndComeBackToTheAnchorDay() {
        val e = dep(start = "2026-01-31")
        assertEquals(LocalDate.of(2026, 2, 28), e.accrualDateAt(1))
        assertEquals(LocalDate.of(2026, 3, 31), e.accrualDateAt(2))
        assertEquals(LocalDate.of(2026, 4, 30), e.accrualDateAt(3))
        // 闰年 2 月有 29 号
        assertEquals(LocalDate.of(2024, 2, 29), dep(start = "2024-01-31").accrualDateAt(1))
        // 30 号存的：2 月同样落到 28 号，3 月回到 30 号
        val d30 = dep(start = "2026-01-30")
        assertEquals(LocalDate.of(2026, 2, 28), d30.accrualDateAt(1))
        assertEquals(LocalDate.of(2026, 3, 30), d30.accrualDateAt(2))
        // 起始月不加：存入当天 0 期
        assertEquals(0, e.accrualPeriods(LocalDate.of(2026, 1, 31)))
        assertEquals(1, e.accrualPeriods(LocalDate.of(2026, 2, 28)))
    }

    @Test
    fun futureDepositsAndUndatedEntriesNeverAccrue() {
        // 存入日还没到
        assertEquals(0, dep(start = "2026-12-31").accrualPeriods(LocalDate.of(2026, 11, 20)))
        // 存入日与创建时间都没有：不猜日期，当前值仍是本金
        val undated = dep()
        assertNull(undated.accrualDateAt(1))
        assertEquals(0, undated.accrualPeriods(LocalDate.of(2027, 1, 1)))
        assertEquals(10_000.0, undated.currentValueCny(s, LocalDate.of(2027, 1, 1)), 0.0)
        assertEquals("没参与累加的条目与 v4.0 逐位相同",
            undated.valueCny(s), undated.currentValueCny(s, LocalDate.of(2027, 1, 1)), 0.0)
        // 每月新增 ≤ 0 不参与
        assertFalse(dep(monthlyAdd = 0.0, start = "2026-01-01").accruesMonthly())
        assertEquals(0, dep(monthlyAdd = -100.0, start = "2026-01-01").accrualPeriods(LocalDate.of(2026, 6, 1)))
    }

    // ===== 2. 每期滚存 =====

    /** AC3：复利 V_n = V_{n-1} × (1 + r) + A，r = 年利率 ÷ 100 ÷ 12 */
    @Test
    fun compoundInterestRollsTheWholeBalanceForwardEachPeriod() {
        val e = dep(amount = 10_000.0, rate = 3.0, mode = InterestMode.COMPOUND, start = "2026-01-01")
        val r = 0.03 / 12.0
        val first = 10_000.0 * (1.0 + r) + 1_000.0
        assertEquals("首期 = 本金 ×（1 + 年利率 ÷ 12）+ 每月新增",
            first, e.accruedValueRaw(LocalDate.of(2026, 2, 1)), 1e-9)
        val second = first * (1.0 + r) + 1_000.0
        assertEquals(second, e.accruedValueRaw(LocalDate.of(2026, 3, 1)), 1e-9)
        assertEquals(second * (1.0 + r) + 1_000.0, e.accruedValueRaw(LocalDate.of(2026, 4, 1)), 1e-9)
    }

    /** AC4：单利计息基数 = 本金 + n × 每月新增，**不含累计利息**，利息不滚进下期 */
    @Test
    fun simpleInterestBaseNeverIncludesAccruedInterest() {
        val e = dep(amount = 10_000.0, rate = 3.65, mode = InterestMode.SIMPLE, start = "2026-01-01")
        // v4.1.3：单利按日计提（r/365），每笔新增自其累加日起计天；基数不含累计利息
        val anchor = LocalDate.of(2026, 1, 1)
        val rd = 3.65 / 100.0 / 365.0
        for (n in 1..12) {
            val today = anchor.plusMonths(n.toLong())
            val days = java.time.temporal.ChronoUnit.DAYS.between(anchor, today).toInt()
            var addDays = 0L
            for (k in 1..n) {
                addDays += days - java.time.temporal.ChronoUnit.DAYS.between(anchor, e.accrualDateAt(k)!!).toInt() + 1
            }
            val base = 10_000.0 + n * 1_000.0
            val interest = rd * (10_000.0 * days + 1_000.0 * addDays)
            assertEquals("第 $n 期：基数 + 按日累计利息", base + interest,
                e.accruedValueRaw(today), 1e-9)
        }
        // 利息要是滚进了基数，就该长成复利那个数
        val compound = dep(amount = 10_000.0, rate = 3.65, mode = InterestMode.COMPOUND, start = "2026-01-01")
        assertTrue(e.accruedValueRaw(LocalDate.of(2027, 1, 1)) <
                compound.accruedValueRaw(LocalDate.of(2027, 1, 1)))
    }

    /** AC5：不计息、或年利率为 0 → 只加每月新增 */
    @Test
    fun noInterestOrZeroRateOnlyAddsTheMonthlyAmount() {
        val none = dep(amount = 10_000.0, rate = 3.0, mode = InterestMode.NONE, start = "2026-01-01")
        val zero = dep(amount = 10_000.0, rate = 0.0, mode = InterestMode.SIMPLE, start = "2026-01-01")
        assertEquals(13_000.0, none.accruedValueRaw(LocalDate.of(2026, 4, 1)), 1e-9)
        assertEquals(13_000.0, zero.accruedValueRaw(LocalDate.of(2026, 4, 1)), 1e-9)
    }

    /** AC7：累加日已经过去的月份一次性补算到今天 */
    @Test
    fun pastMonthsAreBackfilledInOneGo() {
        val e = dep(created = "2026-08-15")
        // 9/1、10/1、11/1 三期
        assertEquals(3, e.accrualPeriods(LocalDate.of(2026, 11, 20)))
        assertEquals(13_000.0, e.accruedValueRaw(LocalDate.of(2026, 11, 20)), 1e-9)
        // 逐期算出来的必须和一次性补算的完全一致
        var v = 10_000.0
        for (i in 1..3) v += 1_000.0
        assertEquals(v, e.accruedValueRaw(LocalDate.of(2026, 11, 20)), 0.0)
    }

    // ===== 3. 期限与到期 =====

    /** AC8：到期后余额不再变化；没填期限（years = 0）一直累加 */
    @Test
    fun accrualStopsAtMaturityAndRunsForeverWithoutATerm() {
        val dated = dep(start = "2026-01-01", years = 1.0)     // 2027-01-01 到期
        assertEquals(12, dated.accrualPeriods(LocalDate.of(2027, 1, 1)))
        assertEquals("到期日当天那一期照算", 22_000.0, dated.accruedValueRaw(LocalDate.of(2027, 1, 1)), 1e-9)
        assertEquals("到期后一分不再变", 22_000.0, dated.accruedValueRaw(LocalDate.of(2027, 6, 1)), 1e-9)
        assertEquals(12, dated.accrualPeriods(LocalDate.of(2030, 1, 1)))

        val forever = dep(start = "2026-01-01", years = 0.0)
        assertNull("没填期限 → 没有到期日", forever.maturityDate())
        assertEquals(48, forever.accrualPeriods(LocalDate.of(2030, 1, 1)))
        assertEquals(58_000.0, forever.accruedValueRaw(LocalDate.of(2030, 1, 1)), 1e-9)
        // 无限期条目的到期预估就是当前值（没有剩余期限可滚）
        assertEquals(58_000.0, forever.maturityCny(s, LocalDate.of(2030, 1, 1)), 1e-9)
    }

    /** 到期预估 = 当前值 + 剩余月份，不把已经累加进去的钱再数一遍 */
    @Test
    fun maturityEstimateStartsFromTheAccruedValueNotThePrincipal() {
        val e = dep(amount = 100_000.0, rate = 0.0, mode = InterestMode.NONE, start = "2026-06-01", years = 3.0)
        val today = LocalDate.of(2026, 11, 20)
        val accrued = e.accruedValueRaw(today)
        assertEquals(105_000.0, accrued, 1e-9)
        assertEquals(accrued + 1_000.0 * e.monthsToMaturity(today), e.maturityCny(s, today), 0.5)
        assertTrue("比从本金硬滚整段期限低", e.maturityCny(s, today) < e.maturityCny(s))
    }

    // ===== 4. 股票与范围 =====

    /** AC6：股票不参与累加，维持 股数 × 现价 */
    @Test
    fun stockEntriesKeepMarketValue() {
        val stock = AssetEntry(
            categoryId = Builtins.STOCK, name = "某A股", shares = 1_000.0, pricePerShare = 12.5,
            amount = 10_000.0, monthlyAdd = 1_000.0, startDate = "2026-01-01", createdAt = "2026-01-01"
        )
        assertFalse(stock.accruesMonthly())
        assertEquals(0, stock.accrualPeriods(LocalDate.of(2026, 11, 20)))
        assertEquals(12_500.0, stock.currentValueCny(s, LocalDate.of(2026, 11, 20)), 0.0)
        assertEquals(stock.valueCny(s), stock.currentValueCny(s, LocalDate.of(2026, 11, 20)), 0.0)
    }

    @Test
    fun everyNonStockCategoryParticipates() {
        val today = LocalDate.of(2026, 4, 1)
        listOf(Builtins.BANK, Builtins.ALIPAY, Builtins.PENSION, Builtins.HOUSING, "custom-1").forEach { cat ->
            val e = dep(categoryId = cat, start = "2026-01-01")
            assertTrue("$cat 应该参与累加", e.accruesMonthly())
            assertEquals("$cat 三期", 13_000.0, e.currentValueCny(s, today), 1e-9)
        }
    }

    // ===== 5. 总额、类目合计、汇率、精度 =====

    /** AC9：总额 = 各条目展示值之和，类目合计同源 */
    @Test
    fun totalsAreTheSumOfTheDisplayedValues() {
        val today = LocalDate.of(2026, 11, 20)
        val bank = dep(amount = 10_000.0, start = "2026-06-01")
        val alipay = dep(amount = 20_000.0, rate = 3.0, mode = InterestMode.COMPOUND,
            created = "2026-09-10", categoryId = Builtins.ALIPAY)
        val stock = AssetEntry(
            categoryId = Builtins.STOCK, name = "某A股", shares = 1_000.0, pricePerShare = 12.5, amount = 9_000.0
        )
        val d = data(bank, alipay, stock).let { it.copy(settings = it.settings.copy(customTarget = 1_000_000.0)) }
        val expected = bank.currentValueCny(s, today) + alipay.currentValueCny(s, today) +
                stock.currentValueCny(s, today)
        assertEquals(expected, computePlan(d, today).totalNow, 1e-9)
        assertEquals("类目合计之和也是同一个数",
            expected, categoryTotals(d, today).sumOf { it.second }, 1e-9)
        assertEquals("进度按同一个总额算", expected / computePlan(d, today).target,
            computePlan(d, today).progress, 1e-9)
    }

    /** AC11：展示值只算不写回本金；外币先按原币累加再折汇率 */
    @Test
    fun principalIsNeverWrittenBackAndForeignCurrencyConvertsAfterAccrual() {
        val usd = dep(amount = 1_000.0, currency = Currency.USD, start = "2026-01-01")
        val today = LocalDate.of(2026, 4, 1)
        assertEquals(4_000.0, usd.accruedValueRaw(today), 1e-9)
        assertEquals(4_000.0 * 7.0, usd.currentValueCny(s, today), 1e-9)
        // 本金 / 成本口径一分不变
        assertEquals(1_000.0, usd.amount, 0.0)
        assertEquals(7_000.0, usd.valueCny(s), 1e-9)
        assertEquals(7_000.0, usd.costCny(s), 1e-9)
    }

    /** AC10：计算层逐期不舍入（舍入只落在 ui/Format.kt） */
    @Test
    fun accrualKeepsFullPrecisionAllTheWay() {
        val e = dep(amount = 10_000.0, rate = 3.65, mode = InterestMode.COMPOUND, start = "2026-01-01")
        val today = LocalDate.of(2027, 1, 1)
        val r = 3.65 / 100.0 / 12.0
        var v = 10_000.0
        repeat(12) { v = v * (1.0 + r) + 1_000.0 }
        assertEquals(v, e.accruedValueRaw(today), 0.0)
        // 要是每期都先舍到三位小数，结果就不会等于全精度这一版
        var rounded = 10_000.0
        repeat(12) { rounded = Math.round((rounded * (1.0 + r) + 1_000.0) * 1000.0) / 1000.0 }
        assertTrue("逐期舍入会丢精度", Math.abs(v - rounded) > 0.0)
    }

    // ===== 6. 数据与迁移 =====

    /** AC12：旧 JSON 没有 createdAt → 读进来是空串，条目不参与累加（数字一分不变） */
    @Test
    fun oldJsonWithoutCreatedAtReadsAsBlankAndAccruesNothing() {
        val old = """
            {"settings":{"usdToCny":7.0,"hkdToCny":0.9},
             "entries":[{"id":"e1","categoryId":"${Builtins.BANK}","name":"定期","amount":100000.0,
                         "annualRate":3.0,"years":3.0,"interestMode":"SIMPLE","monthlyAdd":1000.0}]}
        """.trimIndent()
        val d = Store.decode(old)!!
        val e = d.entries.single()
        assertEquals("", e.createdAt)
        assertEquals(0, e.accrualPeriods(LocalDate.of(2027, 1, 1)))
        assertEquals(e.valueCny(d.settings), e.currentValueCny(d.settings, LocalDate.of(2027, 1, 1)), 0.0)
        // 备份往返：写出去再读回来，字段原样保留
        val back = Store.decode(Store.encode(d))!!
        assertEquals("", back.entries.single().createdAt)
    }

    /** AC12：补记只填空串；备份里已经带了的创建时间原样保留（导入不漂移） */
    @Test
    fun createdAtBackfillOnlyFillsBlanks() {
        val d = data(
            dep(created = "2026-03-01"),
            dep(created = "")
        )
        val filled = d.withCreatedAtFilled("2026-11-20")
        assertEquals("2026-03-01", filled.entries[0].createdAt)
        assertEquals("2026-11-20", filled.entries[1].createdAt)
        // 再补一次也不改：写回文件之后不再随后续保存漂移
        val again = filled.withCreatedAtFilled("2026-12-31")
        assertEquals("2026-03-01", again.entries[0].createdAt)
        assertEquals("2026-11-20", again.entries[1].createdAt)
        // 备份带上新字段
        val back = Store.decode(Store.encode(filled))!!
        assertEquals(listOf("2026-03-01", "2026-11-20"), back.entries.map { it.createdAt })
    }
}
