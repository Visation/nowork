package com.qoder.tangping.domain

import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.monthsPhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 需求 1「额外收支可以设起始时间 / 持续时长（月、年）」的纯函数层：
 * 界面上两组选择 → [resolveFlowWindow] 换算成 [CashFlowItem] 的四个字段并校验，
 * [CashFlowItem.amountAtMonth] / [CashFlowItem.activeMonthsIn] 再把「按年推演」折成「按月走账」。
 *
 * 沙箱没有模拟器，这些换算必须在这里钉死，界面上不再算第二遍。
 */
class FlowWindowTest {

    private val age = 32
    private val until = 80

    private fun item(
        amount: Double = 5000.0,
        income: Boolean = false,
        cycle: FlowCycle = FlowCycle.MONTHLY,
        startAge: Int = 0,
        endAge: Int = 0,
        onceAge: Int = 0,
        startAfterMonths: Int = 0,
        durationMonths: Int = 0
    ) = CashFlowItem(
        id = "t", name = "测试", monthlyAmount = amount, isIncome = income,
        cycle = cycle, startAge = startAge, endAge = endAge, onceAge = onceAge,
        startAfterMonths = startAfterMonths, durationMonths = durationMonths
    )

    // ===== 一、界面选择 → 四个字段的换算 =====

    @Test
    fun defaultChoiceWritesNoWindowAndMatchesLegacyFields() {
        val w = resolveFlowWindow(FlowStart.NOW, 0.0, FlowDuration.FOREVER, 0.0, age, until)
        assertTrue(w.valid)
        assertNull(w.error)
        assertEquals(FlowWindowEdit(0, 0, 0, 0), w)
        // 全 0 = v3.2 的行为：不启用任何月约束
        assertFalse(item().copy(startAfterMonths = 0, durationMonths = 0).hasMonthWindow)
        assertFalse(w.applyTo(item()).hasMonthWindow)
    }

    @Test
    fun eachStartModeWritesOnlyItsOwnField() {
        assertEquals(6, resolveFlowWindow(FlowStart.AFTER_MONTHS, 6.0, FlowDuration.FOREVER, 0.0, age, until).startAfterMonths)
        // 几年后 → 折成月数存进去（模型里只有一个月窗口，免得两处口径各存一份）
        assertEquals(24, resolveFlowWindow(FlowStart.AFTER_YEARS, 2.0, FlowDuration.FOREVER, 0.0, age, until).startAfterMonths)
        val byAge = resolveFlowWindow(FlowStart.AT_AGE, 40.0, FlowDuration.FOREVER, 0.0, age, until)
        assertEquals(40, byAge.startAge)
        assertEquals(0, byAge.startAfterMonths)
    }

    @Test
    fun eachDurationModeWritesOnlyItsOwnField() {
        assertEquals(18, resolveFlowWindow(FlowStart.NOW, 0.0, FlowDuration.FOR_MONTHS, 18.0, age, until).durationMonths)
        assertEquals(36, resolveFlowWindow(FlowStart.NOW, 0.0, FlowDuration.FOR_YEARS, 3.0, age, until).durationMonths)
        val byAge = resolveFlowWindow(FlowStart.NOW, 0.0, FlowDuration.UNTIL_AGE, 60.0, age, until)
        assertEquals(60, byAge.endAge)
        assertEquals(0, byAge.durationMonths)
    }

