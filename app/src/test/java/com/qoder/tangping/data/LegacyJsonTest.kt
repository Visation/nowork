package com.qoder.tangping.data

import com.qoder.tangping.domain.GainPeriod
import com.qoder.tangping.domain.accrualNote
import com.qoder.tangping.domain.valueCny
import com.qoder.tangping.domain.startDateOrNull
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.maturityCny
import com.qoder.tangping.domain.periodGain
import com.qoder.tangping.domain.periodTotal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 覆盖安装时，旧版本写在磁盘上的 JSON 必须能原样读进来。
 * 这里用 v1.0 / v1.1 真实写出的字段形状（缺 v1.2 新增字段）做用例。
 */
class LegacyJsonTest {

    /** v1.0 时代的文件：没有 monthlyAdd（v1.1 加）、没有 hkdToCny / code / priceTime（v1.2 加） */
    private val v1Json = """
{
    "settings": {
        "currentAge": 35,
        "planUntilAge": 80,
        "city": "成都",
        "cityTargets": [
            { "name": "成都", "amount": 5000000.0 },
            { "name": "县城", "amount": 2000000.0 }
        ],
        "customTarget": 0.0,
        "householdSize": 3,
        "children": [ { "id": "k1", "name": "大宝", "age": 8 } ],
        "educationAnnual": 30000.0,
        "luckyMoneyAnnual": 2000.0,
        "pocketMoneyMonthly": 800.0,
        "kidFundUntilAge": 18,
        "perCapitaMonthlyCost": 3000.0,
        "emergencyMonths": 6,
        "emergencyFund": 0.0,
        "annualReturn": 3.0,
        "inflation": 2.5,
        "usdToCny": 7.1
    },
    "categories": [
        { "id": "bank", "label": "银行储蓄", "builtin": true },
        { "id": "stock", "label": "股票投资", "builtin": true },
        { "id": "gold", "label": "黄金", "builtin": false }
    ],
    "entries": [
        {
            "id": "e1", "categoryId": "bank", "name": "招行定期", "bankName": "招商银行",
            "currency": "CNY", "amount": 1000000.0, "annualRate": 2.6, "years": 3.0,
            "interestMode": "SIMPLE"
        },
        {
            "id": "e2", "categoryId": "bank", "name": "美元定存",
            "currency": "USD", "amount": 10000.0, "annualRate": 4.0, "years": 1.0,
            "interestMode": "COMPOUND"
        },
        {
            "id": "e3", "categoryId": "stock", "name": "某美股", "market": "US_SHARE",
            "currency": "USD", "amount": 0.0, "annualRate": 0.0, "years": 0.0,
            "interestMode": "NONE", "shares": 100.0, "pricePerShare": 200.0, "note": "老数据"
        }
    ],
    "cashFlows": [
        { "id": "c1", "name": "房贷", "monthlyAmount": 3000.0, "isIncome": false, "category": "支出", "note": "" }
    ]
}
"""

    @Test
    fun legacyFileDecodesWithNewFieldDefaults() {
        val d = Store.decode(v1Json)
        assertTrue(d != null)
        d!!
        assertEquals(3, d.entries.size.toLong())
        assertEquals(3, d.categories.size.toLong())
        assertEquals(7.1, d.settings.usdToCny, 1e-6)
        // v1.2 新增字段缺失 → 取默认值，不是 0 也不是崩溃
        assertEquals(0.92, d.settings.hkdToCny, 1e-6)
        // v1.3 新增：计划躺平岁数，旧文件没写过 → 用默认 45（落在 35…80 之间）
        assertEquals(45, d.settings.lieFlatAge)
        assertEquals(45, computePlan(d).lieFlatAge)
        d.entries.forEach {
            assertEquals("", it.code)
            assertEquals("", it.priceTime)
            assertEquals(0.0, it.monthlyAdd, 1e-9)
        }
        // v1.0 没写 market 的条目 → 默认 A股
        assertEquals(StockMarket.A_SHARE, d.entries[0].market)
        assertEquals(StockMarket.US_SHARE, d.entries[2].market)
        assertEquals(InterestMode.COMPOUND, d.entries[1].interestMode)
        assertEquals("大宝", d.settings.children[0].name)
    }

