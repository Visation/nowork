package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * 需求 2「额外支出 / 额外收入必须真的统计进整体资产预测」。
 *
 * v3.2 的漏口在这里：`project()`（首页走势 / 推荐岁数 / 反推）早就按年计这些钱了，
 * 但 `monthsToReach()` 和攒钱曲线只按「每月自动新增」滚，**一支额外收支都没看过** ——
 * 记 3000/月的房贷、9000/月的房租收入、30 万的一次性买车，首页那句「预计 X 年后够上目标线」
 * 一个数字都不动（实测全是 223 个月）。下面每一支都是对着那个漏口钉的。
 *
 * 同时钉住两条口径的一致性：逐月模型（达标时间 / 攒钱曲线）与逐年模型（走势 / 体检）
 * 在**同一个日历年**里计入的额外收支必须相等，测试是按等式断言的，不是各算各的。
 */
class CashFlowProjectionTest {

    private fun data(
        flows: List<CashFlowItem>,
        ret: Double = 3.0,
        infl: Double = 2.5
    ) = AppData(
        settings = Settings(
            currentAge = 32, lieFlatAge = 45, planUntilAge = 80, city = "成都", householdSize = 3,
            children = listOf(), perCapitaMonthlyCost = 3000.0, emergencyMonths = 6,
            annualReturn = ret, inflation = infl, usdToCny = 7.1
        ),
        entries = listOf(
            AssetEntry(categoryId = Builtins.BANK, name = "工资结余", amount = 1_500_000.0, monthlyAdd = 8_000.0)
        ),
        cashFlows = flows
    )

    private fun flow(
        amount: Double,
        income: Boolean = false,
        cycle: FlowCycle = FlowCycle.MONTHLY,
        startAge: Int = 0,
        endAge: Int = 0,
        onceAge: Int = 0,
        startAfterMonths: Int = 0,
        durationMonths: Int = 0
    ) = CashFlowItem(
        id = "f$amount$income$startAfterMonths$durationMonths", name = "笔",
        monthlyAmount = amount, isIncome = income, cycle = cycle,
        startAge = startAge, endAge = endAge, onceAge = onceAge,
        startAfterMonths = startAfterMonths, durationMonths = durationMonths
    )

    // ===== 一、额外收支真的进了达标时间与攒钱曲线 =====

    @Test
    fun noFlowsNumbersAreExactlyTheOldMonthlyModel() {
        val p = computePlan(data(emptyList()))
        assertEquals(5_000_000.0, p.target, 0.5)
        // 150 万本金、每月存 8000、年化 3%、目标固定 500 万：和 v3.2 的闭式解同一个数
        assertEquals(223L, p.monthsToTarget!!.toLong())
        val rm = 0.03 / 12
        var v = p.totalNow
        var m = 0
        while (m < 45 * 12 && v < p.target) { v = v * (1.0 + rm) + 8000.0; m++ }
        assertEquals(m.toLong(), p.monthsToTarget!!.toLong())
    }

    @Test
    fun extraExpensePushesTheTargetDateBack() {
        val base = computePlan(data(emptyList()))
        // 每月 3000 的房贷：v3.2 这里仍是 223 个月（根本没算），现在应该明显推后
        val withMortgage = computePlan(data(listOf(flow(3000.0))))
        assertNotNull(withMortgage.monthsToTarget)
        assertTrue("3000/月支出该把达标推后（${base.monthsToTarget} → ${withMortgage.monthsToTarget}）",
            withMortgage.monthsToTarget!! > base.monthsToTarget!!)
        // 攒钱曲线同样要低下去
        val y5 = 5
        assertTrue("第 5 年的曲线该被这笔支出压低",
            valueAt(withMortgage, y5) < valueAt(base, y5))
        // 净支出大到一定程度，规划期内就再也追不上目标线了
        assertNull("每月 6000 的支出 + 2.5% 通胀，规划期内追不上",
            computePlan(data(listOf(flow(6000.0)))).monthsToTarget)
    }

    @Test
    fun extraIncomePullsTheTargetDateIn() {
        val base = computePlan(data(emptyList()))
        val rent = computePlan(data(listOf(flow(9000.0, income = true))))
        assertNotNull(rent.monthsToTarget)
        assertTrue("9000/月房租收入该提前达标（${base.monthsToTarget} → ${rent.monthsToTarget}）",
            rent.monthsToTarget!! < base.monthsToTarget!!)
        assertTrue(valueAt(rent, 5) > valueAt(base, 5))
    }

