package com.qoder.tangping.domain

import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v4.1.1（工单 #10004 返工）：到期本息预览必须与需求 §4.2 的按月滚存模型同一条链 ——
 * 「预览总金额 = 复利总金额 + 每月新增金额」：从**当前值**继续逐月 V = V×(1+rm) + A，
 * 而不是本金按年复利 + 新增按月年金的混合式。
 *
 * 期望值全部用独立逐月递推算出（不依赖被测闭式），固定日期、不读系统时钟。
 * 日期特意选成剩余天数 = 487 = 16 × 30.4375，使 monthsToMaturity 恰为整数 16，
 * 递推与闭式可以逐分对齐（零头月另有插值区间用例）。
 */
class PreviewMaturityTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun entry(
        rate: Double,
        mode: InterestMode,
        start: String = "2025-03-02",
        years: Double = 3.0,
        amount: Double = 100_000.0,
        add: Double = 1_000.0
    ) = AssetEntry(
        categoryId = Builtins.BANK, name = "预览链", currency = Currency.CNY, amount = amount,
        annualRate = rate, years = years, interestMode = mode, monthlyAdd = add, startDate = start
    )

    /** 独立递推：从本金滚 n 期（每月 V×(1+rm)+A），返回第 n 期后的余额 */
    private fun rollCompound(amount: Double, rate: Double, add: Double, n: Int): Double {
        val rm = rate / 100.0 / 12.0
        var v = amount
        repeat(n) { v = v * (1 + rm) + add }
        return v
    }

    /** 独立递推：单利，基数只加 A 不滚利息，利息逐月计提累加 */
    private fun rollSimple(amount: Double, rate: Double, add: Double, n: Int): Double {
        val rm = rate / 100.0 / 12.0
        var b = amount
        var i = 0.0
        repeat(n) {
            i += b * rm
            b += add
        }
        return b + i
    }

    @Test
    fun compoundPreviewContinuesTheMonthlyRecurrenceFromTheAccruedValue() {
        val e = entry(rate = 3.65, mode = InterestMode.COMPOUND)
        val today = LocalDate.of(2026, 11, 1)   // 已累加 19 期（2025-04-02 … 2026-10-02），剩 487 天 = 16 个月整
        assertEquals(19, e.accrualPeriods(today))
        assertEquals(16.0, e.monthsToMaturity(today), 1e-9)
        val base = rollCompound(100_000.0, 3.65, 1_000.0, 19)
        val expected = rollCompound(base, 3.65, 1_000.0, 16)
        assertEquals("预览 = 当前值继续逐月复利 + 每月新增", expected, e.maturityCny(s, today), 1e-6)
    }

    @Test
    fun simplePreviewKeepsInterestOffTheCompoundingBase() {
        val e = entry(rate = 3.65, mode = InterestMode.SIMPLE)
        val today = LocalDate.of(2026, 11, 1)
        // 独立逐日递推：利息 = 当日基数×r/365，基数只加累加日新增、不滚利息
        val rd = 3.65 / 100.0 / 365.0
        val anchor = LocalDate.of(2025, 3, 2)
        val due = e.maturityDate()!!
        val adds = mutableSetOf<LocalDate>()
        var k = 1
        while (true) {
            val d = e.accrualDateAt(k) ?: break
            if (d.isAfter(due)) break
            adds.add(d); k++
        }
        var b = 100_000.0
        var i = 0.0
        var d = anchor.plusDays(1)
        while (!d.isAfter(due)) {
            if (d in adds) b += 1_000.0
            i += b * rd
            d = d.plusDays(1)
        }
        assertEquals("单利预览 = 逐日递推到到期（基数不滚利息）", b + i, e.maturityCny(s, today), 1e-6)
    }

    @Test
    fun compoundWithoutAddsUsesTheDailyEffectiveConvention() {
        val e = entry(rate = 3.65, mode = InterestMode.COMPOUND, add = 0.0)
        val today = LocalDate.of(2026, 11, 1)
        val days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.of(2025, 3, 2), today).toInt()
        val cur = 100_000.0 * Math.pow(1.0365, days / 365.0)
        assertEquals("无新增复利按日口径 (1+r)^(天数/365)", cur, e.accruedValueRaw(today), 1e-6)
        val left = java.time.temporal.ChronoUnit.DAYS.between(today, e.maturityDate()!!).toInt()
        assertEquals(cur * Math.pow(1.0365, left / 365.0), e.maturityCny(s, today), 1e-6)
    }

    @Test
    fun zeroRateOrNoneOnlyAddsTheRemainingMonthlyAdds() {
        val today = LocalDate.of(2026, 11, 1)
        val none = entry(rate = 0.0, mode = InterestMode.NONE)
        assertEquals(119_000.0 + 16_000.0, none.maturityCny(s, today), 1e-9)
        val compoundZero = entry(rate = 0.0, mode = InterestMode.COMPOUND)
        assertEquals("年利率 0 即使选复利也只加新增", 135_000.0, compoundZero.maturityCny(s, today), 1e-9)
    }

    @Test
    fun maturedPreviewIsExactlyTheAccruedValue() {
        val e = entry(rate = 3.65, mode = InterestMode.COMPOUND, start = "2020-01-01")
        val today = LocalDate.of(2026, 11, 1)
        val expected = rollCompound(100_000.0, 3.65, 1_000.0, 36)
        assertEquals("到期后不再画饼", expected, e.maturityCny(s, today), 1e-6)
        assertEquals(expected, e.accruedValueRaw(today), 1e-6)
    }

    @Test
    fun noDatesPreviewRollsTheWholeTermFromPrincipal() {
        val e = entry(rate = 3.65, mode = InterestMode.COMPOUND, start = "", years = 3.0)
        val today = LocalDate.of(2026, 11, 20)
        assertEquals(0, e.accrualPeriods(today))
        val expected = rollCompound(100_000.0, 3.65, 1_000.0, 36)
        assertEquals(expected, e.maturityCny(s, today), 1e-6)
    }

    @Test
    fun fractionalRemainingMonthsStayBetweenTheIntegerRolls() {
        val e = entry(rate = 3.65, mode = InterestMode.COMPOUND)
        val today = LocalDate.of(2026, 11, 20)   // 剩 468 天 ≈ 15.38 个月
        val base = rollCompound(100_000.0, 3.65, 1_000.0, 20)
        val lo = rollCompound(base, 3.65, 1_000.0, 15)
        val hi = rollCompound(base, 3.65, 1_000.0, 16)
        val got = e.maturityCny(s, today)
        assertTrue("零头月按闭式插值，应落在 15 与 16 期递推之间", got in lo..hi)
    }
}