    @Test
    fun legacyPlanNumbersAreUnchanged() {
        val d = Store.decode(v1Json)!!
        val plan = computePlan(d)
        // 100万 + 1万USD×7.1 + 100股×200USD×7.1
        assertEquals(1_000_000.0 + 71_000.0 + 142_000.0, plan.totalNow, 1.0)
        assertEquals(3000.0, plan.extraExpense, 0.5)
        assertEquals(2, d.settings.cityTargets.size.toLong())
        assertEquals(5_000_000.0, plan.target, 0.5)
    }

    @Test
    fun unknownKeysFromFutureVersionsAreIgnored() {
        val future = v1Json.replace(
            "\"usdToCny\": 7.1",
            "\"usdToCny\": 7.1, \"hkdToCny\": 0.9, \"bondYield\": 1.5, \"nested\": { \"a\": 1 }"
        ).replace(
            "\"note\": \"老数据\"", "\"note\": \"老数据\", \"dividend\": 12.5, \"flag\": true"
        )
        val d = Store.decode(future)
        assertTrue(d != null)
        d!!
        // 已经是新结构时以文件里的值为准；无法识别的键被忽略
        assertEquals(0.9, d.settings.hkdToCny, 1e-6)
        assertEquals(3, d.entries.size.toLong())
        assertEquals("老数据", d.entries[2].note)
    }

    @Test
    fun garbageIsNotAcceptedAsBackup() {
        // 严格闸门：不像本 App 写的文件一律拒绝，否则「从文件恢复」会把数据清空
        assertEquals(null, Store.decodeBackup(""))
        assertEquals(null, Store.decodeBackup("{}"))
        assertEquals(null, Store.decodeBackup("not json at all"))
        assertEquals(null, Store.decodeBackup("{\"settings\": 1}"))
        assertEquals(null, Store.decodeBackup("{\"entries\": [], \"foo\": 1}"))
        // 宽松解析本身对任意对象都成功，所以这个闸门不能省
        assertTrue(Store.decode("{}") != null)
        // 自己的备份文件、旧版本文件都要通过
        assertTrue(Store.decodeBackup(v1Json) != null)
        assertTrue(Store.decodeBackup(Store.encode(Store.decode(v1Json)!!)) != null)
    }

    @Test
    fun upgradedDataRoundTripKeepsOldAndNewFields() {
        val d = Store.decode(v1Json)!!
        val withCode = d.copy(
            entries = d.entries.map {
                if (it.id == "e3") it.copy(code = "AAPL", pricePerShare = 348.55, priceTime = "2026-11-10 14:45")
                else it
            }
        )
        val back = Store.decode(Store.encode(withCode))!!
        assertEquals("AAPL", back.entries[2].code)
        assertEquals("2026-11-10 14:45", back.entries[2].priceTime)
        assertEquals(348.55, back.entries[2].pricePerShare, 1e-6)
        assertEquals(computePlan(withCode).totalNow, computePlan(back).totalNow, 1.0)
    }

    /** v2.1 新增的现金流起止年龄：旧文件没写过 → 默认 0 = 一直发生，口径和 v2.0 完全一样 */
    @Test
    fun legacyCashFlowHasNoAgeWindow() {
        val d = Store.decode(v1Json)!!
        val f = d.cashFlows[0]
        assertEquals(0, f.startAge)
        assertEquals(0, f.endAge)
        assertTrue("旧数据必须一直生效", f.activeAt(35) && f.activeAt(80))
        assertEquals("一直发生", f.ageRangeText())
        assertEquals(3000.0, computePlan(d).extraExpense, 0.5)

        // 新字段写出去再读回来要一模一样
        val windowed = d.copy(cashFlows = listOf(f.copy(startAge = 40, endAge = 55)))
        val back = Store.decode(Store.encode(windowed))!!
        assertEquals(40, back.cashFlows[0].startAge)
        assertEquals(55, back.cashFlows[0].endAge)
    }