    @Test
    fun oneOffLandsOnlyInItsOwnYear() {
        val base = computePlan(data(emptyList()))
        val once = computePlan(data(listOf(flow(300_000.0, onceAge = 36, cycle = FlowCycle.ONCE))))
        // 36 岁 = 距今第 5 个日历年（曲线点 t=5 覆盖第 48~59 个月）：
        // 之前四年一个月都没被扣，曲线必须和没这笔钱时一模一样
        for (y in 0..4) assertEquals("第 $y 年不该被这笔钱影响", valueAt(base, y), valueAt(once, y), 1e-9)
        assertTrue("第 5 年（36 岁）该整笔扣掉", valueAt(once, 5) < valueAt(base, 5))
        val gap = valueAt(base, 5) - valueAt(once, 5)
        // 扣的就是那 30 万整笔，一个字节都不多（绝不是一笔 30 万/月）；
        // 上乘的是那一年的通胀 —— 与 project() 里 netExtra = yearFlow × infl 同一式，两条口径必须给同一个数
        assertEquals(
            "第 5 年少掉的正是那笔（含当年通胀）",
            300_000.0 * 1.025.pow(5), gap, 1e-6
        )
        assertTrue("达标时间也被推后（${base.monthsToTarget} → ${once.monthsToTarget}）",
            once.monthsToTarget!! > base.monthsToTarget!!)
        // 逐年口径同样只在那一年多扣 30 万，别的年份一分不动
        val oneOffOnly = listOf(flow(300_000.0, onceAge = 36, cycle = FlowCycle.ONCE))
        assertEquals(-300_000.0, netFlowYear(oneOffOnly, 32, 4), 1e-9)
        for (y in intArrayOf(0, 1, 2, 3, 5, 6)) {
            assertEquals("$y 年后那年不该有这笔", 0.0, netFlowYear(oneOffOnly, 32, y), 1e-9)
        }
    }

    @Test
    fun oneOffWithoutAgeIsStillInert() {
        val base = computePlan(data(emptyList()))
        val bare = computePlan(data(listOf(flow(300_000.0, cycle = FlowCycle.ONCE, onceAge = 0))))
        assertEquals("没填发生年龄 = 不计入（v3.0 的口径不变）", base.monthsToTarget, bare.monthsToTarget)
        assertEquals(0.0, bare.extraExpense, 1e-9)
    }

    @Test
    fun oneOffBeyondPlanHorizonChangesNothing() {
        val base = computePlan(data(emptyList()))
        val far = computePlan(data(listOf(flow(300_000.0, onceAge = 90, cycle = FlowCycle.ONCE))))
        assertEquals(base.monthsToTarget, far.monthsToTarget)
    }

    // ===== 二、需求 1 的月窗口确实折进了需求 2 的那些数字 =====

    @Test
    fun monthWindowBillsOnlyTheMonthsItCovers() {
        val base = computePlan(data(emptyList()))
        val twelve = computePlan(data(listOf(flow(1500.0, durationMonths = 12))))
        val forever = computePlan(data(listOf(flow(1500.0, endAge = 80))))
        assertNotNull(twelve.monthsToTarget)
        assertNotNull(forever.monthsToTarget)
        assertTrue("只还 12 个月的 5000，影响该小于一直还（${base.monthsToTarget} → ${twelve.monthsToTarget} → ${forever.monthsToTarget}）",
            base.monthsToTarget!! < twelve.monthsToTarget!!)
        assertTrue(twelve.monthsToTarget!! < forever.monthsToTarget!!)
        // 今年只走 12 个月 → -6 万（净额带方向：支出为负）；明年一个月都不走 → 0
        assertEquals(-60_000.0, netFlowYear(listOf(flow(5000.0, durationMonths = 12)), 32, 0), 1e-9)
        assertEquals(0.0, netFlowYear(listOf(flow(5000.0, durationMonths = 12)), 32, 1), 1e-9)
        assertEquals("没启用月窗口时仍是整年 12 个月", -60_000.0, netFlowYear(listOf(flow(5000.0, endAge = 80)), 32, 1), 1e-9)
        // 半年后开始、只走 6 个月：今年 3 万，明年 0
        val six = listOf(flow(5000.0, startAfterMonths = 6, durationMonths = 6))
        assertEquals(-30_000.0, netFlowYear(six, 32, 0), 1e-9)
        assertEquals(0.0, netFlowYear(six, 32, 1), 1e-9)
    }

