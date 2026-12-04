package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Category
import com.qoder.tangping.data.Child
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import com.qoder.tangping.ui.Privacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新手引导的判断逻辑：什么时候该弹、答案落成什么数据、缺项能不能挡住「完成」。
 * 界面只收集答案，规则全在这里，所以这里也是主要战场。
 */
class OnboardingTest {

    private val targets = Settings.defaultCityTargets()

    private fun answers(
        currentAge: Int = 30,
        lieFlatAge: Int = 45,
        planUntilAge: Int = 80,
        city: String = "成都",
        customTarget: Double = 0.0,
        householdSize: Int = 3,
        perCapitaMonthlyCost: Double = 4000.0,
        totalNow: Double = 600_000.0,
        monthlyAdd: Double = 5000.0,
        annualReturn: Double = 3.0,
        children: List<Child> = emptyList()
    ) = OnboardingAnswers(
        currentAge, lieFlatAge, planUntilAge, city, customTarget, householdSize,
        perCapitaMonthlyCost, totalNow, monthlyAdd, annualReturn, children
    )

    // ===== 什么时候弹 =====

    @Test
    fun onlyUntouchedFreshDataTriggersWizard() {
        assertTrue("全新数据该弹引导", needsOnboarding(AppData()))
        assertTrue(
            "只动过配置、一笔账都没记，还是要引导",
            needsOnboarding(AppData(settings = Settings(currentAge = 28, city = "县城")))
        )
        assertFalse(
            "记了资产就不该弹",
            needsOnboarding(AppData(entries = listOf(AssetEntry(categoryId = Builtins.BANK, name = "卡", amount = 1.0))))
        )
        assertFalse(
            "只记了收支也不该弹",
            needsOnboarding(AppData(cashFlows = listOf(CashFlowItem(name = "房租", monthlyAmount = 2000.0, isIncome = false))))
        )
        assertFalse(
            "走完 / 跳过引导之后不该再弹",
            needsOnboarding(AppData().copy(settings = AppData().settings.copy(onboarded = true)))
        )
    }

    /** 老用户升级：文件里没有 onboarded 这个键，默认 false，但他们早就记过账 —— 绝不能拦住他们 */
    @Test
    fun legacyJsonWithoutOnboardedKeyDoesNotTriggerWizard() {
        val legacy = """
{
    "settings": {
        "currentAge": 35, "planUntilAge": 80, "city": "成都",
        "cityTargets": [ { "name": "成都", "amount": 5000000.0 } ],
        "householdSize": 3, "perCapitaMonthlyCost": 3000.0
    },
    "categories": [ { "id": "bank", "label": "银行储蓄", "builtin": true } ],
    "entries": [
        { "id": "e1", "categoryId": "bank", "name": "工行", "amount": 500000.0 }
    ],
    "cashFlows": []
}
        """.trimIndent()
        val d = Store.decode(legacy) ?: error("旧 JSON 读不出来")
        assertFalse("老数据不弹引导", needsOnboarding(d))
        assertFalse("字段缺失时 onboarded 取默认 false", d.settings.onboarded)
        // 但回填出来的答案必须是他自己的数据，不是出厂默认
        val a = answersFrom(d)
        assertEquals(35, a.currentAge)
        assertEquals(500_000.0, a.totalNow, 0.001)
        assertEquals("成都", a.city)
    }

    // ===== 答案落成数据 =====

    @Test
    fun firstRunWritesExactlyOneBankEntry() {
        val base = AppData()
        val out = applyOnboarding(base, answers(totalNow = 800_000.0, monthlyAdd = 6000.0))
        assertEquals("只写一条起步资金", 1, out.entries.size)
        val e = out.entries[0]
        assertEquals(Builtins.BANK, e.categoryId)
        assertEquals(800_000.0, e.amount, 0.001)
        assertEquals(6000.0, e.monthlyAdd, 0.001)
        assertEquals(3.0, e.annualRate, 0.001)
        assertEquals("引导也要打完成标记", true, out.settings.onboarded)
        assertEquals("内置类目不能被改掉", base.categories, out.categories)
        assertEquals("城市预设不能被改掉", base.settings.cityTargets, out.settings.cityTargets)
    }