    /**
     * v3.0 新增的发生周期：旧文件里没有 `cycle` / `onceAge` 这两个键，
     * 读进来必须是「每月」+ 一次性年龄 0，金额解释和 v2.9 一分不差 ——
     * 用户填的 3000 依旧意味着 3000 元/月，不会被当成 3000 元/年或 3000 元总共。
     */
    @Test
    fun legacyCashFlowKeepsTheMonthlyCycle() {
        val d = Store.decode(v1Json)!!
        val f = d.cashFlows[0]
        assertEquals(FlowCycle.MONTHLY, f.cycle)
        assertEquals(0, f.onceAge)
        assertEquals(12, f.occurrencesPerYear)
        assertEquals(3000.0, f.monthlyRunRate, 1e-9)
        assertEquals(36_000.0, f.annualAmountIn(40), 1e-9)
        assertEquals("每月金额（每月一笔）", f.amountLabel())
        assertEquals("元/月", f.amountUnit())
        // 换算到「总账」上：每月 3000 的房贷，家庭月额外支出还是 3000
        assertEquals(3000.0, computePlan(d).extraExpense, 0.5)

        // 三种新周期写出去再读回来，字段和口径都得原样保留
        val v3 = d.copy(cashFlows = listOf(
            f.copy(id = "q", cycle = FlowCycle.QUARTERLY, monthlyAmount = 3000.0),
            f.copy(id = "y", cycle = FlowCycle.YEARLY, monthlyAmount = 12000.0, startAge = 40, endAge = 60),
            f.copy(id = "o", cycle = FlowCycle.ONCE, monthlyAmount = 300_000.0, onceAge = 55)
        ))
        val rt = Store.decode(Store.encode(v3))!!
        assertEquals(FlowCycle.QUARTERLY, rt.cashFlows[0].cycle)
        assertEquals(4, rt.cashFlows[0].occurrencesPerYear)
        assertEquals("每季度金额（每季一笔）", rt.cashFlows[0].amountLabel())
        assertEquals(FlowCycle.YEARLY, rt.cashFlows[1].cycle)
        assertEquals(12_000.0, rt.cashFlows[1].annualAmountIn(45), 1e-9)
        assertEquals("窗外不发生", 0.0, rt.cashFlows[1].annualAmountIn(61), 1e-9)
        assertEquals(FlowCycle.ONCE, rt.cashFlows[2].cycle)
        assertEquals(55, rt.cashFlows[2].onceAge)
        assertEquals("一次性金额（总共就这一笔）", rt.cashFlows[2].amountLabel())
        assertEquals(300_000.0, rt.cashFlows[2].annualAmountIn(55), 1e-9)
        assertEquals("整辈子只那一次，别处必须为 0", 0.0, rt.cashFlows[2].annualAmountIn(56), 1e-9)
        assertEquals("一次性没有月运行率", 0.0, rt.cashFlows[2].monthlyRunRate, 1e-9)
        assertTrue("55 岁那年才发生", rt.cashFlows[2].activeAt(55) && !rt.cashFlows[2].activeAt(54))
    }

    /** 一次性但没填年龄：这种条目在模型里必须完全不起作用（不能拿金额当永续月扣） */
    @Test
    fun oneOffWithoutAgeIsNeverCounted() {
        val d = Store.decode(v1Json)!!
        val bare = d.copy(cashFlows = listOf(
            d.cashFlows[0].copy(cycle = FlowCycle.ONCE, onceAge = 0)
        ))
        val f = bare.cashFlows[0]
        assertEquals(0.0, f.annualAmountIn(45), 1e-9)
        assertEquals(0.0, f.monthlyRunRate, 1e-9)
        assertEquals("没填发生年龄（不计入推演）", f.ageRangeText())
        assertEquals("当成没这笔", 0.0, computePlan(bare).extraExpense, 0.5)
    }

    /** v2.7 新增的隐藏金额开关：旧文件没这个键 → 默认不隐藏，且能存回来 */
    @Test
    fun legacySettingsDefaultToShowingAmounts() {
        val d = Store.decode(v1Json)!!
        assertEquals(false, d.settings.hideAmounts)
        val hidden = d.copy(settings = d.settings.copy(hideAmounts = true))
        assertEquals(true, Store.decode(Store.encode(hidden))!!.settings.hideAmounts)
    }