    @Test
    fun windowStartingAfterPlanHorizonIsNeverRead() {
        val base = computePlan(data(emptyList()))
        // 600 个月 = 82 岁才开始，规划到 80 岁：逐月数组永远碰不到它，界面也会拦着不让存
        val late = computePlan(data(listOf(flow(5000.0, startAfterMonths = 600))))
        assertEquals(base.monthsToTarget, late.monthsToTarget)
        assertEquals(0.0, late.extraExpense, 1e-9)
    }

    @Test
    fun notYetStartedWindowIsExcludedFromThisMonthTotals() {
        val later = computePlan(data(listOf(flow(5000.0, startAfterMonths = 6))))
        assertEquals("半年后才开始的房贷，本月不该算进额外支出", 0.0, later.extraExpense, 1e-9)
        val now = computePlan(data(listOf(flow(5000.0))))
        assertEquals(5000.0, now.extraExpense, 1e-9)
        val done = computePlan(data(listOf(flow(5000.0, durationMonths = 3))))
        assertEquals("只走 3 个月，本月仍在走账", 5000.0, done.extraExpense, 1e-9)
        val rentLater = computePlan(data(listOf(flow(9000.0, income = true, startAfterMonths = 18, durationMonths = 18))))
        assertEquals(0.0, rentLater.extraIncome, 1e-9)
        assertTrue("18 个月后开始、走 18 个月的房租收入也该提前达标（${computePlan(data(emptyList())).monthsToTarget} → ${rentLater.monthsToTarget}）",
            rentLater.monthsToTarget!! < computePlan(data(emptyList())).monthsToTarget!!)
    }

    // ===== 三、两条口径在同一年必须对得上 =====

    @Test
    fun monthlyAndYearlyCalibersAgreeOnEveryYear() {
        val flows = listOf(
            flow(2000.0, income = true),
            flow(5000.0, endAge = 60),
            flow(6000.0, startAfterMonths = 5, durationMonths = 19),
            flow(9000.0, cycle = FlowCycle.QUARTERLY, startAge = 34, endAge = 45),
            flow(12_000.0, cycle = FlowCycle.YEARLY, startAfterMonths = 3),
            flow(300_000.0, cycle = FlowCycle.ONCE, onceAge = 40)
        )
        val d = data(flows)
        val s = d.settings
        val gi = s.inflation / 100.0
        val monthlyAdd = d.entries.sumOf { it.monthlyAddCny(s) }
        val months = (s.planUntilAge - s.currentAge + 1) * 12
        val net = savingsNetPerMonth(s, monthlyAdd, flows, months)
        for (y in 0 until (s.planUntilAge - s.currentAge)) {
            val byMonth = (0 until 12).sumOf { net[y * 12 + it] - monthlyAdd }
            val byYear = netFlowYear(flows, s.currentAge, y) * (1.0 + gi).pow(y + 1)
            assertEquals("$y 年后那一年计入的额外收支，逐月和逐年必须相等", byYear, byMonth, 1e-6)
        }
    }

    @Test
    fun checkCaliberUsesTheSameFlowTotal() {
        val flows = listOf(flow(5000.0, startAfterMonths = 6, durationMonths = 18), flow(2000.0, income = true))
        val d = data(flows)
        val ck = checkLieFlatAt(d, 33)
        val gi = d.settings.inflation / 100.0
        // 体检里「躺平首年那笔额外收支摊到每月」= 同一年的 netFlowYear ÷ 12 × 通胀
        val expect = netFlowYear(flows, d.settings.currentAge, 1) / 12.0 * (1.0 + gi).pow(1)
        assertEquals(expect, ck.netExtraFirst, 1e-6)
    }

    @Test
    fun accumulationCurveAndTargetDateComeFromTheSameLoop() {
        val flows = listOf(flow(3000.0), flow(9000.0, income = true, startAfterMonths = 12, durationMonths = 24))
        val d = data(flows)
        val s = d.settings
        val p = computePlan(d)
        assertNotNull(p.monthsToTarget)
        val rm = s.annualReturn / 100.0 / 12.0
        val net = savingsNetPerMonth(s, p.monthlyAddTotal, flows, (s.planUntilAge - s.currentAge + 2) * 12)
        // 测试自己从 0 滚一遍：达标月份、以及每年年末的余额
        var v = p.totalNow
        var hit = -1
        val byYear = HashMap<Int, Double>()
        for (m in net.indices) {
            v = v * (1.0 + rm) + net[m]
            if (hit < 0 && v >= p.target) hit = m + 1
            if ((m + 1) % 12 == 0) byYear[(m + 1) / 12] = v
        }
        assertEquals("达标月份必须和首页那句话一致", p.monthsToTarget!!.toLong(), hit.toLong())
        p.accumulation.forEach { pt ->
            if (pt.years > 0) assertEquals("第 ${pt.years} 年的曲线点", byYear[pt.years] ?: 0.0, pt.value, 1e-6)
        }
        // 达标那个月所在的曲线点已经越过目标线（同一笔账，不会一边够了一边没够）
        val crossYear = ((p.monthsToTarget!! + 11) / 12).coerceAtMost(p.accumulation.last().years)
        assertTrue("第 $crossYear 年的曲线点 ${valueAt(p, crossYear)} 该 ≥ 目标 ${p.target}",
            valueAt(p, crossYear) >= p.target)
    }

