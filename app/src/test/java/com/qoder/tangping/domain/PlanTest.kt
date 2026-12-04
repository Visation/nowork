package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Child
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * 校验「每月可支取金额」的推算链条：
 * 总资产 → 刨除应急基金/教育金/压岁钱/零花钱 → 增长型年金 → 每年递减到 0
 */
class PlanTest {

    private fun sampleData(flows: List<CashFlowItem> = emptyList()) = AppData(
        settings = Settings(
            currentAge = 35, planUntilAge = 80, city = "成都", householdSize = 3,
            children = listOf(Child(id = "k1", name = "大宝", age = 8)),
            perCapitaMonthlyCost = 3000.0, emergencyMonths = 6,
            annualReturn = 3.0, inflation = 2.5, usdToCny = 7.1
        ),
        entries = listOf(
            AssetEntry(
                categoryId = Builtins.BANK, name = "招行定期", bankName = "招商银行",
                amount = 1_000_000.0, annualRate = 2.6, years = 3.0, interestMode = InterestMode.SIMPLE
            ),
            AssetEntry(
                categoryId = Builtins.BANK, name = "美元定存", currency = Currency.USD,
                amount = 10_000.0, annualRate = 4.0, years = 1.0
            ),
            AssetEntry(
                categoryId = Builtins.STOCK, name = "某A股",
                shares = 1000.0, pricePerShare = 12.5
            ),
            AssetEntry(
                categoryId = Builtins.ALIPAY, name = "余额宝", amount = 500_000.0,
                annualRate = 3.2, years = 1.0, interestMode = InterestMode.COMPOUND
            )
        ),
        cashFlows = flows
    )

    @Test
    fun totalConvertsUsdAndUsesMarketValue() {
        val plan = computePlan(sampleData())
        // 100万 + 1万USD×7.1 + 1000股×12.5 + 50万
        assertEquals(1_583_500.0, plan.totalNow, 1.0)
    }

    @Test
    fun maturityUsesSimpleAndCompoundInterest() {
        val plan = computePlan(sampleData())
        // 100万×(1+2.6%×3) + 7.1万×1.04 + 50万×1.032 + 1.25万
        assertEquals(1_680_340.0, plan.maturityTotal, 1.0)
    }

    @Test
    fun reservesAreExcludedFromDrawable() {
        val plan = computePlan(sampleData())
        assertEquals(54_000.0, plan.emergency, 0.5)          // 3000×3人×6月
        assertEquals(416_000.0, plan.kidTotal, 0.5)         // 教育30万 + 压岁钱2万 + 零花钱9.6万（10年）
        assertEquals(1_113_500.0, plan.drawable, 1.0)
    }

    @Test
    fun monthlyDrawMatchesGrowingAnnuity() {
        val plan = computePlan(sampleData())
        assertEquals(45, plan.yearsPlanned)
        assertEquals(2301.66, plan.monthlyDraw, 1.0)
    }

    @Test
    fun drawablePotEmptiesAroundPlanAge() {
        val plan = computePlan(sampleData())
        assertEquals(80, plan.series.last().age)
        assertEquals(0.0, plan.series.last().free, 500.0)
        assertEquals(null, plan.depleteAge)
    }

    /**
     * v2.9 修复一：`monthlyPayment` 以前按「月利率 = 年化 ÷ 12、每月付一次」解，
     * 而 `project()` 是**每年**滚一次收益、每年末取 `12 × C × (1+通胀)^t`。
     * 月复利的有效年利率 (1+gr/12)^12 比 1+gr 高，解出来的支取额系统性偏大，
     * 模拟到最后一年余额被推成负数 → 首页误报「本金提前耗尽」、costOk 判 false、推荐岁数往后推。
     * 这一条把两者钉在同一个模型上。
     */
    @Test
    fun sizedDrawUsesTheSameAnnualModelAsTheProjection() {
        val plan = computePlan(barePot(8_000_000.0, ret = 6.0, infl = 2.5, until = 80))
        // 同模型解出来的月支取额（pv ÷ (12 × Σ q^k), q = 1.025/1.06）
        assertEquals(29211.27, plan.monthlyDraw, 1.0)
        // 老口径的解是 29320.67，比这个高 0.37%，正好够把最后一年推成负数
        assertTrue("不该退回老口径的偏大支取额", plan.monthlyDraw < 29320.0)
        assertEquals("按这个支取额一路取到 80 岁不会提前见底", null, plan.depleteAge)
        assertTrue("现金流判据应当过关", plan.atToday.costOk)
        assertTrue("没设目标线时两条判据一起过关", plan.atToday.ok)
        assertEquals("既然现在就能躺，推荐岁数就是当前年龄", 35, plan.recommendedAge)
        assertEquals("最后一年基本取空", 0.0, plan.series.last().free, plan.drawable * 1e-6 + 1.0)
    }

    /**
     * 上面那个误判不是巧合：把 (年化 × 通胀 × 规划年限) 扫一遍，
     * v2.8 的老公式在 240 组里有 **80 组**会让模拟出现「提前耗尽」，换成同模型后一组都不剩。
     */
    @Test
    fun gridOfReturnInflationHorizonNeverFalselyDepletes() {
        var checked = 0
        listOf(0.0, 1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 12.0).forEach { ret ->
            listOf(0.0, 1.0, 2.5, 4.0, 6.0).forEach { infl ->
                listOf(10, 20, 30, 40, 45, 50).forEach { n ->
                    val plan = computePlan(barePot(7_946_000.0, ret = ret, infl = infl, until = 35 + n))
                    checked++
                    assertTrue("r=$ret g=$infl n=$n 误报提前见底（${plan.depleteAge}）", plan.depleteAge == null)
                    assertTrue("r=$ret g=$infl n=$n costOk 应为 true", plan.atToday.costOk)
                    assertEquals("r=$ret g=$infl n=$n 推荐岁数应就是当前年龄", 35, plan.recommendedAge)
                    // 取到规划年龄时基本清零：既不该剩一大笔（解小了），也不该是负数（解大了）
                    assertTrue("r=$ret g=$infl n=$n 期末残值越界：${plan.series.last().free}",
                        abs(plan.series.last().free) < plan.drawable * 1e-6 + 1.0)
                }
            }
        }
        assertEquals(240, checked)
    }

