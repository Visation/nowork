package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v3.5：银行储蓄 / 支付宝理财支持填「存入 / 买入时间」。
 *
 * 区间收益不再按「这个区间已经过了几天」计息，而是按「这笔钱真持有了几天」；
 * 到期日按存入日 + 期限推算，「每月自动新增」也只滚剩下的那几个月。
 * 全是纯函数 + 固定日期，没有一处读系统时钟。
 */
class StartDateTest {

    // 2026-11-16 是周一，2026-11-20 是周五；本月已过 20 天，本年已过 324 天
    private val monday = LocalDate.of(2026, 11, 16)
    private val friday = LocalDate.of(2026, 11, 20)
    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)

    private fun dep(
        amount: Double = 100_000.0, rate: Double = 3.65, mode: InterestMode = InterestMode.SIMPLE,
        start: String = "", years: Double = 0.0, monthlyAdd: Double = 0.0, currency: Currency = Currency.CNY
    ) = AssetEntry(
        categoryId = Builtins.BANK, name = "定期", currency = currency, amount = amount,
        annualRate = rate, years = years, interestMode = mode, monthlyAdd = monthlyAdd, startDate = start
    )

    private fun data(vararg e: AssetEntry) = AppData(settings = s, entries = e.toList())

    // ===== 1. 日期解析 =====

    @Test
    fun startDateParserAcceptsTheUsualSpellingsAndRejectsGarbage() {
        assertEquals(LocalDate.of(2026, 11, 20), parseStartDate("2026-11-20"))
        assertEquals("斜杠写法", LocalDate.of(2026, 11, 20), parseStartDate("2026/11/20"))
        assertEquals("点号写法", LocalDate.of(2026, 11, 20), parseStartDate("2026.11.20"))
        assertEquals("前后空格要容忍", LocalDate.of(2026, 11, 20), parseStartDate("  2026-11-20  "))
        assertEquals("没补零也认", LocalDate.of(2026, 1, 5), parseStartDate("2026-1-5"))
        assertEquals("紧凑写法", LocalDate.of(2026, 11, 20), parseStartDate("20261120"))
        // 空 = 没填 = v3.4 口径
        assertNull(parseStartDate(""))
        assertNull(parseStartDate("   "))
        // 非法 / 逻辑上不存在的日期一律 null，绝不猜一个出来
        assertNull(parseStartDate("今天"))
        assertNull(parseStartDate("2026-13-01"))
        assertNull(parseStartDate("2026-02-30"))
        assertNull(parseStartDate("2026-00-10"))
        assertNull(parseStartDate("26-11-20"))
        assertNull(parseStartDate("2026-111-20"))
        assertNull(parseStartDate("2026-11-20 08:30"))
        assertNull("多出一段就当没填", parseStartDate("2026/1/5/1"))
    }

    @Test
    fun startDateProblemExplainsWhyItRefusesTheInput() {
        assertNull("没填不算问题", startDateProblem("", friday))
        assertNull(startDateProblem("2026-11-20", friday))
        assertNull("填到今天为止都行", startDateProblem("2026-11-19", friday))
        val bad = startDateProblem("2026年11月20日", friday)
        assertTrue("非法写法给中文原因：$bad", bad != null && bad.contains("没认出来"))
        val future = startDateProblem("2026-12-31", friday)
        assertTrue("未来日期给中文原因：$future", future != null && future.contains("今天之后"))
    }

    // ===== 2. 本期真正计息天数 =====

    @Test
    fun blankStartDateKeepsTheV34ElapsedDays() {
        GainPeriod.values().forEach { p ->
            assertEquals("$p 没填存入日必须等于区间已过天数",
                daysElapsedIn(p, friday), accruedDaysIn(p, friday, null))
            assertEquals(daysElapsedIn(p, friday), dep().accruedDaysIn(p, friday))
        }
        assertEquals(20, daysElapsedIn(GainPeriod.MONTH, friday))
        assertEquals(324, daysElapsedIn(GainPeriod.YEAR, friday))
        assertEquals(1, daysElapsedIn(GainPeriod.TODAY, friday))
    }

    @Test
    fun accrualDaysFollowTheDepositDateInsideEachPeriod() {
        // 存入日早于 / 正好是区间起点 → 整段都持有，和 v3.4 一样
        assertEquals(20, accruedDaysIn(GainPeriod.MONTH, friday, LocalDate.of(2026, 11, 1)))
        assertEquals(20, accruedDaysIn(GainPeriod.MONTH, friday, LocalDate.of(2026, 6, 30)))
        // 存入日落在区间中间 → 只算存入之后那几天（含存入当天）
        assertEquals(11, accruedDaysIn(GainPeriod.MONTH, friday, LocalDate.of(2026, 11, 10)))
        assertEquals(2, accruedDaysIn(GainPeriod.MONTH, friday, LocalDate.of(2026, 11, 19)))
        // 存入日就是今天 → 只剩今天这一天
        assertEquals(1, accruedDaysIn(GainPeriod.MONTH, friday, friday))
        // 存入日在区间之后（明天才存）→ 本期 0 天，绝不能是负数
        assertEquals(0, accruedDaysIn(GainPeriod.MONTH, friday, LocalDate.of(2026, 11, 21)))
        assertEquals(0, accruedDaysIn(GainPeriod.TODAY, friday, LocalDate.of(2026, 11, 21)))
        assertEquals(0, accruedDaysIn(GainPeriod.YEAR, friday, LocalDate.of(2027, 5, 1)))
        // 本周：周一存入 → 整周 5 天（周一到周五）
        assertEquals(5, accruedDaysIn(GainPeriod.WEEK, friday, monday))
        assertEquals(3, accruedDaysIn(GainPeriod.WEEK, friday, LocalDate.of(2026, 11, 18)))
    }

    @Test
    fun heldDaysCountsInclusiveAndNeverGoesNegative() {
        assertEquals(20, dep(start = "2026-11-01").heldDays(friday))
        assertEquals("存入当天就算 1 天", 1, dep(start = "2026-11-20").heldDays(friday))
        assertEquals("明天才存入 → 持有 0 天", 0, dep(start = "2026-11-21").heldDays(friday))
        assertEquals(0, heldDaysSince(LocalDate.of(2026, 12, 31), friday))
        assertNull("没填就没有持有天数可报", dep().heldDays(friday))
        assertNull("填坏了也当没填", dep(start = "2026-02-30").heldDays(friday))
    }

    @Test
    fun accrualNoteOnlyShowsUpWhenTheDateActuallyChangesSomething() {
        assertNull("没填存入日 → 不多说话（v3.4）", dep().accrualNote(GainPeriod.MONTH, friday))
        assertEquals("存入日早于本月 → 不提示", null, dep(start = "2026-10-05").accrualNote(GainPeriod.MONTH, friday))
        val mid = dep(start = "2026-11-10").accrualNote(GainPeriod.MONTH, friday)
        assertTrue("本月只算 11 天：$mid", mid != null && mid.contains("11 天") && mid.contains("11-10"))
        val future = dep(start = "2026-11-25").accrualNote(GainPeriod.MONTH, friday)
        assertTrue("还没存入要说清楚：$future", future != null && future.contains("还没存入"))
        assertFalse("还没存入就不该说「计提了几天」", future!!.contains("计提"))
    }

    // ===== 3. 区间收益按真实持有天数 =====

    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun simpleInterestUsesTheRealHoldingDays() {
        val d = data(dep(start = "2026-11-10"))
        val e = d.entries[0]
        // 10 万 × 3.65% ÷ 365 = 10 元/天，11-10 存入到 11-20 只算了 11 天
        assertEquals(110.0, e.periodGain(GainPeriod.MONTH, d, friday)!!.amountCny, 0.001)
        assertEquals("v3.4 会给出 200 元（整月 20 天）",
            200.0, dep().periodGain(GainPeriod.MONTH, d, friday)!!.amountCny, 0.001)
        // 本年 1 月 1 日到现在已经 324 天，但这笔钱 11-10 才进来 → 同样只剩 11 天
        assertEquals(110.0, e.periodGain(GainPeriod.YEAR, d, friday)!!.amountCny, 0.01)
        assertEquals("v3.4 会按整年 324 天算成 3240",
            3240.0, dep().periodGain(GainPeriod.YEAR, d, friday)!!.amountCny, 0.01)
        // 存入日落在年中间（8 月 10 日）：本年按 103 天，本月仍是整月 20 天
        val aug = data(dep(start = "2026-08-10"))
        assertEquals(1030.0, aug.entries[0].periodGain(GainPeriod.YEAR, aug, friday)!!.amountCny, 0.01)
        assertEquals(200.0, aug.entries[0].periodGain(GainPeriod.MONTH, aug, friday)!!.amountCny, 0.01)
        assertEquals("今日只有一天", 10.0, e.periodGain(GainPeriod.TODAY, d, friday)!!.amountCny, 0.001)
        assertEquals(10.0 / 100_000.0 * 100, e.periodGain(GainPeriod.TODAY, d, friday)!!.pct!!, 1e-9)
    }

    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun futureDepositEarnsNothingAndNeverGoesNegative() {
        val d = data(dep(start = "2026-12-31"))
        val e = d.entries[0]
        GainPeriod.values().forEach { p ->
            val g = e.periodGain(p, d, friday)!!
            assertEquals("$p 还没存入，收益必须是 0", 0.0, g.amountCny, 0.0)
            assertEquals(0.0, g.pct!!, 0.0)
            assertTrue("不能算出负利息", g.amountCny >= 0.0)
        }
        assertEquals("整类目合计也是 0", 0.0, periodTotal(d.entries, GainPeriod.YEAR, d, friday).amountCny, 0.0)
        assertNotNull("是 0 就得说明为什么", e.accrualNote(GainPeriod.YEAR, friday))
    }

    @Test
    fun compoundWealthProductUsesTheSameDayCount() {
        val d = data(dep(start = "2026-11-10", mode = InterestMode.COMPOUND))
        val g = d.entries[0].periodGain(GainPeriod.MONTH, d, friday)!!
        val expect = Math.pow(1.0365, 11.0 / 365.0) - 1.0
        assertEquals("复利按 11 天而不是整月 20 天", 100_000.0 * expect, g.amountCny, 0.001)
        assertEquals(expect * 100.0, g.pct!!, 1e-9)
        assertEquals("整月口径（v3.4）明显更高",
            100_000.0 * (Math.pow(1.0365, 20.0 / 365.0) - 1.0),
            dep(mode = InterestMode.COMPOUND).periodGain(GainPeriod.MONTH, d, friday)!!.amountCny, 0.001)
    }

    @Test
    fun zeroInterestStaysZeroWhateverTheDateSays() {
        listOf("", "2026-11-10", "2026-01-01", "2026-12-31", "坏日期").forEach { sd ->
            val cash = dep(mode = InterestMode.NONE, start = sd)
            val noRate = dep(rate = 0.0, start = sd)
            val d = data(cash, noRate)
            GainPeriod.values().forEach { p ->
                assertEquals("不计息恒 0（$sd）", 0.0, cash.periodGain(p, d, friday)!!.amountCny, 0.0)
                assertEquals(0.0, noRate.periodGain(p, d, friday)!!.amountCny, 0.0)
            }
        }
    }

    @Test
    fun stockGainsIgnoreTheStartDateEntirely() {
        val bare = AssetEntry(
            categoryId = Builtins.STOCK, name = "茅台", code = "600519", amount = 100_000.0,
            shares = 100.0, pricePerShare = 1438.55, prevClose = 1435.26
        )
        val dated = bare.copy(startDate = "2026-11-19")
        val future = bare.copy(startDate = "2027-01-01")
        val d = data(bare, dated, future)
        // 今日：(1438.55 − 1435.26) × 100 股
        assertEquals(329.0, bare.periodGain(GainPeriod.TODAY, d, friday)!!.amountCny, 0.001)
        GainPeriod.values().forEach { p ->
            val a = bare.periodGain(p, d, friday)
            val b = dated.periodGain(p, d, friday)
            val c = future.periodGain(p, d, friday)
            assertEquals("$p 能不能算，不受买入日期影响", a == null, b == null)
            if (a != null) {
                assertNotNull(b)
                assertNotNull(c)
                assertEquals("$p 股票的市值收益不能被买入日期改掉", a.amountCny, b!!.amountCny, 0.0)
                assertEquals("$p 填了未来买入日也不能把收益抹成 0", a.amountCny, c!!.amountCny, 0.0)
                assertEquals(a.pct!!, b.pct!!, 0.0)
            }
        }
        assertNull("股票没有「计提利息」这一说", dated.accruedSinceDeposit(d, friday))
        // 买入日只作记录：连区间计提天数那套口径都不为股票开口
        assertEquals("填了买入日，股票也不给计提说明", null, dated.accrualNote(GainPeriod.MONTH, friday))
    }

    @Test
    fun categoryTotalStopsCountingDaysBeforeTheDeposit() {
        val old = dep(start = "2025-05-05")
        val fresh = dep(start = "2026-11-10")
        val d = data(old, fresh)
        val t = periodTotal(d.entries, GainPeriod.MONTH, d, friday)
        assertEquals(2, t.counted)
        assertEquals("老的那笔整月 200 元 + 刚存入的 11 天 110 元", 310.0, t.amountCny, 0.01)
        assertEquals(200_000.0, t.baseCny, 0.01)
        // v3.4 会把两笔都按整月 20 天算 → 400 元，虚高 90 元
        assertEquals(400.0, periodTotal(listOf(old.copy(startDate = ""), fresh.copy(startDate = "")),
            GainPeriod.MONTH, d, friday).amountCny, 0.01)
    }

    // ===== 4. 跨年 / 闰年 =====

    @Test
    fun leapYearAndYearBoundaryAreHandled() {
        val feb29 = LocalDate.of(2028, 2, 29)   // 闰日，本年已过 60 天
        assertEquals(60, daysElapsedIn(GainPeriod.YEAR, feb29))
        assertEquals(1, accruedDaysIn(GainPeriod.YEAR, feb29, feb29))
        assertEquals("2 月 1 日存入 → 1 月那 31 天不计，本年只剩 2 月的 29 天",
            29, accruedDaysIn(GainPeriod.YEAR, feb29, LocalDate.of(2028, 2, 1)))
        assertEquals("元旦前就存好的，闰日整年 60 天全持有",
            60, accruedDaysIn(GainPeriod.YEAR, feb29, LocalDate.of(2027, 12, 31)))
        assertEquals("2 月 28 日存入 → 含存入当天共 2 天",
            2, accruedDaysIn(GainPeriod.YEAR, feb29, LocalDate.of(2028, 2, 28)))
        // 跨年：2026-12-20 存入，本年被限成 12 天；跨到 2027 年后起点回到 1 月 1 日
        val d = data(dep(start = "2026-12-20"))
        assertEquals(12, d.entries[0].accruedDaysIn(GainPeriod.YEAR, LocalDate.of(2026, 12, 31)))
        assertEquals(1, d.entries[0].accruedDaysIn(GainPeriod.YEAR, LocalDate.of(2027, 1, 1)))
        assertEquals(6, d.entries[0].accruedDaysIn(GainPeriod.YEAR, LocalDate.of(2027, 1, 6)))
        assertEquals("过了年就不再被上一年的存入日期限制",
            daysElapsedIn(GainPeriod.YEAR, LocalDate.of(2027, 6, 1)),
            d.entries[0].accruedDaysIn(GainPeriod.YEAR, LocalDate.of(2027, 6, 1)))
    }

    // ===== 5. 到期日推算 =====

    @Test
    fun maturityDateUsesRealCalendarArithmetic() {
        assertEquals(LocalDate.of(2029, 6, 1), dep(start = "2026-06-01", years = 3.0).maturityDate())
        assertEquals("半年", LocalDate.of(2026, 5, 1), dep(start = "2025-11-01", years = 0.5).maturityDate())
        assertEquals("2.5 年 = 2 年 + 6 个月",
            LocalDate.of(2029, 5, 1), dep(start = "2026-11-01", years = 2.5).maturityDate())
        assertEquals("不足一个月折成 0 个月，不会自己往前跳",
            LocalDate.of(2026, 11, 20), dep(start = "2026-11-20", years = 0.0027).maturityDate())
        // 闰日存 1 年：plusYears 落到次年 2 月 28 日，不会凭空跳到 3 月
        assertEquals(LocalDate.of(2025, 2, 28), dep(start = "2024-02-29", years = 1.0).maturityDate())
        assertEquals("闰日存 4 年又回到闰日", LocalDate.of(2028, 2, 29), dep(start = "2024-02-29", years = 4.0).maturityDate())
        // 月末边界：1 月 31 日存 1 个月 = 2 月 29 日（2024 闰年），不溢出成 3 月
        assertEquals(LocalDate.of(2024, 2, 29), dep(start = "2024-01-31", years = 1.0 / 12.0).maturityDate())
        assertEquals(LocalDate.of(2025, 2, 28), dep(start = "2025-01-31", years = 1.0 / 12.0).maturityDate())
        assertNull("没填存入日 → 没有确定到期日（沿用 v3.4 的「从现在起 years 年」）", dep(years = 3.0).maturityDate())
        assertNull("没填期限 → 谈不上到期", dep(start = "2026-01-01").maturityDate())
        assertNull("填坏了就当没填", dep(start = "2026-02-30", years = 3.0).maturityDate())
    }

    @Test
    fun daysToMaturityTellsWhetherTheTermAlreadyRanOut() {
        val e = dep(start = "2026-06-01", years = 3.0)   // 2029-06-01 到期
        assertEquals(924L, e.daysToMaturity(friday))
        assertFalse(e.termAlreadyEnded(friday))
        assertEquals("到期当天剩 0 天，算已到期", 0L, e.daysToMaturity(LocalDate.of(2029, 6, 1)))
        assertTrue(e.termAlreadyEnded(LocalDate.of(2029, 6, 1)))
        assertTrue("过期就是负数（界面据此显示「已于 … 到期」）",
            e.daysToMaturity(LocalDate.of(2029, 7, 1))!! < 0L)
        assertTrue(e.termAlreadyEnded(LocalDate.of(2029, 7, 1)))
        assertNull("没填存入日就没有剩余天数", dep(years = 3.0).daysToMaturity(friday))
    }

    @Test
    fun monthlyAddPeriodsAreCountedFromTodayToMaturity() {
        // 没填存入日 → years × 12，与 v3.4 完全一致
        assertEquals(36.0, dep(years = 3.0).monthsToMaturity(friday), 1e-9)
        assertEquals(12.0, dep(years = 1.0).monthsToMaturity(friday), 1e-9)
        assertEquals("没填期限 → 0 期", 0.0, dep(start = "2026-01-01").monthsToMaturity(friday), 1e-9)
        // 2026-06-01 存 3 年 → 2029-06-01 到期，今天只剩 924 天 ≈ 30.4 个月
        val left = dep(start = "2026-06-01", years = 3.0).monthsToMaturity(friday)
        assertTrue("只剩没走完的那 $left 个月（不是整段 36 个月）", left in 30.0..31.0)
        assertEquals("已到期 → 0 期", 0.0, dep(start = "2020-01-01", years = 3.0).monthsToMaturity(friday), 1e-9)
        assertEquals("剩余期数不会超过整段期限", 36.0,
            dep(start = "2026-11-20", years = 3.0).monthsToMaturity(friday), 0.001)
    }

    @Test
    fun maturityPreviewFollowsMonthlyRecurrenceWhenNoStartDate() {
        val plain = dep(years = 3.0, monthlyAdd = 5000.0, mode = InterestMode.COMPOUND, rate = 3.0)
        // v4.1.1：预览与按月滚存同链 —— 从当前值（没填日期 = 0 期 = 本金）逐月 V=V×(1+rm)+A
        var v = 100_000.0
        repeat(36) { v = v * (1 + 0.03 / 12) + 5000.0 }
        assertEquals("没填存入日：预览 = 按月复利递推 36 期",
            v, plain.maturityCny(s, friday), 1e-6)
        val d = dep(start = "2026-06-01", years = 3.0, monthlyAdd = 1000.0, rate = 0.0, mode = InterestMode.NONE)
        // 不计息 + 每月新增：v3.4 按整段 36 个月算，v3.5 只按剩下的约 30.4 个月算
        assertEquals(100_000.0 + 1000.0 * 36, d.maturityCny(s), 0.5)
        // v4.1：当前值已经补算到今天（2026-07-01 … 2026-11-01 共 5 期 = 105,000），
        // 到期预估 = 当前值 + 剩余月份，不再从本金滚一遍
        val v35 = d.maturityCny(s, friday)
        assertEquals("当前值 + 剩余期数 × 每月新增",
            105_000.0 + 1000.0 * d.monthsToMaturity(friday), v35, 0.5)
        assertTrue("不再把已经过掉的那几个月重复数一遍", v35 < d.maturityCny(s))
        val done = dep(start = "2020-01-01", years = 3.0, monthlyAdd = 1000.0, rate = 0.0, mode = InterestMode.NONE)
        // 2023-01-01 就到期了：36 期全部补上（100,000 + 36 × 1,000），到期之后一分不再变
        assertEquals("到期后停止累加", 136_000.0, done.maturityCny(s, friday), 0.5)
        // 本金那一段与每月新增同一个时钟：只滚「今天 → 到期日」剩下的那截期限
        val p = dep(start = "2026-06-01", years = 3.0, rate = 3.0)
        assertEquals("还剩 924 天，折成约 2.53 年（不是整段 3 年）",
            (924.0 / 30.4375) / 12.0, p.yearsToMaturity(friday), 1e-9)
        assertTrue(p.yearsToMaturity(friday) in 2.5..2.6)
        // v4.1.3 单利按日：已过 172 天 + 剩余 924 天 = 1096 天（ACT/365）
        assertEquals(100_000.0 * (1 + 0.03 * 1096 / 365), p.maturityCny(s, friday), 1e-6)
        assertTrue("填了存入日按实际天数计息（1096 > 3×365）", p.maturityCny(s, friday) > 109_000.0)
        assertEquals("没填存入日 → 本金仍按整段 years，与 v3.4 逐分相同",
            100_000.0 * (1 + 0.03 * 3), dep(years = 3.0, rate = 3.0).maturityCny(s, friday), 0.5)
        assertEquals("到期日当天之后 → 本息就是当前这笔钱（含到期前按日利息），不再往上画饼",
            100_000.0 * (1 + 0.03 * 1096 / 365), dep(start = "2020-01-01", years = 3.0, rate = 3.0).maturityCny(s, friday), 1e-6)
        // 外币折算不受影响（同一个汇率，只是期限变短）
        val us = dep(start = "2026-06-01", years = 3.0, rate = 4.0, currency = Currency.USD)
        // v4.1.3 按日：1096 天（ACT/365），汇率口径不变
        assertEquals(700_000.0 * (1 + 0.04 * 1096 / 365), us.maturityCny(s, friday), 0.001)
        assertTrue(us.maturityCny(s, friday) > 784_000.0)
    }

    // ===== 6. 自存入以来已计提 =====

    @Test
    fun accruedSinceDepositMatchesTheDailyAccrual() {
        val e = dep(start = "2026-11-01", rate = 3.65)
        val d = data(e)
        val g = e.accruedSinceDeposit(d, friday)!!
        assertEquals("单利 20 天 = 20 × 每日 10 元", 200.0, g.amountCny, 0.001)
        assertEquals(200.0 / 100_000.0 * 100, g.pct!!, 1e-9)
        // 逐日累加（每天一条「今日收益」）必须和它完全一致 —— 同一套公式、同一套天数口径
        var sum = 0.0
        var day = LocalDate.of(2026, 11, 1)
        while (!day.isAfter(friday)) {
            sum += e.periodGain(GainPeriod.TODAY, d, day)!!.amountCny
            day = day.plusDays(1)
        }
        assertEquals(sum, g.amountCny, 0.001)
        assertEquals("持有整 20 天", 20, e.heldDays(friday))
        // 外币折人民币
        val us = dep(start = "2026-11-01", rate = 3.65, currency = Currency.USD, amount = 1000.0)
        val ud = data(us)
        assertEquals(1000.0 * 7.0 * 0.0365 * 20 / 365, us.accruedSinceDeposit(ud, friday)!!.amountCny, 0.001)
        assertNull("没填存入日不给这个数字", dep().accruedSinceDeposit(data(dep()), friday))
        assertNull("还没存入也没有", dep(start = "2026-12-31").accruedSinceDeposit(d, friday))
        assertNull("不计息也没有", dep(start = "2026-11-01", mode = InterestMode.NONE).accruedSinceDeposit(d, friday))
    }

    @Test
    fun interestGrowthIsTheSharedFormulaAndNeverNegative() {
        assertEquals(0.0, interestGrowth(0.0365, InterestMode.SIMPLE, 0), 0.0)
        assertEquals(0.0, interestGrowth(0.0365, InterestMode.SIMPLE, -5), 0.0)
        assertEquals(0.0, interestGrowth(0.0365, InterestMode.NONE, 365), 0.0)
        assertEquals(0.0, interestGrowth(0.0, InterestMode.COMPOUND, 365), 0.0)
        assertEquals(0.0365, interestGrowth(0.0365, InterestMode.SIMPLE, 365), 1e-12)
        assertEquals(Math.pow(1.0365, 1.0) - 1.0, interestGrowth(0.0365, InterestMode.COMPOUND, 365), 1e-12)
        // 两个口径都随天数单调不减
        var lastS = -1.0
        var lastC = -1.0
        for (days in 0..400) {
            val simple = interestGrowth(0.03, InterestMode.SIMPLE, days)
            val compound = interestGrowth(0.03, InterestMode.COMPOUND, days)
            assertTrue("单利不能倒退", simple >= lastS)
            assertTrue("复利不能倒退", compound >= lastC)
            lastS = simple
            lastC = compound
        }
    }

    // ===== 7. 首页总账与卡片同一个口径 =====

    /**
     * v3.5 验收补的这条：首页「含到期本息预估」是各笔之和，必须与卡片上那个数**同一个 today、
     * 同一个重载**。填了存入日期的那笔，总账里它就是被压低的那一份；没填的那笔与 today 无关，
     * 逐分等于 v3.4 —— 这就是「旧数据不变」和「同一页两个数字不许打架」同时成立的地方。
     */
    @Test
    fun aggregateMaturityTotalUsesTheSameDateAwareNumberAsTheCards() {
        val plain = dep(years = 3.0, monthlyAdd = 1000.0, rate = 0.0, mode = InterestMode.NONE)
        val dated = dep(amount = 200_000.0, start = "2026-06-01", years = 3.0, monthlyAdd = 1000.0, rate = 3.0)
        val done = dep(amount = 50_000.0, start = "2020-01-01", years = 3.0, rate = 3.0)
        val d = data(plain, dated, done)
        val p = computePlan(d, friday)
        assertEquals("总账 = 三笔卡片数字之和（同一个 today）",
            plain.maturityCny(s, friday) + dated.maturityCny(s, friday) + done.maturityCny(s, friday),
            p.maturityTotal, 1e-6)
        assertEquals("没填日期的那笔：新旧重载逐分相同", plain.maturityCny(s), plain.maturityCny(s, friday), 0.0)
        assertEquals("已到期那笔在总账里回落成当前值（v4.1.3 含到期前按日利息）",
            done.currentValueCny(s, friday), done.maturityCny(s, friday), 0.0)
        // 全是旧数据 → 总账与参照日无关，签名默认值也给出同一个数
        assertEquals(computePlan(data(plain), monday).maturityTotal,
            computePlan(data(plain), friday).maturityTotal, 0.0)
        assertEquals("签名默认值取的就是今天，旧数据那条不受影响",
            computePlan(data(plain)).maturityTotal, computePlan(data(plain), friday).maturityTotal, 0.0)
        // 填了日期 → 总账确实换成了日期感知口径，会随参照日移动，且比 v3.4 口径低
        // v4.1.3：单利预览只取决于存入→到期总天数，换参照日不再移动
        assertEquals(computePlan(d, monday).maturityTotal, computePlan(d, friday).maturityTotal, 0.01)
        // 实测钉住（10 万不计息 + 每月 1,000、20 万单利 3% 于 2026-06-01 存 3 年 + 每月 1,000、
        // 5 万单利 3% 于 2020-01-01 存 3 年已到期）：v3.4 一律从今天滚满整段 = 446,120.56；
        // v4.1.1 填了日期的那笔先把已过去的 5 期补进当前值（207,525），预览再按单利同链
        // 继续滚剩余月份（基数不含累计利息），不再用「本金按年单利」的混合式
        assertEquals(446_120.56, plain.maturityCny(s) + dated.maturityCny(s) + done.maturityCny(s), 0.5)
        // v4.1.3 单利按日：总天数 = 存入→到期实际天数（1096），与参照日无关
        assertEquals(446_099.29, p.maturityTotal, 0.5)
        assertEquals(255_595.18, dated.maturityCny(s, friday), 0.5)
        assertEquals(446_099.29, computePlan(d, monday).maturityTotal, 0.5)
        assertTrue(dated.maturityCny(s, friday) < dated.maturityCny(s))
        assertTrue(p.maturityTotal < plain.maturityCny(s) + dated.maturityCny(s) + done.maturityCny(s))
    }
}