    @Test
    fun rerunNeverTouchesExistingEntries() {
        val base = AppData(
            entries = listOf(
                AssetEntry(categoryId = Builtins.BANK, name = "工行", amount = 500_000.0, monthlyAdd = 4000.0),
                AssetEntry(categoryId = Builtins.STOCK, name = "茅台", shares = 100.0, pricePerShare = 1500.0, code = "600519")
            )
        )
        val out = applyOnboarding(base, answers(totalNow = 99_999_999.0, monthlyAdd = 88_000.0))
        assertEquals("已有条目原样保留", base.entries, out.entries)
        assertEquals("配置照样更新", 45, out.settings.lieFlatAge)
        assertEquals(4000.0, out.entries[0].monthlyAdd, 0.001)
        assertTrue(computePlan(out).totalNow < 3_000_000.0)
    }

    @Test
    fun goalAndKidAnswersLandInSettings() {
        val out = applyOnboarding(
            AppData(),
            answers(
                city = "北京", customTarget = 3_000_000.0,
                householdSize = 4, perCapitaMonthlyCost = 5000.0,
                children = listOf(Child(id = "k1", name = "  ", age = 7))
            )
        )
        val s = out.settings
        assertEquals("自定义目标优先，写进 customTarget", 3_000_000.0, s.customTarget, 0.001)
        assertEquals("北京", s.city)
        assertEquals(4, s.householdSize)
        assertEquals(5000.0, s.perCapitaMonthlyCost, 0.001)
        assertEquals("空白称呼兜底成「孩子」", "孩子", s.children.single().name)
        assertEquals(7, s.children.single().age)
    }

    @Test
    fun previewLeavesTheDoneFlagAlone() {
        val p = previewOnboarding(AppData(), answers())
        assertFalse("预览不能把引导标记打了", p.settings.onboarded)
        assertEquals("但预览要能看到那一笔钱", 1, p.entries.size)
        assertTrue("预览的测算结果不为零", computePlan(p).totalNow > 0)
    }

    @Test
    fun agesAreClampedSoNoNegativeSpanSurvives() {
        val out = applyOnboarding(AppData(), answers(currentAge = 50, lieFlatAge = 40, planUntilAge = 45))
        val s = out.settings
        assertTrue("躺平岁数不早于当前年龄", s.lieFlatAge >= s.currentAge)
        assertTrue("规划年龄晚于躺平岁数", s.planUntilAge > s.lieFlatAge)

        val second = applyOnboarding(AppData(), answers(currentAge = 30, lieFlatAge = 120, planUntilAge = 200))
        assertTrue("荒谬的岁数也要能算", second.settings.lieFlatAge < second.settings.planUntilAge)
        assertNotEquals(0.0, computePlan(second).target, 0.001)
    }

    // ===== 缺项检查 =====

    @Test
    fun defaultsAnswerEveryStep() {
        OnboardStep.values().forEach { step ->
            assertTrue("$step 应该有答案可用：${stepIssues(step, answers(), targets)}",
                stepIssues(step, answers(), targets).isEmpty())
        }
        assertTrue(onboardingIssues(answers(), targets).isEmpty())
    }

    @Test
    fun goalStepRefusesCityWithoutPresetAndNoCustom() {
        val issues = stepIssues(OnboardStep.GOAL, answers(city = "火星", customTarget = 0.0), targets)
        assertTrue("要挡住", issues.isNotEmpty())
        assertTrue(issues.single().contains("躺平目标"))
        assertTrue(
            "填了自定义就放行",
            stepIssues(OnboardStep.GOAL, answers(city = "火星", customTarget = 2_000_000.0), targets).isEmpty()
        )
    }