    @Test
    fun modesBackfillFromStoredItem() {
        // 老数据只有起止年龄 → 落回「指定岁数 / 到某岁」，打开编辑再存一次数字不变
        val legacy = item(startAge = 40, endAge = 60)
        assertEquals(FlowStart.AT_AGE, flowStartModeOf(legacy))
        assertEquals(FlowDuration.UNTIL_AGE, flowDurationModeOf(legacy))
        // 整年的月数按「年」回填，用户看到的就是他自己填的那个数
        assertEquals(FlowStart.AFTER_YEARS, flowStartModeOf(item(startAfterMonths = 24)))
        assertEquals(FlowStart.AFTER_MONTHS, flowStartModeOf(item(startAfterMonths = 6)))
        assertEquals(FlowDuration.FOR_YEARS, flowDurationModeOf(item(durationMonths = 36)))
        assertEquals(FlowDuration.FOR_MONTHS, flowDurationModeOf(item(durationMonths = 6)))
        assertEquals(FlowStart.NOW, flowStartModeOf(item()))
        assertEquals(FlowDuration.FOREVER, flowDurationModeOf(item()))

        listOf(
            item(), item(startAge = 40), item(endAge = 60), item(startAge = 40, endAge = 60),
            item(startAfterMonths = 6), item(startAfterMonths = 24),
            item(durationMonths = 6), item(durationMonths = 36), item(durationMonths = 18)
        ).forEach { src ->
            val w = resolveFlowWindow(
                flowStartModeOf(src),
                when (flowStartModeOf(src)) {
                    FlowStart.AFTER_MONTHS -> src.startAfterMonths.toDouble()
                    FlowStart.AFTER_YEARS -> (src.startAfterMonths / 12).toDouble()
                    FlowStart.AT_AGE -> src.startAge.toDouble()
                    FlowStart.NOW -> 0.0
                },
                flowDurationModeOf(src),
                when (flowDurationModeOf(src)) {
                    FlowDuration.FOR_MONTHS -> src.durationMonths.toDouble()
                    FlowDuration.FOR_YEARS -> (src.durationMonths / 12).toDouble()
                    FlowDuration.UNTIL_AGE -> src.endAge.toDouble()
                    FlowDuration.FOREVER -> 0.0
                },
                age, until
            )
            assertTrue("${src.startAfterMonths}/${src.durationMonths}/${src.startAge}/${src.endAge} 回读应当合法: ${w.error}", w.valid)
            assertEquals("起始月数原样", src.startAfterMonths, w.startAfterMonths)
            assertEquals("持续月数原样", src.durationMonths, w.durationMonths)
            assertEquals("起始年龄原样", src.startAge, w.startAge)
            assertEquals("结束年龄原样", src.endAge, w.endAge)
        }
    }

    // ===== 二、非法输入必须拦下，而且给得出中文理由 =====

    private fun bad(start: FlowStart = FlowStart.NOW, sv: Double = 0.0, d: FlowDuration = FlowDuration.FOREVER, dv: Double = 0.0) =
        resolveFlowWindow(start, sv, d, dv, age, until)

    @Test
    fun illegalNumbersAreBlockedWithReasons() {
        val cases = listOf(
            // 0 在模型里是「不启用这条约束」，想不限得改选 立即 / 一直
            bad(FlowStart.AFTER_MONTHS, 0.0) to "几个月后填 0",
            bad(FlowStart.AFTER_MONTHS, -6.0) to "负数",
            bad(FlowStart.AFTER_MONTHS, 1.5) to "小数",
            bad(FlowStart.AFTER_MONTHS, 9999.0) to "超上限",
            bad(FlowStart.AFTER_MONTHS, Double.NaN) to "NaN",
            bad(FlowStart.AFTER_MONTHS, Double.POSITIVE_INFINITY) to "无穷",
            bad(FlowStart.AFTER_MONTHS, 1e18) to "大到爆 int",
            bad(FlowStart.AFTER_YEARS, 0.0) to "几年后填 0",
            bad(FlowStart.AFTER_YEARS, 60.0) to "几年后超上限",
            bad(FlowStart.AT_AGE, 0.0) to "指定岁数填 0",
            bad(FlowStart.AT_AGE, 121.0) to "岁数超上限",
            bad(FlowStart.AT_AGE, 45.7) to "岁数小数",
            bad(d = FlowDuration.FOR_MONTHS, dv = 0.0) to "持续 0 个月",
            bad(d = FlowDuration.FOR_MONTHS, dv = -1.0) to "持续负数",
            bad(d = FlowDuration.FOR_MONTHS, dv = 601.0) to "持续超上限",
            bad(d = FlowDuration.FOR_YEARS, dv = 51.0) to "持续年数超上限",
            bad(d = FlowDuration.UNTIL_AGE, dv = 0.0) to "到某岁填 0",
            bad(d = FlowDuration.UNTIL_AGE, dv = 200.0) to "到某岁超上限"
        )
        cases.forEach { (w, why) ->
            assertFalse("$why 应当拦下", w.valid)
            assertNotNull("$why 必须给得出理由", w.error)
            assertTrue("$why 的理由是中文", w.error!!.any { it.code > 0x2E80 })
        }
    }