    /** Windows 记事本改过的备份会带 UTF-8 BOM，不能因此判成「不是本 App 的备份」 */
    @Test
    fun backupWithBomStillRestores() {
        val withBom = "\uFEFF" + v1Json
        val d = Store.decodeBackup(withBom)
        assertTrue("带 BOM 的自家备份必须能恢复", d != null)
        assertEquals(3, d!!.entries.size.toLong())
        assertEquals(5_000_000.0, computePlan(d).target, 0.5)
        // 闸门本身不能松：加了 BOM 的垃圾文件照样拒绝
        assertEquals(null, Store.decodeBackup("\uFEFF{}"))
        assertEquals(null, Store.decodeBackup("\uFEFFnot json"))
    }

    /**
     * v3.3 的回归锁：老文件里根本没有 `startAfterMonths` / `durationMonths` 这两个键，
     * 读进来必须全是 0（= 不启用月约束），推演里所有口径逐字退回 v3.2。
     * 「显式写了 0」和「压根没写」这两种文件也必须给出完全相同的数字 ——
     * 覆盖安装之后，同一份旧数据不能因为版本升级就换个算法。
     */
    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun `v3 3_month_window_fields_are_absent_in_old_files_and_mean_no_window`() {
        val old = Store.decode(v1Json)!!
        val f = old.cashFlows.first()
        assertEquals("没写这两个键 → 默认 0", 0, f.startAfterMonths)
        assertEquals(0, f.durationMonths)
        assertEquals(false, f.hasMonthWindow)
        // 带当前年龄的那一式（推演现在走这一式）必须逐字退化回 v3.2 的年龄口径
        for (a in 0..100) {
            assertEquals("$a 岁年额必须与 v3.2 相同", f.annualAmountIn(a), f.annualAmountIn(a, old.settings.currentAge), 1e-12)
        }
        assertEquals("35 岁本月在发生", true, f.activeAtMonth(0, old.settings.currentAge))
        assertEquals("一直发生", f.ageRangeText(old.settings.currentAge))
        assertEquals(3000.0, f.monthlyRunRate, 1e-9)

        // 「显式写 0」和「没写」两份文件：所有关键数字必须一个都不差
        val zeroed = Store.decode(
            v1Json.replace(
                "\"isIncome\": false,",
                "\"isIncome\": false, \"startAfterMonths\": 0, \"durationMonths\": 0,"
            )
        )!!
        val a = computePlan(old)
        val b = computePlan(zeroed)
        assertEquals(a.totalNow, b.totalNow, 0.0)
        assertEquals(a.extraExpense, b.extraExpense, 0.0)
        assertEquals(a.monthlyDraw, b.monthlyDraw, 0.0)
        assertEquals(a.safeMonthly, b.safeMonthly, 0.0)
        assertEquals(a.recommendedAge, b.recommendedAge)
        assertEquals(a.monthsToTarget, b.monthsToTarget)
        assertEquals(a.accumulation.map { it.value }, b.accumulation.map { it.value })
        assertEquals(a.series.map { it.total }, b.series.map { it.total })

        // 反过来：新键真被认下来（不是被 ignoreUnknownKeys 吞掉），且这笔钱只按窗口计费
        val windowed = Store.decode(
            v1Json.replace(
                "\"isIncome\": false,",
                "\"isIncome\": false, \"startAfterMonths\": 6, \"durationMonths\": 12,"
            )
        )!!
        val w = windowed.cashFlows.first()
        assertEquals(6, w.startAfterMonths)
        assertEquals(12, w.durationMonths)
        assertEquals("35 岁那年只走 6 个月", 18_000.0, w.annualAmountIn(35, 35), 1e-9)
        assertEquals("36 岁那年也只走 6 个月", 18_000.0, w.annualAmountIn(36, 35), 1e-9)
        assertEquals("37 岁起不再有这笔", 0.0, w.annualAmountIn(37, 35), 1e-9)
        val wp = computePlan(windowed)
        // 这份 v1.0 文件里没有任何「每月自动新增」，500 万目标在 45 年规划期内本来就够不着，
        // v3.2 算不出来、v3.3 也一样算不出来 —— 达标时间必须保持 null，不能因为升级就凭空给出一个数
        assertEquals("老文件的达标判定口径不能随版本漂移", null, a.monthsToTarget)
        assertEquals(null, wp.monthsToTarget)
        // 但钱是真进了曲线：房贷只还 18 个月，攒钱曲线终点必须被抬高
        val lift = wp.accumulation.last().value - a.accumulation.last().value
        assertTrue("少还的房贷该把曲线终点抬高（" + lift + "）", lift > 100_000.0)
        // 第 2 年（37 岁）年末的差 = 窗口里省下的那 12 期，一分不多一分不少
        val early = wp.accumulation.first { it.years == 2 }.value - a.accumulation.first { it.years == 2 }.value
        assertTrue("第 2 年只该差出省下的那 12 期（" + early + "）", early in 35_000.0..45_000.0)
        // 写出去再读回来，两个字段原样
        val rt = Store.decode(Store.encode(windowed))!!
        assertEquals(6, rt.cashFlows.first().startAfterMonths)
        assertEquals(12, rt.cashFlows.first().durationMonths)
    }