    @Test
    fun targetLineStaysFixedNominalEvenWithFlowsAndInflation() {
        val cheap = computePlan(data(listOf(flow(1000.0)), infl = 0.0))
        val costly = computePlan(data(listOf(flow(1000.0)), infl = 6.0))
        assertEquals(5_000_000.0, cheap.target, 0.5)
        assertEquals("目标线是固定名义金额，通胀只作用于开销和额外收支", cheap.target, costly.target, 0.5)
        assertNotNull(costly.monthsToTarget)
        assertTrue("通胀越高，同样 1000/月的支出越晚达标（${cheap.monthsToTarget} → ${costly.monthsToTarget}）",
            costly.monthsToTarget!! > cheap.monthsToTarget!!)
    }

    // ===== 四、攒钱策略反推 / 首页走势同样看见这些钱 =====

    @Test
    fun reverseSolveAndSeriesSeeTheFlows() {
        val base = computePlan(data(emptyList()))
        val expense = computePlan(data(listOf(flow(3000.0, startAfterMonths = 6, durationMonths = 60))))
        if (base.requiredExtraMonthlyAdd != null && expense.requiredExtraMonthlyAdd != null) {
            assertTrue("多记一笔阶段支出，每月还得再多攒（${base.requiredExtraMonthlyAdd} → ${expense.requiredExtraMonthlyAdd}）",
                expense.requiredExtraMonthlyAdd!! > base.requiredExtraMonthlyAdd!!)
        }
        // 首页走势曲线：攒钱段那几年必须被这笔钱压低。
        // （不能拿「整条曲线求和」当判据 —— 多一笔支出会把躺平岁数推后，支取段少几年，
        //   一生的总和反而可能变大，实测 1.5906e8 → 1.5945e8。这里钉的是同一岁的同一个点。）
        val at40Base = base.series.first { it.age == 40 }.total
        val at40Expense = expense.series.first { it.age == 40 }.total
        assertTrue("首页走势曲线 40 岁那个点也被这笔钱压低（$at40Base → $at40Expense）",
            at40Expense < at40Base)
        assertTrue("40 岁时这 60 期已全部走账（名义 18 万，上通胀后按 3% 滚到 40 岁）：${at40Base - at40Expense}",
            at40Base - at40Expense in 180_000.0..260_000.0)
        assertTrue("推荐躺平岁数同样会被推迟（${base.recommendedAge} → ${expense.recommendedAge}）",
            (expense.recommendedAge ?: 999) >= (base.recommendedAge ?: 999))
    }

    @Test
    fun illegalWindowNumbersOnHandWrittenDataDoNotCrashThePlan() {
        val weird = listOf(
            flow(5000.0, startAfterMonths = -12, durationMonths = -1),
            flow(2000.0, income = true, startAfterMonths = 0, durationMonths = 0),
            flow(8000.0, startAfterMonths = Int.MAX_VALUE, durationMonths = Int.MAX_VALUE),
            flow(1000.0, startAge = 70, endAge = 40),
            flow(1000.0, cycle = FlowCycle.ONCE, onceAge = -5)
        )
        val p = computePlan(data(weird))
        assertNotNull(p.monthsToTarget)
        // 负数 / 0 一律当成「没启用月约束」，等价于 v3.2 只按年龄判定
        val legacy = computePlan(data(listOf(flow(5000.0))))
        assertEquals(5000.0, computePlan(data(listOf(flow(5000.0, startAfterMonths = -12, durationMonths = -1)))).extraExpense, 1e-9)
        assertEquals(5000.0, legacy.extraExpense, 1e-9)
    }

    private fun valueAt(p: Plan, years: Int): Double =
        p.accumulation.first { it.years == years }.value
}