    /** 只有一笔生息资产、没有目标线 / 开销 / 应急金 / 孩子的最小配置，用来单测支取模型本身 */
    private fun barePot(assets: Double, ret: Double, infl: Double, until: Int) = AppData(
        settings = Settings(
            currentAge = 35, lieFlatAge = 45, planUntilAge = until, city = "县城",
            householdSize = 3, perCapitaMonthlyCost = 0.0, emergencyMonths = 6, emergencyFund = 0.0,
            children = emptyList(), customTarget = 0.0, cityTargets = emptyList(),
            annualReturn = ret, inflation = infl
        ),
        entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "一笔钱", amount = assets))
    )

    @Test
    fun balanceDeclinesMonotonicallyAfterKidsAreGrown() {
        val plan = computePlan(sampleData())
        val frees = plan.series.map { it.free }
        assertTrue(frees.max() >= frees.first())
        assertTrue(frees.last() < frees[20])
    }

    /**
     * v3.0 改口径：额外收支**只在本金这本账里走一遍**，不再加到「每月可花」上。
     *
     * 老断言写的是 `safeMonthly == monthlyDraw + netExtraFirst` —— 那正是 bug 本身：
     * 房贷那 3000/月既已经从可支取池扣过一次，又被当成「可花要减掉的一笔」再加回判据，
     * 同一笔钱算两遍，于是「每月还要再多存」被解到上百万。现在钉住新口径：
     * 可花 == 本金支取，净进账的作用是**让本金更经得取**（抬高支取额），而不是加在支取额外面。
     */
    @Test
    fun extraIncomeAndExpenseShiftMonthlyDraw() {
        val flows = listOf(
            CashFlowItem(id = "i1", name = "房租收入", monthlyAmount = 5000.0, isIncome = true),
            CashFlowItem(id = "e1", name = "房贷", monthlyAmount = 3000.0, isIncome = false)
        )
        val plan = computePlan(sampleData(flows))
        assertEquals(5000.0, plan.extraIncome, 0.5)
        assertEquals(3000.0, plan.extraExpense, 0.5)
        val b = plan.drawBase
        assertEquals("可花就是本金支取那笔，净现金流不再叠在外面", b.monthlyFirst, b.monthlyUsable, 1e-9)
        assertTrue("净现金流 2000/月，滚到支取起点那年是 ${b.netExtraFirst}", b.netExtraFirst >= 2000.0)
        assertTrue("净进账应当抬高可花，而不是加在可花外面",
            b.monthlyUsable > checkLieFlatAt(sampleData(), b.startAge).monthlyUsable)
    }

    /**
     * v3.0 主修复的证据（可逐字核对的那种）：本金 200 万、45 岁躺、无应急金无孩子时，
     * 每月 +1000 的进账让「每月能从本金取」**正好**多 1000。
     *
     * 为什么应当正好是 1000：这笔进账每年 1.2 万，按推演同样的 (1+通胀)^t / (1+收益)^t
     * 进出本金，它的现值 = 12 × 1000 × Σq^k，摊回月额就是 1000 —— 一分不多（没算两遍）、
     * 一分不少（没有漏扣）。v2.9 的 headline 靠 `monthlyFirst + netExtraFirst` 拼出同一个数，
     * 但判据里的 `monthlyFirst` 却是按「整笔本金只付生活费」解的，两者不同源，于是自相矛盾。
     */
    @Test
    fun constantNetFlowRaisesTheDrawByExactlyItsOwnRunRate() {
        val d = AppData(
            settings = Settings(
                currentAge = 45, lieFlatAge = 45, planUntilAge = 80, city = "县城",
                householdSize = 1, perCapitaMonthlyCost = 2000.0, emergencyMonths = 0,
                annualReturn = 3.0, inflation = 2.5, customTarget = 3_000_000.0
            ),
            entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "全部", amount = 2_000_000.0))
        )
        val plain = checkLieFlatAt(d, 45)
        val rent = checkLieFlatAt(d.copy(cashFlows = listOf(
            CashFlowItem(id = "r", name = "房租", monthlyAmount = 1000.0, isIncome = true)
        )), 45)
        val mortgage = checkLieFlatAt(d.copy(cashFlows = listOf(
            CashFlowItem(id = "m", name = "房贷", monthlyAmount = 1000.0, isIncome = false)
        )), 45)
        assertEquals("进账 1000/月 -> 每月可取正好多 1000", 1000.0, rent.monthlyFirst - plain.monthlyFirst, 0.01)
        assertEquals("支出 1000/月 -> 每月可取正好少 1000", -1000.0, mortgage.monthlyFirst - plain.monthlyFirst, 0.01)
        assertEquals("可花不再另外加一遍", rent.monthlyFirst, rent.monthlyUsable, 1e-9)
        assertEquals("净进账摊到每月就是它自己", 1000.0, rent.netExtraFirst, 0.01)
        assertTrue("按解出来的支取额取到 80 岁不会把本金取穿", rent.depleteAge == null && mortgage.depleteAge == null)
    }

    @Test
    fun cityTargetAndCustomTarget() {
        val byCity = computePlan(sampleData())
        assertEquals(5_000_000.0, byCity.target, 0.5)
        assertEquals(0.3167, byCity.progress, 0.001)

        val custom = computePlan(
            sampleData().let { d -> d.copy(settings = d.settings.copy(customTarget = 2_000_000.0)) }
        )
        assertEquals(2_000_000.0, custom.target, 0.5)
        assertEquals("自定义金额", custom.targetSource)
    }

    @Test
    fun householdSizeDrivesLivingCost() {
        val plan = computePlan(sampleData())
        assertEquals(9000.0, plan.householdMonthlyCost, 0.5)
        assertTrue(plan.safeMonthly < plan.householdMonthlyCost)  // 该样例还不能躺平
    }

    // ---------- 每月自动新增 ----------

    private fun withMonthlyAdd(monthlyAdd: Double) = sampleData().let { d ->
        d.copy(entries = d.entries.map {
            if (it.categoryId == Builtins.ALIPAY) it.copy(monthlyAdd = monthlyAdd) else it
        })
    }

    /** 只改躺平目标金额（其余同 sampleData），用来单独测「目标线」这一条判据 */
    private fun withTarget(target: Double, monthlyAdd: Double = 0.0) = sampleData().let { d ->
        d.copy(
            settings = d.settings.copy(customTarget = target),
            entries = if (monthlyAdd == 0.0) d.entries else d.entries.map {
                if (it.categoryId == Builtins.ALIPAY) it.copy(monthlyAdd = monthlyAdd) else it
            }
        )
    }

    @Test
    fun maturityIncludesMonthlyContributions() {
        val s = sampleData().settings
        val e = AssetEntry(
            categoryId = Builtins.ALIPAY, name = "零存整取", amount = 1_000_000.0,
            annualRate = 3.0, years = 10.0, interestMode = InterestMode.COMPOUND, monthlyAdd = 5000.0
        )
        val principal = 1_000_000.0 * 1.03.pow(10)
        val rm = 0.03 / 12
        val adds = 5000.0 * ((1.0 + rm).pow(120) - 1.0) / rm
        assertEquals(principal + adds, e.maturityCny(s), 1.0)
    }

    @Test
    fun contributionsWithoutTermAreNotProjected() {
        val s = sampleData().settings
        val e = AssetEntry(categoryId = Builtins.ALIPAY, name = "没填期限", amount = 100_000.0, monthlyAdd = 3000.0)
        assertEquals(100_000.0, e.maturityCny(s), 0.5)
    }

    @Test
    fun monthlyAddTotalConvertsUsd() {
        val d = sampleData().let { x ->
            x.copy(entries = x.entries + AssetEntry(
                categoryId = Builtins.BANK, name = "美元账户", currency = Currency.USD,
                amount = 1000.0, monthlyAdd = 200.0
            ))
        }
        val plan = computePlan(d)
        assertEquals(200.0 * 7.1, plan.monthlyAddTotal, 1.0)
    }

    @Test
    fun monthsToTargetMatchesMonthByMonthSimulation() {
        val plan = computePlan(withTarget(2_500_000.0, 5_000.0))
        assertEquals(5000.0, plan.monthlyAddTotal, 0.5)

        // v2.2：目标线是固定金额，不随通胀上浮
        val rm = 0.03 / 12
        var v = plan.totalNow
        var m = 0
        while (m < 45 * 12) {
            v = v * (1.0 + rm) + 5000.0
            m++
            if (v >= plan.target) break
        }
        assertEquals(m.toLong(), (plan.monthsToTarget ?: -1).toLong())
        assertTrue(plan.monthsToTarget!! > 0)
        assertTrue(plan.yearsToTargetText!!.contains("年"))

        // 曲线终点应该刚过那条固定目标线
        val last = plan.accumulation.last()
        assertTrue(last.value >= plan.target)

        // 目标固定后，成都 500 万那份样例也追得上了，只是比 250 万晚
        val slower = computePlan(withMonthlyAdd(5000.0))
        assertNotNull(slower.monthsToTarget)
        assertTrue("500 万比 250 万晚（${plan.monthsToTarget} → ${slower.monthsToTarget}）",
            slower.monthsToTarget!! > plan.monthsToTarget!!)
        assertTrue("仍在 35→80 的规划范围内", slower.monthsToTarget!! <= 45 * 12)
    }

    /** 一分钱不存、只靠收益滚存也能摸到固定目标线；收益为 0 才是真的没日期 */
    @Test
    fun returnsAloneCanReachTargetWhenTheyBeatInflation() {
        val d = sampleData().let {
            it.copy(settings = it.settings.copy(annualReturn = 6.0, inflation = 2.0, customTarget = 2_000_000.0))
        }
        val plan = computePlan(d)
        assertEquals(0.0, plan.monthlyAddTotal, 0.5)
        assertNotNull("6% 收益追固定的 200 万，总该追得上", plan.monthsToTarget)
        assertTrue(plan.monthsToTarget!! > 0)

        // 目标固定，收益低一点也追得上，只是慢很多
        val slow = computePlan(d.let { it.copy(settings = it.settings.copy(annualReturn = 1.5)) })
        assertTrue("1.5% 比 6% 慢（${plan.monthsToTarget} → ${slow.monthsToTarget}）",
            slow.monthsToTarget!! > plan.monthsToTarget!!)

        // 不存钱、又没有收益 → 永远追不上
        val stuck = computePlan(d.let { it.copy(settings = it.settings.copy(annualReturn = 0.0)) })
        assertNull(stuck.monthsToTarget)
    }

    @Test
    fun zeroContributionNeedsReturnsToReachTheFixedTarget() {
        val plan = computePlan(sampleData())
        assertEquals(0.0, plan.monthlyAddTotal, 0.5)
        // v2.2：目标线固定，3% 滚利也能在规划期内摸到 500 万，只是要很久
        assertNotNull(plan.monthsToTarget)
        assertTrue("要二十年以上（${plan.monthsToTarget} 个月）", plan.monthsToTarget!! > 20 * 12)
        assertNotNull(plan.yearsToTargetText)

        val flat = computePlan(sampleData().let { it.copy(settings = it.settings.copy(annualReturn = 0.0)) })
        assertNull("不存钱又不生息，就没有达标日期", flat.monthsToTarget)
        assertNull(flat.yearsToTargetText)
    }

    @Test
    fun alreadyAtTargetNeedsZeroMonths() {
        val plan = computePlan(
            sampleData().let { d ->
                d.copy(
                    entries = d.entries.map { it.copy(amount = it.amount * 4, monthlyAdd = 1000.0) },
                    settings = d.settings.copy(customTarget = 1_000_000.0)
                )
            }
        )
        assertTrue(plan.totalNow >= plan.target)
        assertTrue(plan.monthsToTarget == 0)
        assertEquals("已达成", plan.yearsToTargetText)
    }

    @Test
    fun jsonRoundTripKeepsEverything() {
        val d = withMonthlyAdd(2000.0)
        val back = com.qoder.tangping.data.Store.decode(com.qoder.tangping.data.Store.encode(d))
        assertTrue(back != null)
        assertEquals(d.entries.size.toLong(), back!!.entries.size.toLong())
        assertEquals(2000.0, back.entries.first { it.categoryId == Builtins.ALIPAY }.monthlyAdd, 0.5)
        assertEquals(d.settings.cityTargets.size.toLong(), back.settings.cityTargets.size.toLong())
        assertEquals(d.settings.usdToCny, back.settings.usdToCny, 0.001)
        assertEquals(computePlan(back).totalNow, computePlan(d).totalNow, 1.0)
    }

    // ---------- 计划躺平岁数 / 推荐躺平岁数 ----------

    private fun withAges(lieFlatAge: Int, currentAge: Int = 35, planUntilAge: Int = 80) =
        sampleData().let { d ->
            d.copy(settings = d.settings.copy(lieFlatAge = lieFlatAge, currentAge = currentAge, planUntilAge = planUntilAge))
        }

    /** 把体检函数用在「今天」这个年龄上，结果必须和首页那套数字一模一样 */
    @Test
    fun checkAtCurrentAgeMatchesPlanNumbers() {
        val d = sampleData()
        val plan = computePlan(d)
        val ck = checkLieFlatAt(d, d.settings.currentAge)
        assertEquals(plan.emergency, ck.emergency, 0.5)
        assertEquals(plan.kidTotal, ck.kidReserve, 0.5)
        assertEquals(plan.drawable, ck.drawable, 0.5)
        assertEquals(plan.monthlyDraw, ck.monthlyFirst, 0.5)
        assertEquals(plan.householdMonthlyCost, ck.costAt, 0.5)
        assertEquals(plan.monthlyDraw + plan.extraIncome - plan.extraExpense, ck.monthlyUsable, 0.5)
        assertEquals(plan.depleteAge, ck.depleteAge)
        assertEquals(plan.series.size.toLong(), ck.series.size.toLong())
        assertEquals(plan.series.last().free, ck.series.last().free, 1.0)
        assertEquals(plan.totalNow, ck.assets, 1.0)
    }

    @Test
    fun lieFlatAgeIsClampedBetweenCurrentAndPlanUntil() {
        assertEquals(79, computePlan(withAges(200)).lieFlatAge)     // 最多比「躺平到」早一年
        assertEquals(35, computePlan(withAges(20)).lieFlatAge)      // 不能早于当前年龄
        assertEquals(45, computePlan(withAges(45)).lieFlatAge)
        // 默认值 45 落在样例的 35…80 之间
        assertEquals(45, computePlan(sampleData()).lieFlatAge)
    }

    @Test
    fun recommendedAgeIsTheFirstFeasibleOne() {
        // 目标线定在 120 万（今天就已经越过），这样卡住年龄的只有现金流
        val d = withTarget(1_200_000.0)
        val plan = computePlan(d)
        val rec = plan.recommended
        assertTrue("这个样例总能找到一个能撑住的年龄", rec != null)
        assertTrue("推荐年龄必须自己通过体检", rec!!.ok)
        assertTrue("不能推荐在当前年龄之前", rec.startAge >= d.settings.currentAge)
        assertTrue("必须给躺平后留出至少一年", rec.startAge < d.settings.planUntilAge)
        if (rec.startAge > d.settings.currentAge) {
            val oneYearEarlier = checkLieFlatAt(d, rec.startAge - 1)
            assertTrue("更早一年就不成立了", !oneYearEarlier.ok)
        }
        // 推荐年龄之后一年年推后，只会有更多本金，不该突然不行
        assertTrue(checkLieFlatAt(d, rec.startAge + 3).ok)
    }

    /** 攒钱期用同一个三池模型：教育金照常在预留池里扣，多存的钱要滚够年数 */
    @Test
    fun biggerMonthlyAddPullsTheRecommendedAgeEarlier() {
        val none = computePlan(withTarget(1_200_000.0)).recommendedAge!!
        val lots = computePlan(withTarget(1_200_000.0, 20_000.0)).recommendedAge!!
        assertTrue("每月多存 2 万应该明显提前（$none → $lots）", lots < none)
    }

    @Test
    fun requiredExtraMonthlyAddActuallyFixesThePlanAge() {
        val d = sampleData()
        val base = d.entries.sumOf { it.monthlyAddCny(d.settings) }
        assertTrue(checkLieFlatAt(d, 50).drawable > 0.0)
        assertTrue(!checkLieFlatAt(d, 50).ok)          // 50 岁躺还撑不住

        val req = requiredExtraMonthlyAddFor(d, 50)
        assertTrue(req != null)
        assertTrue(req!! > 0.0)
        assertTrue("按这个增量补上就该够了", checkLieFlatAt(d, 50, base + req).ok)
        assertTrue("少存一成就不该算通过", !checkLieFlatAt(d, 50, base + req * 0.9).ok)
    }

    @Test
    fun noExtraSavingHelpsWhenLyingFlatAlreadyThisYear() {
        val d = sampleData()
        assertEquals(null, requiredExtraMonthlyAddFor(d, d.settings.currentAge))
        assertEquals(null, requiredExtraMonthlyAddFor(d, 20))
    }

    @Test
    fun hopelessSetupRecommendsNothing() {
        val d = sampleData().let {
            it.copy(
                settings = it.settings.copy(perCapitaMonthlyCost = 20_000.0),
                entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "只有一点点", amount = 10_000.0))
            )
        }
        val plan = computePlan(d)
        assertEquals(null, plan.recommendedAge)
        assertTrue(!plan.atPlanAge.ok)
        assertTrue(plan.atPlanAge.monthlySurplus < 0.0)
    }

    // ===== 攒钱策略：要多攒多少才躺得平 =====

    /** 和 sampleData 同形、可整体缩放资产的数据，用来造「只差一点点」的场景 */
    private fun scaledData(scale: Double, lieFlatAge: Int, customTarget: Double = 5_000_000.0) = AppData(
        settings = Settings(
            currentAge = 35, lieFlatAge = lieFlatAge, planUntilAge = 80, city = "成都",
            customTarget = customTarget, householdSize = 3,
            children = listOf(Child(id = "k1", name = "大宝", age = 8)),
            perCapitaMonthlyCost = 3000.0, emergencyMonths = 6,
            annualReturn = 3.0, inflation = 2.5, usdToCny = 7.1
        ),
        entries = listOf(
            AssetEntry(
                categoryId = Builtins.BANK, name = "工行", amount = 800_000.0 * scale,
                annualRate = 2.5, interestMode = InterestMode.COMPOUND, monthlyAdd = 5000.0
            ),
            AssetEntry(categoryId = Builtins.ALIPAY, name = "余额宝", amount = 200_000.0 * scale, monthlyAdd = 2000.0)
        )
    )


    @Test
    fun strategyCoversPlanAgeAndEarlierTargets() {
        val d = withTarget(1_200_000.0, 5_000.0)
        val st = lieFlatStrategy(d)
        assertEquals(d.settings.currentAge, st.currentAge)
        assertEquals(d.settings.lieFlatAge, st.planAge)
        assertEquals("一分不加的最早岁数就是首页的推荐岁数", computePlan(d).recommendedAge, st.baseAge)
        assertNotNull("这份数据推得出年龄，才能测「比推算再早 1/3/5 年」那几行", st.baseAge)
        assertTrue("计划岁那年要出现在表里", st.rows.any { it.targetAge == d.settings.lieFlatAge })
        assertTrue("目标岁数都要在当前年龄之后", st.rows.all { it.targetAge > st.currentAge })
        assertTrue("要按岁数从小到大排", st.rows.map { it.targetAge } == st.rows.map { it.targetAge }.sorted())
        st.rows.forEach { assertEquals((it.targetAge - st.currentAge).toDouble(), it.yearsToGo.toDouble(), 0.0) }
    }

    /** 反解出来的数拿去复检必须真能撑住，否则卡片上的数字没意义 */
    @Test
    fun strategyMonthlyNumberActuallyWorks() {
        val d = sampleData()
        val base = d.entries.sumOf { it.monthlyAddCny(d.settings) }
        val st = lieFlatStrategy(d)
        st.rows.filter { it.monthlyExtra != null }.forEach { r ->
            assertTrue("${r.targetAge} 岁按每月 +${r.monthlyExtra} 应该能撑住",
                checkLieFlatAt(d, r.targetAge, base + r.monthlyExtra!!).ok)
            assertTrue("少攒 5% 就不该通过",
                !checkLieFlatAt(d, r.targetAge, base + r.monthlyExtra!! * 0.95).ok)
        }
        st.rows.filter { it.yearlyExtra != null }.forEach { r ->
            assertTrue("${r.targetAge} 岁按每年 +${r.yearlyExtra} 应该能撑住",
                checkLieFlatAt(d, r.targetAge, null, r.yearlyExtra!!).ok)
        }
    }

    /**
     * 真实需求小于 1000/月时，老的二分把下界硬设成 hi/2=500，会返回 500.0000004 这种假数字；
     * 现在从 0 开始夹区间，答案必须明显小于 500 而且少攒一成就不成立。
     * 目标线故意设成 20 万（今天就早已越过），让「够不够花」成为唯一的约束，才能量出这个小额。
     */
    @Test
    fun strategyTopUpBelowOneThousandIsNotClamped() {
        val d = scaledData(1.05, 58, customTarget = 200_000.0)
        val base = d.entries.sumOf { it.monthlyAddCny(d.settings) }
        val req = requiredExtraMonthlyAddFor(d, 58)
        assertTrue(req != null)
        assertTrue("不该被区间下界夹住：$req", req!! > 1.0 && req < 499.0)
        assertTrue("按这个增量 58 岁能撑住", checkLieFlatAt(d, 58, base + req).ok)
        assertTrue("少攒一成就不成立", !checkLieFlatAt(d, 58, base + req * 0.9).ok)
        val yearly = requiredExtraYearlyAddFor(d, 58)
        assertTrue("每年那列≈每月×12（$yearly vs ${req * 12}）",
            abs(yearly!! - req * 12.0) <= req * 12.0 * 0.02)
    }

    /** 模型里每月新增就是按年一次性滚入，所以两列必须约等于 12 倍关系 */
    @Test
    fun strategyYearlyIsAboutTwelveMonthly() {
        val st = lieFlatStrategy(sampleData())
        st.rows.filter { it.monthlyExtra != null && it.yearlyExtra != null }.forEach { r ->
            assertTrue("${r.targetAge} 岁：每月×12 与每年应接近（${r.monthlyExtra} vs ${r.yearlyExtra}）",
                abs(r.yearlyExtra!! - r.monthlyExtra!! * 12.0) <= r.yearlyExtra!! * 0.02)
        }
    }

    @Test
    fun strategySpeedTableIsMonotonicAndNeverWorseThanBase() {
        // 目标线 120 万（今天就够上）、每月自动新增 5000：这样卡住年龄的是现金流，表里才有梯度可看
        val st = lieFlatStrategy(withTarget(1_200_000.0, 5_000.0))
        assertEquals(4, st.speeds.size)
        assertEquals(500.0, st.speeds[0].monthlyExtra, 1e-9)
        assertEquals(5000.0, st.speeds[3].monthlyExtra, 1e-9)
        assertNotNull("这份数据应该推得出基准年龄", st.baseAge)
        // 多攒钱只会让岁数更早（或持平），null 只可能出现在攒得少的那几档
        val ages = st.speeds.map { it.age ?: Int.MAX_VALUE }
        assertTrue("多攒不该让岁数变晚：$ages", ages == ages.sortedDescending())
        st.baseAge?.let { base ->
            assertTrue("每月多攒 5000 至少不该比原计划更晚", (st.speeds[3].age ?: base) <= base)
        }
    }

    @Test
    fun strategyOnHopelessDataStillAnswers() {
        val d = sampleData().let {
            it.copy(
                settings = it.settings.copy(perCapitaMonthlyCost = 20_000.0),
                entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "只有一点点", amount = 10_000.0))
            )
        }
        val st = lieFlatStrategy(d)
        assertEquals("一分不加，一直到 79 岁都撑不住", null, st.baseAge)
        assertTrue("每月多攒 500、1000 救不了 6 万/月的窟窿", st.speeds.take(2).all { it.age == null })
        assertTrue("能救回来也得攒到很晚：${st.speeds.map { it.age }}",
            st.speeds.mapNotNull { it.age }.all { it >= 70 })
        val base = d.entries.sumOf { it.monthlyAddCny(d.settings) }
        val row = st.rows.first()
        assertTrue("计划岁那年只剩天文数字的方案：${row.monthlyExtra}", (row.monthlyExtra ?: 0.0) > 100_000.0)
        assertTrue("但给出的数字必须真能撑住", checkLieFlatAt(d, row.targetAge, base + row.monthlyExtra!!).ok)
    }

    @Test
    fun strategyOnAlreadyEnoughDataGivesNoExtra() {
        val d = sampleData().let {
            it.copy(entries = listOf(
                AssetEntry(categoryId = Builtins.BANK, name = "够了", amount = 30_000_000.0)
            ))
        }
        val st = lieFlatStrategy(d)
        assertTrue("钱够了就应该今年能躺", st.baseAge != null && st.baseAge <= d.settings.currentAge)
        st.rows.forEach { assertTrue("已经够躺就不需要额外增量：${it.targetAge}", it.monthlyExtra == null) }
        st.speeds.forEach { assertEquals(st.baseAge, it.age) }
    }

    /**
     * 「—」有两种含义：按现在的节奏就够了 / 多攒也够不着。
     * 界面上靠 alreadyEnough 区分，所以这个标记必须和实际是否可行一致。
     */
    @Test
    fun strategyTellsEnoughApartFromHopeless() {
        val enough = sampleData().let {
            it.copy(settings = it.settings.copy(lieFlatAge = 60),
                entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "够了", amount = 30_000_000.0)))
        }
        lieFlatStrategy(enough).rows.forEach { r ->
            assertTrue("${r.targetAge} 岁该标成「已够」", r.alreadyEnough)
            assertNull("${r.targetAge} 岁不该要增量", r.monthlyExtra)
        }

        val hopeless = sampleData().let {
            it.copy(
                settings = it.settings.copy(
                    currentAge = 30, lieFlatAge = 35, planUntilAge = 90,
                    householdSize = 3, perCapitaMonthlyCost = 400_000.0
                ),
                entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "杯水车薪", amount = 100_000.0))
            )
        }
        val st = lieFlatStrategy(hopeless)
        assertTrue("开销大到一分不加时应该试不出任何年龄", st.baseAge == null)
        val r = st.rows.first { it.targetAge == 35 }
        assertFalse("35 岁不是「已够」", r.alreadyEnough)
        assertFalse("多攒也追不上：每月要补的量超过 200 万", r.feasible)
        assertNull(r.monthlyExtra)
        assertNull(r.yearlyExtra)
    }

    // ===== v2.0：躺平目标金额是硬判据 =====

    /**
     * 用户报的那份数据长什么样就怎么造：400 万本金、每月自动新增 8000、三口之家、35 岁、规划到 80 岁。
     * v1.9 及以前把躺平金额从「县城 200 万」改成「杭州 650 万」，
     * 推荐岁数 / 攒钱策略 / 每月可支取 / 资产走势这四张卡一个数字都不动。
     */
    private fun town(city: String, perCapita: Double = 3_000.0) = AppData(
        settings = Settings(
            currentAge = 35, lieFlatAge = 45, planUntilAge = 80, city = city,
            householdSize = 3, perCapitaMonthlyCost = perCapita, emergencyMonths = 6,
            annualReturn = 3.0, inflation = 2.5
        ),
        entries = listOf(
            AssetEntry(categoryId = Builtins.BANK, name = "四大行定期", amount = 4_000_000.0, monthlyAdd = 8_000.0)
        )
    )

    @Test
    fun targetLineAloneCanBlockAnOtherwiseAffordableAge() {
        val at45 = computePlan(town("杭州")).atPlanAge
        assertTrue("45 岁那年首月够花、也不提前见底", at45.costOk)
        assertFalse("但手上的钱还没够上 650 万这条固定目标线", at45.targetMet)
        assertFalse("两条判据要同时过关才算能躺", at45.ok)
        assertTrue("差多少得说得出来", at45.shortToTarget > 0.0)

        val county = computePlan(town("县城")).atPlanAge
        assertTrue("换成县城 200 万，同一年两头都过关", county.ok)
    }

    @Test
    fun everyHomeScreenNumberMovesWithTheTargetAmount() {
        val county = computePlan(town("县城"))
        val hang = computePlan(town("杭州"))
        assertTrue("目标越大推荐岁数越晚（${county.recommendedAge} → ${hang.recommendedAge}）",
            hang.recommendedAge!! > county.recommendedAge!!)
        assertEquals("支取曲线的起点就是推荐岁数", hang.recommendedAge, hang.drawFromAge)
        assertTrue("起始年龄不同，每月可支取也不同（${county.monthlyDraw} vs ${hang.monthlyDraw}）",
            hang.monthlyDraw != county.monthlyDraw)
        assertEquals("支取月数 = 起始那年到规划年龄", (80 - hang.drawFromAge) * 12, hang.drawMonths)
        assertEquals("曲线还是每年一个点", 46, hang.series.size)

        val stC = lieFlatStrategy(town("县城"))
        val stH = lieFlatStrategy(town("杭州"))
        assertTrue("策略表基准年龄同步变化（${stC.baseAge} → ${stH.baseAge}）", stH.baseAge!! > stC.baseAge!!)
        val c45 = stC.rows.first { it.targetAge == 45 }
        val h45 = stH.rows.first { it.targetAge == 45 }
        assertTrue("县城 45 岁不用补（${c45.monthlyExtra}）", c45.monthlyExtra == null && c45.alreadyEnough)
        assertTrue("杭州 45 岁得每月多攒 ${h45.monthlyExtra}", (h45.monthlyExtra ?: 0.0) > 0.0)
    }

    @Test
    fun unreachableTargetStillExplainsItself() {
        // 目标线固定后，北京 1000 万这份数据 56 岁就能摸到；要「够不着」得把目标调到 5000 万
        val d = town("北京").let { it.copy(settings = it.settings.copy(customTarget = 50_000_000.0)) }
        val p = computePlan(d)
        assertNull("5000 万这条线按这个攒法到 80 岁都够不上，所以不给推荐岁数", p.recommendedAge)
        assertNotNull("但「只看够不够花」是有年龄的，首页拿它做对照", p.cashOnly)
        assertEquals("过不了关时，支取与走势退回今天硬要躺的那条曲线", DrawFrom.TODAY, p.drawFrom)
        assertEquals(p.atToday.monthlyFirst, p.monthlyDraw, 0.5)
        assertEquals(p.atToday.series.size.toLong(), p.series.size.toLong())
        assertFalse("这种时候首页不能显示「已经能躺」", p.canLieFlat)

        val bj = computePlan(town("北京"))
        assertNotNull("固定的 1000 万在规划期内追得上（${bj.recommendedAge} 岁）", bj.recommendedAge)
    }

    @Test
    fun targetLineIsAFixedAmount() {
        val d = town("杭州")
        val at45 = checkLieFlatAt(d, 45)
        // v2.2：目标写 650 万，任何一年的目标线都还是 650 万
        assertEquals(6_500_000.0, at45.targetLine, 1.0)
        val at55 = checkLieFlatAt(d, 55)
        assertEquals("越晚也不会变高", at45.targetLine, at55.targetLine, 1.0)
        // 通胀调高只影响开销/支取，不动目标线
        val hot = checkLieFlatAt(d.copy(settings = d.settings.copy(inflation = 8.0)), 55)
        assertEquals(6_500_000.0, hot.targetLine, 1.0)
        assertTrue("但开销确实被通胀推高了（${at55.costAt} → ${hot.costAt}）", hot.costAt > at55.costAt)
    }

    @Test
    fun drawdownCurveAccumulatesFirstThenDeclines() {
        val p = computePlan(town("杭州"))
        assertEquals("曲线从今天开始", 35, p.series.first().age)
        assertEquals("到规划年龄结束", 80, p.series.last().age)
        assertEquals("最高点就在开始支取那一年", p.drawFromAge, p.series.maxByOrNull { it.total }!!.age)
        assertTrue("攒钱段只涨不跌",
            p.series.takeWhile { it.age < p.drawFromAge }.map { it.total }.zipWithNext().all { (a, b) -> b >= a })
        assertTrue("支取段只跌不涨",
            p.series.dropWhile { it.age < p.drawFromAge }.map { it.free }.zipWithNext().all { (a, b) -> b <= a })
        assertTrue("最后一年可支取池基本见底", p.series.last().free < p.series.first().free * 0.05)
    }

    @Test
    fun heroVerdictFollowsTheTargetLine() {
        val county = computePlan(town("县城", 2_000.0))
        val city = computePlan(town("北京", 2_000.0))
        assertTrue("这份家底在县城标准下今天就够花又够上了线", county.canLieFlat)
        assertFalse("一样的家底换成北京 1000 万就不能说能躺", city.canLieFlat)
        assertTrue("卡的确实是目标线而不是开销：${city.atToday.monthlyUsable} vs ${city.atToday.costAt}",
                city.atToday.costOk && !city.atToday.targetMet)
    }

    @Test
    fun noTargetAmountKeepsTheCashflowOnlyJudgement() {
        val d = town("杭州").let { it.copy(settings = it.settings.copy(city = "火星", customTarget = 0.0)) }
        val p = computePlan(d)
        assertEquals(0.0, p.target, 0.5)
        assertTrue("没设目标时目标线不参与判断", p.atPlanAge.targetMet)
        assertEquals(p.atPlanAge.costOk, p.atPlanAge.ok)
        assertEquals("两条判据合一，推荐岁数就是只看够花的年龄", p.cashOnlyAge, p.recommendedAge)
    }

    // ===== v2.1：算法体检修掉的几处「不符合现实」 =====

    /** 预留（应急金 + 教育金）不能超过手上真有的钱，三池相加必须等于总资产 */
    @Test
    fun reservesNeverExceedWhatYouActuallyHave() {
        val d = sampleData().let {
            it.copy(entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "全部家当", amount = 100_000.0)))
        }
        val p = computePlan(d)
        assertEquals(100_000.0, p.totalNow, 0.5)
        assertEquals("应急金优先，剩下的才给孩子", 54_000.0, p.emergency, 0.5)
        assertEquals(46_000.0, p.kidTotal, 0.5)
        assertEquals(0.0, p.drawable, 0.5)
        assertEquals(p.totalNow, p.emergency + p.kidTotal + p.drawable, 1.0)
        assertEquals(p.totalNow, p.atToday.assets, 1.0)
        assertTrue("预留被压缩了多少要说得出来", p.reserveShortfall > 300_000.0)
    }

    /**
     * 老代码把「要留的」当成「已经留了的」：只有 1 万块，但应急金要 5.4 万、教育金要 41.6 万，
     * 三池相加变成 47 万，于是目标线定 20 万时会被判成「已经够上目标线」。
     */
    @Test
    fun tinyAssetsCannotFakeTheTargetLine() {
        val d = town("县城").let {
            it.copy(entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "只有一万", amount = 10_000.0)))
        }
        val p = computePlan(d)
        assertTrue("体检里的总资产不能凭空多出来", p.atToday.assets <= p.totalNow + 1.0)
        assertFalse("1 万块够不上县城 200 万", p.atToday.targetMet)
        assertFalse(p.canLieFlat)
        assertNull("不存钱、收益又只比通胀高一点，到 80 岁也够不上", p.recommendedAge)
    }

    /** 房租这类额外收入上班期间也在进账，攒钱阶段不能当成 0 */
    @Test
    fun extraCashFlowAlsoCountsWhileStillWorking() {
        val base = withTarget(1_200_000.0, 5_000.0)
        val rent = base.copy(cashFlows = listOf(CashFlowItem(id = "i1", name = "房租", monthlyAmount = 3000.0, isIncome = true)))
        val a = computePlan(base)
        val b = computePlan(rent)
        assertNotNull(a.recommendedAge)
        assertNotNull(b.recommendedAge)
        assertTrue("有房租进账不该更晚躺（${a.recommendedAge} → ${b.recommendedAge}）",
            b.recommendedAge!! <= a.recommendedAge!!)
        val age = a.recommendedAge!! + 5
        assertTrue("同一年，有房租的那份家底应该更厚",
            checkLieFlatAt(rent, age).assets > checkLieFlatAt(base, age).assets)
    }

    /** 应急金也在生息；收益跑不过通胀时每年从可支取池补足到「N 个月开销」 */
    @Test
    fun emergencyFundKeepsItsPurchasingPower() {
        val base = town("县城")   // 3000×3人×6月 = 54,000，收益 3% > 通胀 2.5%
        val grown = checkLieFlatAt(base, 50)
        assertEquals("收益够高时应急金自己滚，不用补", 54_000.0 * 1.03.pow(15), grown.emergency, 1.0)
        assertTrue("滚出来的比通胀标准还多", grown.emergency > 54_000.0 * 1.025.pow(15))

        val weak = base.let { it.copy(settings = it.settings.copy(annualReturn = 1.5, inflation = 3.0)) }
        val topped = checkLieFlatAt(weak, 50)
        assertEquals("收益跑不过通胀，就补足到那一年的标准", 54_000.0 * 1.03.pow(15), topped.emergency, 1.0)
        assertTrue("补足之后购买力没缩水", topped.emergency >= 54_000.0 * 1.03.pow(15) - 1.0)
    }

    /** 收益低 1 个百分点的保守对照：只会更差，不会更好 */
    @Test
    fun stressScenarioNeverLooksBetter() {
        val p = computePlan(town("杭州"))
        val st = p.stress
        assertNotNull("配置收益 3%，应该给得出 2% 的对照", st)
        assertEquals(2.0, st!!.annualReturn, 1e-9)
        assertTrue("收益更低，推荐岁数不会更早（${p.recommendedAge} → ${st.recommendedAge}）",
            (st.recommendedAge ?: Int.MAX_VALUE) >= (p.recommendedAge ?: Int.MAX_VALUE))
        assertTrue("同样今天躺，收益低了每月能取的就更少",
            st.atToday.monthlyFirst <= p.atToday.monthlyFirst + 1.0)

        val zero = computePlan(town("杭州").let { it.copy(settings = it.settings.copy(annualReturn = 0.0)) })
        assertNull("收益已经是 0，就没有更保守的情景可比", zero.stress)
    }

    /** 首页曲线 = 攒钱段 + 支取段，两段在支取起始年必须严丝合缝接上（额外收支也要同口径） */
    @Test
    fun curveSegmentsJoinAtTheDrawStartAge() {
        val d = town("杭州").copy(
            cashFlows = listOf(CashFlowItem(id = "i1", name = "房租", monthlyAmount = 4000.0, isIncome = true))
        )
        val p = computePlan(d)
        val i = p.series.indexOfFirst { it.age == p.drawFromAge }
        assertTrue("这份数据有攒钱段", i > 0)
        val ck = checkLieFlatAt(d, p.drawFromAge)
        assertEquals(ck.assets, p.series[i].total, 1.0)
        assertEquals(ck.drawable, p.series[i].free, 1.0)
        assertEquals(ck.kidReserve, p.series[i].kid, 1.0)
    }

    // ===== 股票盈亏：amount 是买入总成本，不是每股成本 =====

    private fun stock(shares: Double, totalCost: Double, price: Double, cur: Currency = Currency.CNY) =
        AssetEntry(categoryId = Builtins.STOCK, name = "测试股", shares = shares,
            amount = totalCost, pricePerShare = price, currency = cur)

    @Test
    fun pnlIsMeasuredAgainstTheTotalCost() {
        val e = stock(shares = 1000.0, totalCost = 20_000.0, price = 15.0)
        assertEquals(20.0, e.costPerShare()!!, 1e-9)
        assertEquals(-5_000.0, e.pnlAmount()!!, 1e-6)
        assertEquals(-25.0, e.pnlPct()!!, 1e-9)     // 亏钱就是负数
    }

    @Test
    fun profitSideOfTheSameFormula() {
        val e = stock(shares = 1000.0, totalCost = 20_000.0, price = 26.0)
        assertEquals(6_000.0, e.pnlAmount()!!, 1e-6)
        assertEquals(30.0, e.pnlPct()!!, 1e-9)
    }

    /** 把每股成本填进总成本栏：算出来的百分比会大得离谱，必须被标记出来 */
    @Test
    fun perShareCostTypedIntoTheTotalFieldIsFlagged() {
        val wrong = stock(shares = 1000.0, totalCost = 20.0, price = 15.0)
        assertTrue("每股成本被当成总成本要提示", wrong.costLooksLikePerShare())
        assertTrue("这时百分比会是个荒谬的正数", wrong.pnlPct()!! > 1_000.0)

        val right = stock(shares = 1000.0, totalCost = 20_000.0, price = 15.0)
        assertTrue("填法正确就不该提示", !right.costLooksLikePerShare())

        // 每股 210 港币、现价 300，总成本 21 万 —— 正常，不该乱报
        val ok = stock(shares = 1000.0, totalCost = 210_000.0, price = 300.0)
        assertTrue(!ok.costLooksLikePerShare())
    }

    /** 类目总账：本金全算，盈亏只算股数/现价/成本齐全的条目 */
    @Test
    fun stockSummarySeparatesCostFromValuedPnl() {
        val st = stockSummary(
            listOf(
                stock(shares = 1000.0, totalCost = 20_000.0, price = 15.0),        // 亏 5,000
                stock(shares = 100.0, totalCost = 10_000.0, price = 0.0),          // 没现价，只计本金
                stock(shares = 1000.0, totalCost = 1_000.0, price = 2.0, cur = Currency.USD)
            ),
            Settings(usdToCny = 7.0)
        )
        assertEquals(3, st.count)
        assertEquals(37_000.0, st.costCny, 1e-6)     // 20,000 + 10,000 + 1,000×7
        assertEquals(2, st.valuedCount)
        assertEquals(27_000.0, st.valuedCostCny, 1e-6)
        assertEquals(29_000.0, st.marketCny, 1e-6)   // 15,000 + 2,000×7
        assertEquals(2_000.0, st.pnlCny, 1e-6)
        assertEquals(2_000.0 / 27_000.0 * 100.0, st.pnlPct!!, 1e-9)
    }

    @Test
    fun stockSummaryHasNoRatioWithoutPrices() {
        val st = stockSummary(listOf(stock(1000.0, 20_000.0, 0.0)), Settings())
        assertTrue(!st.hasPnl)
        assertEquals(null, st.pnlPct)
        assertEquals(20_000.0, st.costCny, 1e-6)
        assertEquals(0, st.valuedCount)
    }

    /**
     * v2.8 用户报的「股票投资显示金额和当前市值不一致」：
     * 没填买入成本（成本栏 0）的持仓，市值必须照样计入 —— 成本填没填不影响股票值多少钱。
     */
    @Test
    fun marketValueIncludesHoldingsWithoutCost() {
        val s = Settings()
        val full = stock(100.0, 100_000.0, 1500.0)      // 市值 15 万，成本 10 万
        val noCost = stock(100.0, 0.0, 800.0)           // 市值 8 万，成本没填
        val st = stockSummary(listOf(full, noCost), s)
        assertEquals(2, st.count)
        assertEquals(1, st.costCount)
        assertEquals(2, st.pricedCount)
        assertEquals(230_000.0, st.marketCny, 1e-6)     // 修复前这里只有 150,000
        assertEquals(1, st.valuedCount)
        assertEquals(1, st.pricedWithoutCostCount)
        assertEquals(0, st.unpricedCount)
        // 类目大字（Σ valueCny）与「当前市值」在没有缺价记录时必须完全相等
        assertEquals(listOf(full, noCost).sumOf { it.valueCny(s) }, st.marketCny, 1e-6)
        // 盈亏只按有成本那笔算：+5 万 / 10 万 = +50%，不能被那 8 万市值带成 +130%
        assertEquals(50_000.0, st.pnlCny, 1e-6)
        assertEquals(50.0, st.pnlPct!!, 1e-9)
    }

    /** 没取到现价的记录：大字按买入成本兜底，市值不含它，差额要能报出来 */
    @Test
    fun unpricedHoldingsAreExplainedByTheirCost() {
        val s = Settings(hkdToCny = 0.92)
        val priced = stock(100.0, 100_000.0, 1500.0)
        val noPrice = stock(100.0, 50_000.0, 0.0)
        val hk = AssetEntry(
            categoryId = Builtins.STOCK, name = "港股", shares = 1000.0, amount = 100_000.0,
            pricePerShare = 380.0, currency = Currency.HKD
        )
        val st = stockSummary(listOf(priced, noPrice, hk), s)
        assertEquals(3, st.count)
        assertEquals(2, st.pricedCount)
        assertEquals(1, st.unpricedCount)
        assertEquals(50_000.0, st.unpricedCostCny, 1e-6)
        assertEquals(150_000.0 + 380_000.0 * 0.92, st.marketCny, 1e-6)
        // 大字 = 市值 + 未取到现价那几笔的成本，这就是用户看到的差额
        assertEquals(
            st.marketCny + st.unpricedCostCny,
            listOf(priced, noPrice, hk).sumOf { it.valueCny(s) }, 1e-6
        )
        // 盈亏仍然只按有成本且有现价的两笔：市值 499,600 − 成本 192,000
        assertEquals(2, st.valuedCount)
        assertEquals(192_000.0, st.valuedCostCny, 1e-6)
        assertEquals(499_600.0 - 192_000.0, st.pnlCny, 1e-6)
    }

    /** 一条成本都没填时：有市值、没盈亏比例，不能凭空编一个 +∞ */
    @Test
    fun allHoldingsWithoutCostHaveMarketButNoRatio() {
        val st = stockSummary(listOf(stock(100.0, 0.0, 800.0)), Settings())
        assertEquals(80_000.0, st.marketCny, 1e-6)
        assertEquals(1, st.pricedCount)
        assertEquals(0, st.costCount)
        assertEquals(0.0, st.costCny, 1e-9)
        assertTrue(!st.hasPnl)
        assertEquals(null, st.pnlPct)
    }

    @Test
    fun pnlNeedsSharesCostAndPriceAllPresent() {
        assertEquals(null, stock(0.0, 20_000.0, 15.0).pnlPct())
        assertEquals(null, stock(1000.0, 0.0, 15.0).pnlPct())
        assertEquals(null, stock(1000.0, 20_000.0, 0.0).pnlPct())
        // 股数不到 2 时无从判断，别拿一条正常记录吓用户
        assertTrue(!stock(1.0, 20.0, 15.0).costLooksLikePerShare())
    }

    // ===== v2.1：现金流起止年龄 / 不计息 / 目标出处 =====

    /** 选「不计息」就是真的不生息：填了年化也不该长出利息或月息 */
    @Test
    fun noInterestModeReallyMeansNoInterest() {
        val s = sampleData().settings
        val e = AssetEntry(
            categoryId = Builtins.BANK, name = "活期", amount = 100_000.0,
            annualRate = 3.0, years = 5.0, interestMode = InterestMode.NONE, monthlyAdd = 1000.0
        )
        assertEquals("本金不动，每月新增只是攒进去", 100_000.0 + 1000.0 * 60, e.maturityCny(s), 0.5)
        assertEquals(0.0, monthlyInterestCny(e, s), 1e-9)

        val simple = e.copy(interestMode = InterestMode.SIMPLE)
        assertTrue("单利那份才该有利息", simple.maturityCny(s) > e.maturityCny(s))
        assertTrue(monthlyInterestCny(simple, s) > 0.0)
    }

    /**
     * 退休金 60 岁才开始发：不能当成 45 岁就在进账。
     *
     * v3.0 起「45 岁每月可取」是**由这段推演自己解出来的**，所以一笔 15 年后才开始发的进账
     * 确实会把可取额抬高一点 —— 抬的是它折到 45 岁的现值，不是它自己那 6000/月。
     * 这里同时钉住三件事：当年不算它进账（netExtraFirst = 0）、抬高幅度小于 6000、
     * 且明显小于「同样一笔钱 45 岁就开始发」那一档。
     */
    @Test
    fun pensionOnlyCountsFromItsStartAge() {
        val base = town("县城", 2_000.0)
        val pension = base.copy(cashFlows = listOf(
            CashFlowItem(id = "p", name = "退休金", monthlyAmount = 6000.0, isIncome = true, startAge = 60)
        ))
        val now = computePlan(pension)
        assertEquals("35 岁这笔还没生效，不计入当前额外收入", 0.0, now.extraIncome, 0.5)

        val plain = checkLieFlatAt(base, 45)
        val at45 = checkLieFlatAt(pension, 45)
        val from45 = checkLieFlatAt(base.copy(cashFlows = listOf(
            CashFlowItem(id = "p", name = "退休金", monthlyAmount = 6000.0, isIncome = true, startAge = 45)
        )), 45)
        assertEquals(0.0, at45.netExtraFirst, 1.0)
        val lift = at45.monthlyUsable - plain.monthlyUsable
        assertTrue("45 岁那年可花的钱会被 15 年后的退休金抬高一点现值（$lift），但不该被当成当期进账",
            lift > 0.0 && lift < 6000.0)
        assertTrue("远水不如近水：45 岁就开始发的那份抬高更多（$lift vs ${from45.monthlyUsable - plain.monthlyUsable}）",
            lift < from45.monthlyUsable - plain.monthlyUsable)
        assertTrue("60 岁才开始发的这笔，按它解出的支取额取到 80 岁不会把本金取穿", at45.depleteAge == null)
        assertTrue("60 岁那年就该算进来了", checkLieFlatAt(pension, 60).netExtraFirst > 0.0)
        assertEquals(6000.0 * 1.025.pow(25), checkLieFlatAt(pension, 60).netExtraFirst, 1.0)
    }

    /** 房贷 55 岁还完：之后的年份不该继续扣，可支取会变多 */
    @Test
    fun mortgageStopsAtItsEndAge() {
        val d = town("县城", 2_000.0).copy(cashFlows = listOf(
            CashFlowItem(id = "m", name = "房贷", monthlyAmount = 4000.0, isIncome = false, endAge = 55)
        ))
        assertTrue(checkLieFlatAt(d, 45).netExtraFirst < 0.0)
        assertEquals("56 岁已经还完，不该再扣", 0.0, checkLieFlatAt(d, 56).netExtraFirst, 1.0)
        val forever = d.copy(cashFlows = d.cashFlows.map { it.copy(endAge = 0) })
        assertTrue("一直扣的那份，晚年可花的钱更少",
            checkLieFlatAt(d, 60).monthlyUsable > checkLieFlatAt(forever, 60).monthlyUsable)
    }

    /** 首月够花不代表年年够花：判据要看整个支取期里最紧的那一年 */
    @Test
    fun affordabilityIsJudgedOnTheTightestYear() {
        // 45 岁躺平，房贷扣到 70 岁；本金按「全程有这笔支出」算出来的年金，前几年必然紧
        val d = town("县城", 2_000.0).copy(cashFlows = listOf(
            CashFlowItem(id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 70)
        ))
        val ck = checkLieFlatAt(d, 45)
        assertTrue("最紧的一年（换算到首年价）比首月更紧", ck.minSurplus <= ck.monthlySurplus * 1.025 + 1.0)
        assertEquals("没有起止年龄时两者同号（口径不变）",
            ck.monthlySurplus >= 0.0, ck.minSurplus >= 0.0)

        val plain = checkLieFlatAt(town("县城", 2_000.0), 45)
        assertEquals(plain.monthlySurplus >= 0.0, plain.minSurplus >= 0.0)
        if (plain.monthlySurplus >= 0.0) {
            assertTrue("常量现金流的实际购买力是平的，最紧一年就是首年（首月×通胀）",
                abs(plain.minSurplus - plain.monthlySurplus * 1.025) < 1.0)
        }
    }

    /** 城市预设被删掉后不能再号称「城市预设 · X」，那会让人以为硬判据还在 */
    @Test
    fun targetSourceAdmitsWhenTheCityPresetIsGone() {
        val d = town("县城").let {
            it.copy(settings = it.settings.copy(cityTargets = it.settings.cityTargets.filterNot { c -> c.name == "县城" }))
        }
        val p = computePlan(d)
        assertEquals(0.0, p.target, 0.5)
        assertTrue("出处要说实话：${p.targetSource}", p.targetSource.contains("未设目标"))
        assertTrue("这时目标线确实不参与判断", p.atToday.targetMet)
    }

    /** 起止年龄的显示口径 */
    @Test
    fun cashFlowAgeRangeReadsNaturally() {
        val f = CashFlowItem(id = "x", name = "房贷", monthlyAmount = 3000.0, isIncome = false)
        assertEquals("一直发生", f.ageRangeText())
        assertEquals("到 55 岁为止", f.copy(endAge = 55).ageRangeText())
        assertEquals("60 岁起", f.copy(startAge = 60).ageRangeText())
        assertEquals("40 ~ 55 岁", f.copy(startAge = 40, endAge = 55).ageRangeText())
        assertTrue(f.activeAt(35))
        assertTrue(!f.copy(startAge = 60).activeAt(35))
        assertTrue(!f.copy(endAge = 55).activeAt(56))
        assertTrue(f.copy(startAge = 40, endAge = 55).activeAt(40))
        assertTrue(f.copy(startAge = 40, endAge = 55).activeAt(55))
    }

    // ===== v3.0：反推链条的根因回归 + 额外收支的发生周期 =====

    /** 用户截图那组配置：40 岁、215 万可动用、每月新增 2.7 万、收益 1% < 通胀 2.5%、45 岁躺、目标 650 万 */
    private fun screenshotBase(flows: List<CashFlowItem> = emptyList()) = AppData(
        settings = Settings(
            currentAge = 40, lieFlatAge = 45, planUntilAge = 80, city = "杭州",
            householdSize = 2, children = emptyList(), perCapitaMonthlyCost = 2000.0,
            emergencyMonths = 6, emergencyFund = 0.0, annualReturn = 1.0, inflation = 2.5,
            customTarget = 6_500_000.0
        ),
        entries = listOf(
            AssetEntry(categoryId = Builtins.BANK, name = "全部", amount = 2_150_000.0, monthlyAdd = 27_000.0)
        ),
        cashFlows = flows
    )

    /** 每月新增的合计，反推时 [checkLieFlatAt] 的 override 是**替换**这个值，所以要加在上面 */
    private fun baseMonthlyAdd(d: AppData) = d.entries.sumOf { it.monthlyAdd }

    /**
     * 现场复现：v2.9 在这组配置下报「80 岁前后本金会先见底」+「每月还要再多存 1,735,500 元」。
     * 根因是「本金按整笔只付生活费解年金，同一笔本金又被应急金补足 / 现金流扣一遍」，
     * 判据 `depleteAge` 于是恒为规划年龄，唯一过关途径只剩把容差（本金的 0.1%）撑大 —— 反推被顶到上百万。
     *
     * 这一条同时钉住三件事：
     * 1) 45 岁那年按报出来的支取额取到 80 岁**不会**见底，够花这一关本来就过了；
     * 2) 反推值代回判据确实过关，**少 1 元都不过**（它是阈值，不是随手报的数）；
     * 3) 反推值的量级必须等于「离目标线还差多少 ÷ 还剩几个月」，不许凭空放大。
     */
    @Test
    fun screenshotReverseSolveIsAThresholdNotAnAstronomicalNumber() {
        val d = screenshotBase()
        val plan = computePlan(d)
        val ck = plan.atPlanAge
        assertEquals("按报出来的 ${ck.monthlyFirst} 取到 80 岁不该见底", null, ck.depleteAge)
        assertTrue("v3.0：这组配置的 costOk 应当是 true（v2.9 误判成 false）", ck.costOk)
        assertTrue("卡住它的是目标线，不是够不够花", !ck.targetMet)
        assertTrue("45 岁那年可花的钱要和截图同量级（截图 6994）", ck.monthlyFirst in 6000.0..8000.0)
        assertTrue("那年家庭月开销要和截图同量级（截图 4525）", ck.costAt in 4000.0..5000.0)

        val req = plan.requiredExtraMonthlyAdd
        assertNotNull(req)
        assertTrue("反推值 $req 不该是 v2.9 那种上百万的天文数字", req!! > 0.0 && req < 100_000.0)
        val months = (45 - 40) * 12L
        val gap = ck.shortToTarget
        assertTrue("$req × $months = ${req * months} 应当贴着缺口 $gap",
            req * months in gap * 0.8..gap * 1.2)

        val add = baseMonthlyAdd(d)
        assertTrue("反推值代回必须过关", checkLieFlatAt(d, 45, add + req).ok)
        assertFalse("少 1 元就不该过（说明这是真阈值）", checkLieFlatAt(d, 45, add + req - 1.0).ok)
        assertFalse("少 1% 也不该过", checkLieFlatAt(d, 45, add + req * 0.99).ok)
        assertTrue("多存一点当然过", checkLieFlatAt(d, 45, add + req * 1.01).ok)
    }

    /**
     * 房贷这类「本金自己付掉」的支出：可花按同一笔账扣**一遍**，反推照样要有解。
     * v2.9 在这组配置下 `requiredExtraMonthlyAdd` 直接返回 null —— 同一笔钱扣两遍，
     * 判据再也凑不出能过关的本金，界面上只能显示「多存也没用」。
     */
    @Test
    fun expenseFlowStillHasASubstitutableReverseSolve() {
        val mortgage = CashFlowItem(
            id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 60
        )
        val d = screenshotBase(listOf(mortgage))
        val plan = computePlan(d)
        val req = plan.requiredExtraMonthlyAdd
        assertNotNull("有房贷时反推不该直接判死刑", req)
        assertTrue("量级仍然要正常：$req", req!! > 0.0 && req < 200_000.0)
        val add = baseMonthlyAdd(d)
        assertTrue("代回过关", checkLieFlatAt(d, 45, add + req).ok)
        assertFalse("略减不过", checkLieFlatAt(d, 45, add + req * 0.98).ok)
        assertEquals("报出来的支取额取到 80 岁不会见底", null, plan.atPlanAge.depleteAge)

        val plain = checkLieFlatAt(screenshotBase(), 45)
        val withM = checkLieFlatAt(d, 45)
        val runRateAt45 = 3000.0 * 1.025.pow(10)
        val drop = plain.monthlyUsable - withM.monthlyUsable
        assertTrue("房贷只扣 15 年（60 岁还完），它对每月可取的影响 $drop 应当落在 0 和整段月供 $runRateAt45 之间",
            drop > 0.0 && drop < runRateAt45)
    }

    /**
     * 周期换算（每月 / 每季度 / 每年）：折成**同一个年额**就必须给同一个结果。
     * 模型是逐年滚的，只认那一年进出本金的总额，所以这三种记法在推演里完全等价 ——
     * 这也是这个功能的边界：年内哪个月付、付完还生不生息，它不分。
     */
    @Test
    fun monthlyQuarterlyYearlyCyclesWithTheSameAnnualAmountAgree() {
        val pot = barePot(8_000_000.0, ret = 3.0, infl = 2.5, until = 80).copy(
            settings = barePot(8_000_000.0, ret = 3.0, infl = 2.5, until = 80).settings.copy(
                currentAge = 45, lieFlatAge = 45, emergencyMonths = 0
            )
        )
        fun with(f: CashFlowItem) = checkLieFlatAt(pot.copy(cashFlows = listOf(f)), 45)
        val m = with(CashFlowItem(id = "m", name = "月缴", monthlyAmount = 1000.0, isIncome = false))
        val q = with(CashFlowItem(id = "q", name = "季缴", monthlyAmount = 3000.0, isIncome = false,
                cycle = FlowCycle.QUARTERLY))
        val y = with(CashFlowItem(id = "y", name = "年缴", monthlyAmount = 12000.0, isIncome = false,
                cycle = FlowCycle.YEARLY))
        assertEquals("每季 3000 和每月 1000 是同一笔钱", m.monthlyFirst, q.monthlyFirst, 0.01)
        assertEquals("每年 12000 和每月 1000 是同一笔钱", m.monthlyFirst, y.monthlyFirst, 0.01)
        assertEquals("摊到每月的运行率也一样", -1000.0, y.netExtraFirst, 0.01)
        assertEquals(-1000.0, q.netExtraFirst, 0.01)

        // 反过来：把「每年 12000」误当成「每月 12000」会怎样 —— 必须看得出来是两回事
        val misread = with(CashFlowItem(id = "w", name = "每月 12000", monthlyAmount = 12000.0, isIncome = false))
        assertTrue("年额差 12 倍，可取额必须明显更低", misread.monthlyFirst < y.monthlyFirst - 10_000.0)

        // 合计栏：三种周期都折成 1000/月，一次性不进运行率
        val plan = computePlan(pot.copy(cashFlows = listOf(
            CashFlowItem(id = "m", name = "月缴", monthlyAmount = 1000.0, isIncome = false),
            CashFlowItem(id = "q", name = "季缴", monthlyAmount = 3000.0, isIncome = false, cycle = FlowCycle.QUARTERLY),
            CashFlowItem(id = "y", name = "年缴", monthlyAmount = 12000.0, isIncome = false, cycle = FlowCycle.YEARLY),
            CashFlowItem(id = "o", name = "买车", monthlyAmount = 300000.0, isIncome = false,
                    cycle = FlowCycle.ONCE, onceAge = 55)
        )))
        assertEquals("三条不同周期的支出各自折 1000/月，合计 3000", 3000.0, plan.extraExpense, 0.01)
    }

    /**
     * 一次性：只在 `onceAge` 那一年整笔进出本金。
     *
     * 核对方法是可以逐笔对账的 —— 把每年的余额折算回躺平起点（除以 (1+收益)^t），
     * 相邻两年的差 ÷ q^t 就应当**正好等于**「12 × 每月支取 + 那一年发生的一次性金额」：
     * 只有 60 岁那一年多出 30 万，别的一年一分都不多。既不重复累计，也绝不被摊成月供永续扣。
     */
    @Test
    fun oneOffFallsInTheYearItDeclaresAndNowhereElse() {
        val d = AppData(
            settings = Settings(
                currentAge = 45, lieFlatAge = 45, planUntilAge = 80, city = "县城",
                householdSize = 1, children = emptyList(), perCapitaMonthlyCost = 2000.0,
                emergencyMonths = 0, emergencyFund = 0.0, annualReturn = 3.0, inflation = 2.5,
                customTarget = 0.0, cityTargets = emptyList()
            ),
            entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "全部", amount = 2_000_000.0)),
            cashFlows = listOf(CashFlowItem(
                id = "o", name = "买车", monthlyAmount = 300_000.0, isIncome = false,
                cycle = FlowCycle.ONCE, onceAge = 60
            ))
        )
        val ck = checkLieFlatAt(d, 45)
        val gr = 1.03
        val q = 1.025 / 1.03
        val s = ck.series
        assertEquals("45 岁起算、60 岁那年那一刀落在第 16 个点", 60, s[16].age - 1)

        // 每年「折回躺平起点」的支取额 = 12 × 每月可取（+ 那一年的一次性）
        val perYear = (1 until s.size).map { i ->
            val residPrev = s[i - 1].free / gr.pow(i - 1)
            val resid = s[i].free / gr.pow(i)
            (residPrev - resid) / q.pow(i)
        }
        val expected = perYear.mapIndexed { idx, v ->
            val i = idx + 1
            val oneOff = if (i == 16) 300_000.0 else 0.0
            v - oneOff
        }
        expected.forEach { assertEquals("每一年扣掉的都只有生活费那一刀", 12.0 * ck.monthlyFirst, it, 1.0) }

        assertEquals("一次性不摊成月供", 0.0,
            computePlan(d).extraExpense, 1e-9)
        assertEquals("躺平首月那年没有这笔支出", 0.0, ck.netExtraFirst, 1e-9)
        assertTrue("但它的现值确实压低了每月可取",
            ck.monthlyFirst < checkLieFlatAt(d.copy(cashFlows = emptyList()), 45).monthlyFirst)
    }

    /** 没填发生年龄的一次性：哪一年都不发生，绝不能当成每月金额永续扣（v2.9 的另一半 bug） */
    @Test
    fun oneOffWithoutAgeIsNotCountedAnywhere() {
        val d = screenshotBase(listOf(CashFlowItem(
            id = "o", name = "忘了填年龄", monthlyAmount = 300_000.0, isIncome = false,
            cycle = FlowCycle.ONCE
        )))
        val withIt = checkLieFlatAt(d, 45)
        val without = checkLieFlatAt(screenshotBase(), 45)
        assertEquals(without.monthlyFirst, withIt.monthlyFirst, 1e-9)
        assertEquals(without.netExtraFirst, withIt.netExtraFirst, 1e-9)
        assertTrue("没填年龄的一次性只该在界面上提醒，不该进推演",
            withIt.depleteAge == null && !withIt.monthlyFirst.isNaN())
        val f = d.cashFlows.first()
        assertEquals("没填发生年龄（不计入推演）", f.ageRangeText())
        assertFalse((35..90).any { f.activeAt(it) })
        assertEquals(0.0, f.monthlyRunRate, 1e-9)
    }

    /**
     * v3.0 最要紧的那条不变式：**报出来的支取额一定被它自己那段推演认证过**。
     * 扫 (收益 × 通胀 × 躺平年龄 × 现金流组合)：按 monthlyFirst 一路取到规划年龄，
     * 可支取池一次都不许被取成负数，也不许再冒「N 岁前后本金会先见底」。
     */
    @Test
    fun reportedDrawIsAlwaysCertifiedByItsOwnProjection() {
        val combos = listOf(
            "无现金流" to emptyList(),
            "房贷扣到 60 岁" to listOf(CashFlowItem(
                id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 60)),
            "年缴保险 + 季度赡养 + 55 岁买车" to listOf(
                CashFlowItem(id = "y", name = "保险", monthlyAmount = 18000.0, isIncome = false, cycle = FlowCycle.YEARLY),
                CashFlowItem(id = "q", name = "赡养", monthlyAmount = 3000.0, isIncome = false, cycle = FlowCycle.QUARTERLY),
                CashFlowItem(id = "o", name = "买车", monthlyAmount = 300000.0, isIncome = false,
                        cycle = FlowCycle.ONCE, onceAge = 55)),
            "房贷 + 房租进账 + 60 岁起退休金" to listOf(
                CashFlowItem(id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 60),
                CashFlowItem(id = "r", name = "房租", monthlyAmount = 1500.0, isIncome = true),
                CashFlowItem(id = "p", name = "退休金", monthlyAmount = 6000.0, isIncome = true, startAge = 60))
        )
        var checked = 0
        listOf(0.0, 1.0, 2.5, 3.0, 6.0).forEach { ret ->
            listOf(0.0, 2.5, 4.0).forEach { infl ->
                combos.forEach { (tag, flows) ->
                    val pot = barePot(8_000_000.0, ret = ret, infl = infl, until = 80)
                        .copy(cashFlows = flows)
                    listOf(40, 45, 50).forEach { age ->
                        val ck = checkLieFlatAt(pot, age)
                        checked++
                        assertNull("$tag r=$ret g=$infl $age 岁起躺：误报 ${ck.depleteAge} 岁见底", ck.depleteAge)
                        val min = ck.series.minOf { it.free }
                        assertTrue("$tag r=$ret g=$infl $age 岁起躺：本金被取成 $min", min >= -1e-6)
                        assertTrue("$tag r=$ret g=$infl $age 岁起躺：可取额不该是负数或 NaN",
                            ck.monthlyFirst >= 0.0 && !ck.monthlyFirst.isNaN())
                        assertEquals("可花 = 本金支取", ck.monthlyFirst, ck.monthlyUsable, 1e-9)
                    }
                }
            }
        }
        assertEquals(5 * 3 * 4 * 3, checked)
    }

    /** 周期 + 一次性 + 起止年龄混着配时，反推出来的「每月还要多存」也必须能代回 */
    @Test
    fun reverseSolveSubstitutesBackForEveryCycle() {
        val sets = listOf(
            "每月房贷" to listOf(CashFlowItem(id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false)),
            "每季赡养" to listOf(CashFlowItem(id = "q", name = "赡养", monthlyAmount = 3000.0, isIncome = false,
                    cycle = FlowCycle.QUARTERLY)),
            "每年保险" to listOf(CashFlowItem(id = "y", name = "保险", monthlyAmount = 18000.0, isIncome = false,
                    cycle = FlowCycle.YEARLY)),
            "50 岁一次性买车" to listOf(CashFlowItem(id = "o", name = "买车", monthlyAmount = 400000.0,
                    isIncome = false, cycle = FlowCycle.ONCE, onceAge = 50)),
            "全都加上 + 房租进账" to listOf(
                CashFlowItem(id = "m", name = "房贷", monthlyAmount = 3000.0, isIncome = false, endAge = 55),
                CashFlowItem(id = "q", name = "赡养", monthlyAmount = 1500.0, isIncome = false, cycle = FlowCycle.QUARTERLY),
                CashFlowItem(id = "y", name = "保险", monthlyAmount = 12000.0, isIncome = false, cycle = FlowCycle.YEARLY),
                CashFlowItem(id = "o", name = "买车", monthlyAmount = 250000.0, isIncome = false,
                        cycle = FlowCycle.ONCE, onceAge = 52),
                CashFlowItem(id = "r", name = "房租", monthlyAmount = 1200.0, isIncome = true))
        )
        val add = baseMonthlyAdd(screenshotBase())
        sets.forEach { (tag, flows) ->
            val d = screenshotBase(flows)
            val plan = computePlan(d)
            val req = plan.requiredExtraMonthlyAdd ?: return@forEach
            assertTrue("$tag：代回 ${req} 应当过关", checkLieFlatAt(d, 45, add + req).ok)
            assertFalse("$tag：少 2% 就不该过（$req）", checkLieFlatAt(d, 45, add + req * 0.98).ok)
            assertTrue("$tag：量级 $req", req < 300_000.0)
            assertEquals("$tag：报出来的支取额不许自己见底", null, plan.atPlanAge.depleteAge)
        }
    }

    /**
     * 把 v2.9 那个天文数字的成因钉成一个可复算的式子。
     *
     * 旧口径拿解析年金 `pure = 本金 / (12 × Σ q^k)`（q = (1+通胀)/(1+收益)）当「每月可取」，
     * 等于假设这笔本金**只**付生活费。可推演里同一笔本金还要付别的钱（收益跑不过通胀时补应急金、
     * 教育金扣穿、房贷 / 一次性支出），于是取到最后一年的亏空正好是
     *
     *     D = 12 × (pure − 真实可取) × Σ q^k = (pure − 真实可取) / pure × 本金
     *
     * —— 亏空和本金**成正比**。而旧判据放行它的唯一方式是容差 `epsilon = 0.1% × 本金 + 1` 盖过 D，
     * 也就是要求 `(pure − 真实可取)/pure ≤ 0.1%`：这个比例和本金多大毫无关系，
     * 所以**再多的钱也过不去这一关**，反解只能一路顶到搜索上限 —— 报出 89 万 / 173 万这种数。
     *
     * 这里就用截图那组配置复算这个比例，确认它远大于 0.1%（也就是旧判据必然恒失败），
     * 同时确认 v3.0 报出来的可取额已经落在纯年金之下（本金被留给了别的用处）。
     */
    @Test
    fun oldToleranceGateWasUnsatisfiableForAnyPoolSize() {
        val d = screenshotBase()
        val ck = computePlan(d).atPlanAge
        val years = 80 - 45
        val q = (1.0 + d.settings.inflation / 100.0) / (1.0 + d.settings.annualReturn / 100.0)
        val sum = if (abs(q - 1.0) < 1e-9) years.toDouble() else q * (1.0 - q.pow(years)) / (1.0 - q)
        val pure = ck.drawable / (12.0 * sum)          // 旧口径：整笔本金只付生活费
        assertTrue("收益 1% < 通胀 2.5% 时本金还得补应急金，纯年金必然偏高（pure=$pure vs 报出 ${ck.monthlyFirst}）",
            pure > ck.monthlyFirst)

        // 旧判据放行的唯一条件是「亏空 ≤ 0.1% 本金」，可亏空本身就随本金线性放大
        val deficitRatio = (pure - ck.monthlyFirst) / pure
        assertTrue("亏空占本金 $deficitRatio，远超过容差 0.1% ⇒ 本金加到多少都过不了关（这就是 bug 的成因）",
            deficitRatio > 0.001)
        // 折算成「要多存多少才撑得开容差」：本金得长成亏空的 1000 倍，等于永远凑不出
        val poolNeededForTolerance = deficitRatio * ck.drawable / 0.001
        assertTrue("按旧容差反推需要的本金 ${poolNeededForTolerance} 万，远超现有 ${ck.drawable / 10000} 万，" +
            "多存的部分也同比放大亏空，永远追不上", poolNeededForTolerance > ck.drawable * 2.0)

        // v3.0：报出来的可取额由推演自己认证，亏空这一项直接归零
        assertTrue("v3.0 的推演里本金一次都没被取穿（min=${ck.series.minOf { it.free }}）",
            ck.series.minOf { it.free } >= -1e-6)
        assertEquals(null, ck.depleteAge)
    }
}