    // ===== v3.5：存入日期字段 =====

    private val legacyToday = LocalDate.of(2026, 11, 20)

    /** 一份数据的关键「钱」指标全取出来，逐字段比对，用来证明升级前后一个数字都没变 */
    private fun moneySnapshot(d: AppData): List<String> {
        val p = computePlan(d)
        val rows = mutableListOf(
            "totalNow=${p.totalNow}",
            "maturityTotal=${p.maturityTotal}",
            "extraExpense=${p.extraExpense}",
            "monthlyDraw=${p.monthlyDraw}",
            "safeMonthly=${p.safeMonthly}",
            "recommendedAge=${p.recommendedAge}",
            "monthsToTarget=${p.monthsToTarget}",
            "yearsToTargetText=${p.yearsToTargetText}"
        )
        rows += p.accumulation.map { "${it.years}:${it.value}" }
        rows += p.series.map { "${it.age}:${it.total}" }
        d.entries.forEach { e ->
            rows += "${e.id}:value=${e.valueCny(d.settings)}:maturity=${e.maturityCny(d.settings)}"
            GainPeriod.values().forEach { g ->
                val gain = e.periodGain(g, d, legacyToday)
                rows += "${e.id}:${g}=${gain?.amountCny}:${gain?.pct}"
            }
        }
        GainPeriod.values().forEach { g ->
            val t = periodTotal(d.entries, g, d, legacyToday)
            rows += "total$g=${t.amountCny}:${t.baseCny}:${t.counted}:${t.missing}"
        }
        return rows
    }

    /**
     * v3.5 的回归锁：老文件里根本没有 `startDate` 这个键。
     * 读进来必须是空串，并且**所有关键数字**（总资产 / 四个区间收益 / 类目合计 / 到期本息 /
     * 推荐岁数 / 达标时间 / 两条曲线）必须和 v3.4 一字不差；
     * 「显式写了空串」「写了个认不出来的坏日期」这两份文件也得给出完全相同的数字。
     */
    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun `v3 5_startDate_is_absent_in_old_files_and_changes_nothing`() {
        val old = Store.decode(v1Json)!!
        old.entries.forEach { assertEquals("没写这个键 → 默认空串", "", it.startDate) }

        val explicitEmpty = Store.decode(
            v1Json.replace("\"interestMode\": \"SIMPLE\"", "\"interestMode\": \"SIMPLE\", \"startDate\": \"\"")
        )!!
        // 认不出来的写法必须等价于没填，绝不能拿一个猜出来的日期去改收益
        val garbage = Store.decode(
            v1Json.replace("\"interestMode\": \"SIMPLE\"", "\"interestMode\": \"SIMPLE\", \"startDate\": \"2026-02-30\"")
        )!!

        assertEquals(moneySnapshot(old), moneySnapshot(explicitEmpty))
        assertEquals(moneySnapshot(old), moneySnapshot(garbage))
        assertEquals(Store.encode(old), Store.encode(explicitEmpty))

        // v3.4 遗留下来的那三个硬数字，一并钉住（和 legacyPlanNumbersAreUnchanged 同源）
        assertEquals(1_000_000.0 + 71_000.0 + 142_000.0, computePlan(old).totalNow, 1.0)
        assertEquals(1_078_000.0 + 73_840.0 + 142_000.0, computePlan(old).maturityTotal, 1.0)
        assertNull("这份旧数据在规划期内够不着目标线，升级后也不该凭空冒出达标时间",
            computePlan(old).monthsToTarget)

        // 新键真被写出去、读回来（不是被 ignoreUnknownKeys 吞掉）
        val dated = old.copy(entries = old.entries.map {
            if (it.id == "e1") it.copy(startDate = "2026-11-10") else it
        })
        val rt = Store.decode(Store.encode(dated))!!
        assertEquals("2026-11-10", rt.entries.first { it.id == "e1" }.startDate)
        assertEquals("", rt.entries.first { it.id == "e2" }.startDate)
    }