    @Test
    fun startBeyondPlanAgeIsBlockedBecauseNothingWouldEverBeCounted() {
        val w = bad(FlowStart.AT_AGE, 90.0)
        assertFalse(w.valid)
        assertTrue("理由要点出 90 岁和规划的 80 岁: ${w.error}", w.error!!.contains("90") && w.error!!.contains("80"))
        // 50 年 = 600 个月后开始，落在 82 岁，同样超出规划
        assertFalse(bad(FlowStart.AFTER_YEARS, 50.0).valid)
    }

    @Test
    fun emptyWindowIsBlocked() {
        // 30 个月后开始，却「到 33 岁为止」→ 窗口一个月都不剩
        val w = resolveFlowWindow(FlowStart.AFTER_MONTHS, 30.0, FlowDuration.UNTIL_AGE, 33.0, age, until)
        assertFalse("窗口为空必须拦下: ${w.error}", w.valid)
        assertTrue(w.error!!.contains("早于"))
    }

    @Test
    fun invertedAgesStillSwapLikeV21() {
        // 两个都是纯年龄、填反了：沿用 v2.1 的自动交换，不能报错也不能丢数据
        val w = resolveFlowWindow(FlowStart.AT_AGE, 60.0, FlowDuration.UNTIL_AGE, 40.0, age, until)
        assertTrue("应当合法: ${w.error}", w.valid)
        assertEquals(40, w.startAge)
        assertEquals(60, w.endAge)
        assertNotNull(w.note)
        assertTrue("要说明换过了: ${w.note}", w.note!!.contains("自动换"))
    }

    @Test
    fun windowRunningPastPlanAgeOnlyWarns() {
        // 持续 50 年（600 个月）到 82 岁，超出规划：能存，但要说清超出那段不进推演
        val w = resolveFlowWindow(FlowStart.NOW, 0.0, FlowDuration.FOR_YEARS, 50.0, age, until)
        assertTrue("应当合法: ${w.error}", w.valid)
        assertNotNull("该给提醒: ${w.note}", w.note)
        assertTrue(w.note!!.contains("不进推演"))
    }

    // ===== 三、月窗口 → 每一年真正走账的月数（模型按年推演、月边界折算）=====

    @Test
    fun sixMonthWindowBillsSixMonthsNotTwelve() {
        val f = item(amount = 5000.0, durationMonths = 6)
        assertEquals(0, f.firstMonthFromNow(age).toLong())
        assertEquals(6L, f.lastMonthFromNow(age))
        assertEquals(6, f.activeMonthsIn(age, age))
        assertEquals(0, f.activeMonthsIn(age + 1, age))
        // 6 个月 × 5000 = 3 万，不是 6 万
        assertEquals(30_000.0, f.annualAmountIn(age, age), 1e-9)
        assertEquals(0.0, f.annualAmountIn(age + 1, age), 1e-9)
        // 逐月看：本月到第 5 个月走账，第 6 个月起一分不走
        for (m in 0..5) assertEquals(5000.0, f.amountAtMonth(m, age), 1e-9)
        assertEquals(0.0, f.amountAtMonth(6, age), 1e-9)
    }