    @Test
    fun moneyStepRefusesTwoZerosAndRidiculousReturn() {
        assertTrue(stepIssues(OnboardStep.MONEY, answers(totalNow = 0.0, monthlyAdd = 0.0), targets).isNotEmpty())
        assertTrue(stepIssues(OnboardStep.MONEY, answers(totalNow = 0.0, monthlyAdd = 3000.0), targets).isEmpty())
        val high = stepIssues(OnboardStep.MONEY, answers(annualReturn = 60.0), targets)
        assertTrue("年化 60% 要拦住", high.any { it.contains("年化") })
        assertTrue("负数每月新增要拦住",
            stepIssues(OnboardStep.MONEY, answers(monthlyAdd = -100.0), targets).any { it.contains("每月多攒") })
    }

    @Test
    fun ageAndKidStepsGuardTheirOwnFields() {
        assertTrue(stepIssues(OnboardStep.AGE, answers(currentAge = 12), targets).isNotEmpty())
        assertTrue(stepIssues(OnboardStep.AGE, answers(lieFlatAge = 30, currentAge = 30), targets).isNotEmpty())
        assertTrue(stepIssues(OnboardStep.AGE, answers(lieFlatAge = 60, planUntilAge = 55), targets).isNotEmpty())
        assertTrue(stepIssues(OnboardStep.KID, answers(children = listOf(Child(name = "大", age = -1))), targets).isNotEmpty())
        assertTrue(stepIssues(OnboardStep.KID, answers(children = listOf(Child(name = "大", age = 9))), targets).isEmpty())
    }

    @Test
    fun finishedWizardNoLongerNeedsOnboarding() {
        val out = applyOnboarding(AppData(), answers())
        assertFalse(needsOnboarding(out))
        // 再走一遍（重走入口）也是安全的：数字回填，条目不变
        val again = applyOnboarding(out, answersFrom(out))
        assertEquals(out.entries, again.entries)
        assertEquals(out.settings.currentAge, again.settings.currentAge)
    }

    // ===== 总结页那句话 =====

    @Test
    fun verdictReadsTheRightNumbers() {
        val plan = computePlan(previewOnboarding(AppData(), answers(totalNow = 1_000_000.0, monthlyAdd = 8000.0)))
        val text = onboardingVerdict(plan)
        assertTrue("该提到进度：$text", text.contains("进度"))
        assertTrue("该提到还差多少：$text", text.contains("还差"))
        assertTrue("该提到每月可花：$text", text.contains("每月可花"))

        val noTarget = computePlan(
            previewOnboarding(AppData(), answers(city = "火星", customTarget = 0.0))
        )
        assertTrue(onboardingVerdict(noTarget).contains("还没定躺平目标金额"))

        val over = computePlan(previewOnboarding(AppData(), answers(totalNow = 20_000_000.0, monthlyAdd = 2000.0)))
        assertTrue("越过目标线要说清：${onboardingVerdict(over)}", onboardingVerdict(over).contains("已经越"))
    }

    /**
     * 万/亿短格式：不能重蹈 v1.7 那个「650 万显示成 65 万」的覆辙。
     * v4.0 起引导页也走全站展示口径（HALF_UP 固定三位小数、单位只是后缀），
     * 所以这里只更新**显示字面量**：`650 万` → `650.000万`、`7.1%` → `7.143%`，
     * 「不许吃掉有效数字」这条断言本身一个字没削弱。
     */
    @Test
    fun verdictNumberShorthandKeepsDigits() {
        // 目标 700 万、手上 50 万 → 还差 650 万，正好是会被 trimEnd 吃掉一位的那类数
        val plan = computePlan(
            previewOnboarding(AppData(), answers(customTarget = 7_000_000.0, totalNow = 500_000.0, monthlyAdd = 1000.0))
        )
        val text = onboardingVerdict(plan)
        assertTrue("650 万不能被写成 65 万：$text", text.contains("650.000万"))
        assertTrue("进度也别多一位少一位：$text", text.contains("7.143%"))
    }