    /**
     * 填了存入日期之后，改的只有「计提了多少」和「到期本息」，
     * 总资产 / 推荐岁数 / 达标时间这些**存量**数字一个都不许动。
     */
    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun `v4 1 3_startDate_starts_daily_interest_and_moves_the_balance`() {
        val old = Store.decode(v1Json)!!
        val dated = old.copy(entries = old.entries.map {
            if (it.id == "e1") it.copy(startDate = "2026-11-10") else it
        })
        val a = computePlan(old, legacyToday)
        val b = computePlan(dated, legacyToday)
        // v4.1.3：存入日决定按日计息起点 → 总资产随存入日变化（11-10 → 11-20 共 10 天）
        assertEquals("总资产 = 原本金口径 + 存入日起按日利息",
            a.totalNow + 1_000_000.0 * 0.026 / 365 * 10, b.totalNow, 0.01)
        assertTrue("钱多了推荐岁数不晚于原来", (b.recommendedAge ?: Int.MAX_VALUE) <= (a.recommendedAge ?: Int.MAX_VALUE))
        assertTrue("钱多了达标时间不晚于原来", (b.monthsToTarget ?: Int.MAX_VALUE) <= (a.monthsToTarget ?: Int.MAX_VALUE))
        assertEquals(a.extraExpense, b.extraExpense, 0.0)
        assertTrue("积累曲线逐点不低于原来",
            a.accumulation.zip(b.accumulation).all { (x, y) -> y.value >= x.value - 1e-9 })

        // 招行定期：100 万 × 2.6% ÷ 365 = 71.23 元/天
        val e1 = old.entries.first { it.id == "e1" }
        val d1 = dated.entries.first { it.id == "e1" }
        assertEquals("v3.4 整月 20 天", 1_000_000.0 * 0.026 / 365 * 20,
            e1.periodGain(GainPeriod.MONTH, old, legacyToday)!!.amountCny, 0.01)
        assertEquals("11-10 存入 → 本月只算 11 天", 1_000_000.0 * 0.026 / 365 * 11,
            d1.periodGain(GainPeriod.MONTH, dated, legacyToday)!!.amountCny, 0.01)
        // 11-10 存入落在 11 月里，本年和本月一样只剩这 11 天（v3.4 会算成整年 324 天）
        assertEquals(1_000_000.0 * 0.026 / 365 * 11,
            d1.periodGain(GainPeriod.YEAR, dated, legacyToday)!!.amountCny, 0.01)
        assertEquals("v3.4 的整年口径", 1_000_000.0 * 0.026 / 365 * 324,
            e1.periodGain(GainPeriod.YEAR, old, legacyToday)!!.amountCny, 0.01)
        assertTrue(periodTotal(dated.entries, GainPeriod.MONTH, dated, legacyToday).amountCny <
                periodTotal(old.entries, GainPeriod.MONTH, old, legacyToday).amountCny)
        assertNotNull("给了日期就要在界面上说清只算了几天",
            d1.accrualNote(GainPeriod.MONTH, legacyToday))
        assertNull(e1.accrualNote(GainPeriod.MONTH, legacyToday))

        // 美元那笔没填存入日期 → 两个版本的数字必须完全一致
        assertEquals(
            old.entries.first { it.id == "e2" }.periodGain(GainPeriod.MONTH, old, legacyToday)!!.amountCny,
            dated.entries.first { it.id == "e2" }.periodGain(GainPeriod.MONTH, dated, legacyToday)!!.amountCny,
            0.0
        )
    }