    @Test
    fun halfYearStartProratesAcrossCalendarYears() {
        // 6 个月后开始、持续 24 个月 → 今年 6 个月、明年整 12 个月、后年 6 个月
        val f = item(amount = 5000.0, startAfterMonths = 6, durationMonths = 24)
        assertEquals(6, f.activeMonthsIn(age, age))
        assertEquals(12, f.activeMonthsIn(age + 1, age))
        assertEquals(6, f.activeMonthsIn(age + 2, age))
        assertEquals(0, f.activeMonthsIn(age + 3, age))
        assertEquals(0, f.activeMonthsIn(age - 1, age))
        assertEquals(30_000.0, f.annualAmountIn(age, age), 1e-9)
        assertEquals(60_000.0, f.annualAmountIn(age + 1, age), 1e-9)
        assertEquals(30_000.0, f.annualAmountIn(age + 2, age), 1e-9)
        // 三年合计正好 = 24 个月 × 5000
        var sum = 0.0
        for (y in 0..4) sum += f.annualAmountIn(age + y, age)
        assertEquals(120_000.0, sum, 1e-6)
    }

    @Test
    fun monthWindowIntersectsWithAgeWindowInsteadOfReplacingIt() {
        // 同时有「40 岁起」和「6 个月后」→ 取更晚的那条（40 岁 = 第 96 个月）
        val f = item(startAge = 40, startAfterMonths = 6)
        assertEquals(96, f.firstMonthFromNow(age))
        assertFalse(f.activeAtMonth(95, age))
        assertTrue(f.activeAtMonth(96, age))
        assertEquals(0, f.activeMonthsIn(39, age))
        assertEquals(12, f.activeMonthsIn(40, age))
        // 「持续 6 个月」和「到 45 岁」同时填 → 取更早结束的那条
        val g = item(startAge = 40, endAge = 60, durationMonths = 6)
        assertEquals(102L, g.lastMonthFromNow(age))
        assertEquals(6, g.activeMonthsIn(40, age))
        assertEquals(0, g.activeMonthsIn(41, age))
    }

    @Test
    fun quarterlyAndYearlyCyclesProrateByActiveMonths() {
        // 每季度 9000 = 3000/月的运行率，走 6 个月就是 18000
        val q = item(amount = 9000.0, cycle = FlowCycle.QUARTERLY, durationMonths = 6)
        assertEquals(18_000.0, q.annualAmountIn(age, age), 1e-9)
        // 每年 12000 = 1000/月，只走 3 个月就按 3000 计（模型不分那一刀落在几月，按窗口比例折）
        val y = item(amount = 12_000.0, cycle = FlowCycle.YEARLY, startAfterMonths = 9, durationMonths = 3)
        assertEquals(3, y.activeMonthsIn(age, age))
        assertEquals(3_000.0, y.annualAmountIn(age, age), 1e-9)
        assertEquals(0.0, y.annualAmountIn(age + 1, age), 1e-9)
    }

    @Test
    fun oneOffKeepsItsOldSemanticsEvenWithAMonthWindow() {
        // 一次性仍然只落在 onceAge 那一年、整笔进出，月窗口不改它的语义
        val f = item(amount = 300_000.0, cycle = FlowCycle.ONCE, onceAge = 36, startAfterMonths = 6, durationMonths = 3)
        assertEquals(0.0, f.annualAmountIn(35, age), 1e-9)
        assertEquals(300_000.0, f.annualAmountIn(36, age), 1e-9)
        assertEquals(0.0, f.annualAmountIn(37, age), 1e-9)
        assertEquals(1, f.activeMonthsIn(36, age))
        // 逐月合计 = 整笔一次，不重复
        var sum = 0.0
        for (m in 0..(60 * 12)) sum += f.amountAtMonth(m, age)
        assertEquals(300_000.0, sum, 1e-9)
        // 没填 onceAge：哪一年都不发生
        val bare = f.copy(onceAge = 0)
        assertEquals(0.0, bare.annualAmountIn(36, age), 1e-9)
        assertEquals(0.0, bare.amountAtMonth(59, age), 1e-9)
    }