    /**
     * v4.0：引导页那几句人话里的**元档**以前是 `v.toLong()` 朝零截断
     * （805.588 元被写成「805 元」）。现在必须和别处一样四舍五入留三位。
     * 顺带钉住「单位不影响位数」：万档、元档都是三位。
     */
    @Test
    fun verdictYuanTierNoLongerTruncates() {
        val plan = computePlan(
            previewOnboarding(AppData(), answers(customTarget = 7_000_000.0, totalNow = 500_000.0, monthlyAdd = 1000.0))
        )
        val text = onboardingVerdict(plan)
        // 每月可花 = 50 万 × 3% ÷ 12 上下这一档，落在元档：805.588…，不能写成 805
        assertTrue("元档不许朝零截断：$text", text.contains("每月可花 805.588元"))
        assertFalse("旧的截断写法不该再出现：$text", text.contains("805 元"))
        assertTrue("万档同样三位：$text", text.contains("1.119万"))
    }

    /** 隐藏金额打开时，引导页那几句人话里的金额也要变掩码，百分比照常（v2.7 口径） */
    @Test
    fun verdictMasksAmountsButKeepsPercentages() {
        val plan = computePlan(
            previewOnboarding(AppData(), answers(customTarget = 7_000_000.0, totalNow = 500_000.0, monthlyAdd = 1000.0))
        )
        Privacy.hideAmounts = true
        try {
            val text = onboardingVerdict(plan)
            assertTrue("进度百分比要照常显示：$text", text.contains("7.143%"))
            assertTrue("金额要变掩码：$text", text.contains("还差 ${Privacy.MASK}"))
            assertFalse("掩码时不该漏出真实金额：$text", text.contains("650.000万"))
            assertFalse("元档也不能漏：$text", text.contains("805.588元"))
        } finally {
            Privacy.hideAmounts = false
        }
    }

    /** 文案别留下「大约 0 个月」这种残句，每句都得收在句号上 */
    @Test
    fun verdictPhrasingHasNoLeftoverChunks() {
        val sets = listOf(
            answers(totalNow = 800_000.0, monthlyAdd = 8000.0),
            answers(
                currentAge = 34, lieFlatAge = 40, planUntilAge = 85, city = "北京", householdSize = 2,
                perCapitaMonthlyCost = 6000.0, totalNow = 2_000_000.0, monthlyAdd = 20_000.0, annualReturn = 4.0
            ),
            answers(
                currentAge = 50, lieFlatAge = 51, planUntilAge = 90, city = "昆明", householdSize = 2,
                perCapitaMonthlyCost = 5000.0, totalNow = 9_000_000.0, monthlyAdd = 0.0
            ),
            answers(
                currentAge = 24, lieFlatAge = 40, customTarget = 2_000_000.0, householdSize = 1,
                perCapitaMonthlyCost = 2000.0, totalNow = 30_000.0, monthlyAdd = 1500.0
            )
        )
        sets.forEach { a ->
            val text = onboardingVerdict(computePlan(previewOnboarding(AppData(), a)))
            assertFalse("不该出现「大约 0 个月」：$text", text.contains("大约 0 个月"))
            assertFalse("不该出现「大约 0 年」：$text", text.contains("大约 0 年"))
            assertFalse("不该出现「0 年 0 个月」：$text", text.contains(" 0 个月"))
            assertTrue("该收在句号上：$text", text.endsWith("。") && !text.contains("。。"))
        }
        val over = onboardingVerdict(
            computePlan(previewOnboarding(AppData(), sets[2]))
        )
        assertTrue("越过 2.57 倍要把真实倍数说出来：$over", over.contains("257"))
    }

    @Test
    fun customCategoriesSurviveTheWizard() {
        val base = AppData(
            categories = Builtins.categories() + Category("gold", "黄金"),
            entries = listOf(AssetEntry(categoryId = "gold", name = "金条", amount = 80_000.0))
        )
        val out = applyOnboarding(base, answers())
        assertEquals(6, out.categories.size)
        assertEquals("自定义类目的条目要还在", 1, out.entries.count { it.categoryId == "gold" })
        // 起步资金只在完全没有条目时才写，这里不该多出来
        assertEquals(1, out.entries.size)
    }
}