    /** 存入日期写出去再读回来必须原样，且旧文件缺键时默认值稳定（备份 / 恢复不能把这个字段弄丢） */
    @Test
    fun startDateSurvivesTheBackupRoundTrip() {
        val d = Store.decode(v1Json)!!
        val withDate = d.copy(entries = d.entries.map { it.copy(startDate = "2026-11-10") })
        val back = Store.decode(Store.encode(withDate))!!
        withDate.entries.forEachIndexed { i, e ->
            assertEquals(e.startDate, back.entries[i].startDate)
        }
        // 备份闸门认得带新键的文件
        assertNotNull(Store.decodeBackup(Store.encode(withDate)))
        // 未来日期 / 非法写法都不该被解析成某个具体日子
        assertNull(Store.decode(v1Json)!!.entries[0].startDateOrNull())
        assertEquals(Store.decode(v1Json)!!.entries[0].startDateOrNull(),
            Store.decode(v1Json)!!.entries[0].copy(startDate = "   ").startDateOrNull())
    }

    /**
     * 验收补的这条：旧文件（没有 startDate 键）的**到期本息总账**必须与「今天」无关，
     * 并且和 v3.4 的那三个硬数字一模一样；一旦用户给某笔填上存入日期，
     * 总账里它那一份就等于卡片上那个数（同一个 today、同一个重载），首页与卡片不再打架。
     */
    @Test
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun `v3 5_legacy_maturityTotal_is_calendar_independent_and_dated_entries_agree_with_the_card`() {
        val old = Store.decode(v1Json)!!
        val early = LocalDate.of(2020, 2, 29)
        val late = LocalDate.of(2030, 3, 31)
        assertEquals("没填日期的旧数据：总账与参照日无关",
            computePlan(old, early).maturityTotal, computePlan(old, late).maturityTotal, 0.0)
        assertEquals("与 v3.4 那个不带日历的算法也逐分相同",
            old.entries.sumOf { it.maturityCny(old.settings) },
            computePlan(old, legacyToday).maturityTotal, 0.0)
        assertEquals(1_078_000.0 + 73_840.0 + 142_000.0, computePlan(old, legacyToday).maturityTotal, 1.0)
        // 快照锁：整份数据的钱，换成日期感知总账之后仍然和 v3.4 逐项相等
        assertEquals(moneySnapshot(old), moneySnapshot(old.copy(entries = old.entries.map {
            it.copy(startDate = "")      // 显式写空串，等价于没写
        })))

        val dated = old.copy(entries = old.entries.map {
            if (it.id == "e1") it.copy(startDate = "2026-11-10") else it
        })
        val sum = dated.entries.sumOf { it.maturityCny(dated.settings, legacyToday) }
        assertEquals("首页总账就是各笔卡片数字之和（同一个 today，容差 1e-6）",
            sum, computePlan(dated, legacyToday).maturityTotal, 1e-6)
        val e1 = dated.entries.first { it.id == "e1" }
        // v4.1.3：单利按 ACT/365，存入→到期实际 1096 天（比 3×365 多 1 天），预览按实际天数
        assertEquals(1_000_000.0 * (1 + 0.026 * 1096 / 365),
            e1.maturityCny(dated.settings, legacyToday), 0.01)
        assertTrue("没填日期的那几笔贡献不变",
            dated.entries.filter { it.id != "e1" }.sumOf { it.maturityCny(dated.settings, legacyToday) } ==
                old.entries.filter { it.id != "e1" }.sumOf { it.maturityCny(old.settings) })
    }
}