    @Test
    fun monthSumAlwaysEqualsTheAnnualAmount() {
        // 这是两条口径的根：某年 12 个月的 amountAtMonth 合计必须等于那一年的 annualAmountIn
        val items = listOf(
            item(), item(startAge = 40), item(endAge = 45), item(startAge = 40, endAge = 45),
            item(startAfterMonths = 6), item(durationMonths = 6),
            item(startAfterMonths = 6, durationMonths = 18),
            item(startAfterMonths = 13, durationMonths = 47),
            item(startAge = 38, durationMonths = 6), item(startAfterMonths = 6, endAge = 41),
            item(amount = 9000.0, cycle = FlowCycle.QUARTERLY, startAfterMonths = 5, durationMonths = 19),
            item(amount = 12_000.0, cycle = FlowCycle.YEARLY, startAfterMonths = 7, durationMonths = 30),
            item(amount = 300_000.0, cycle = FlowCycle.ONCE, onceAge = 44),
            item(startAfterMonths = -5), item(durationMonths = 0)
        )
        items.forEach { f ->
            // 只核今年起的年份：推演里永远从「距今第 0 个月」往后数，去年和前年模型压根不看
            // （年额那一式对过去的年份仍按 v3.2 的年龄口径回答，为的是旧数据显示不变）
            for (y in 0..(until - age + 2)) {
                val byYear = f.annualAmountIn(age + y, age)
                var byMonth = 0.0
                for (m in 0 until 12) byMonth += f.amountAtMonth(y * 12 + m, age)
                assertEquals("y=$y ${f.startAfterMonths}/${f.durationMonths}/${f.startAge}/${f.endAge}", byYear, byMonth, 1e-9)
            }
        }
    }

    @Test
    fun zeroAndNegativeWindowFieldsFallBackToV32Behaviour() {
        // 手改过的 JSON 里出现负数 / 0：一律当成「没启用这条约束」，绝不能算出空窗口把这笔钱抹掉
        val legacy = item(amount = 5000.0, startAge = 40, endAge = 60)
        listOf(
            legacy.copy(startAfterMonths = 0, durationMonths = 0),
            legacy.copy(startAfterMonths = -12, durationMonths = -1),
            legacy.copy(startAfterMonths = Int.MIN_VALUE, durationMonths = Int.MIN_VALUE)
        ).forEach { same ->
            assertFalse(same.hasMonthWindow)
            for (a in age..100) {
                assertEquals("$a 岁年额必须和 v3.2 一致", same.annualAmountIn(a), same.annualAmountIn(a, age), 1e-12)
                assertEquals(same.activeAt(a), same.activeAtMonth((a - age) * 12, age))
                if (same.activeAt(a)) assertEquals(12, same.activeMonthsIn(a, age)) else assertEquals(0, same.activeMonthsIn(a, age))
            }
        }
    }

    // ===== 四、界面文案：换算后的真实年龄区间 + 月份中文说法 =====

    @Test
    fun ageRangeTextSpellsOutTheConvertedWindow() {
        val f = item(startAfterMonths = 6, durationMonths = 18)
        val text = f.ageRangeText(age)
        assertTrue("该写出「6 个月后开始」: $text", text.contains("6 个月后开始"))
        assertTrue("该写出「持续 1 年 6 个月」: $text", text.contains("持续 1 年 6 个月"))
        assertTrue("要给出换算后的真实年龄区间: $text", text.contains("32 ~ 33 岁"))
        // 老数据（只有年龄）一个字都不能变
        assertEquals("40 ~ 60 岁", item(startAge = 40, endAge = 60).ageRangeText(age))
        assertEquals("一直发生", item().ageRangeText(age))
        assertEquals("到 60 岁为止", item(endAge = 60).ageRangeText(age))
        assertEquals("36 岁那一年一次", item(cycle = FlowCycle.ONCE, onceAge = 36).ageRangeText(age))
    }

    @Test
    fun monthsPhraseReadsLikeChinese() {
        assertEquals("6 个月", monthsPhrase(6))
        assertEquals("1 年", monthsPhrase(12))
        assertEquals("2 年", monthsPhrase(24))
        assertEquals("1 年 6 个月", monthsPhrase(18))
        assertEquals("2 年 1 个月", monthsPhrase(25))
        assertEquals("0 个月", monthsPhrase(0))
        assertEquals("0 个月", monthsPhrase(-5))
    }
}
