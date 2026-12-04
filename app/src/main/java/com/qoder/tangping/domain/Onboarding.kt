package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Child
import com.qoder.tangping.data.CityTarget
import com.qoder.tangping.data.InterestMode
// v4.0：这两个只是**展示**格式化（读 Privacy 快照），不参与测算，口径与四个页面完全一致
import com.qoder.tangping.ui.pct
import com.qoder.tangping.ui.wan

/**
 * 新手引导的全部判断都放这里（纯函数，可在 JVM 单测里跑），界面只负责收集答案。
 *
 * 关键约束：老用户升级后绝不能被再塞一次向导 —— 所以是否显示引导看的不是「有没有 onboarded 标记」，
 * 而是「标记没打 且 一条资产都没记」，两者同时成立才算第一次用。
 */
enum class OnboardStep { WELCOME, AGE, GOAL, MONEY, KID, SUMMARY }

/** 向导里收集到的答案，单位和配置页一致（金额=元，收益/通胀=百分数） */
data class OnboardingAnswers(
    val currentAge: Int = 32,
    val lieFlatAge: Int = 45,
    val planUntilAge: Int = 80,
    val city: String = "成都",
    /** > 0 时优先于城市预设 */
    val customTarget: Double = 0.0,
    val householdSize: Int = 3,
    val perCapitaMonthlyCost: Double = 3000.0,
    /** 现在手上能用于躺平的钱（首次使用时会写成一条银行储蓄） */
    val totalNow: Double = 0.0,
    /** 每月能稳定多攒多少 */
    val monthlyAdd: Double = 0.0,
    val annualReturn: Double = 3.0,
    val children: List<Child> = emptyList()
)

/** 三个年龄必须守住 currentAge ≤ 计划躺平岁数 < 躺平到几岁，改任何一个都顺手夹紧另外两个 */
fun clampAges(currentAge: Int, lieFlatAge: Int, planUntilAge: Int): Triple<Int, Int, Int> {
    val until = planUntilAge.coerceAtLeast(currentAge + 1)
    val start = lieFlatAge.coerceIn(currentAge, (until - 1).coerceAtLeast(currentAge))
    return Triple(currentAge, start, until)
}

/** 是否该弹新手引导：没打标记、并且确实一笔资产 / 一条收支都没记 */
fun needsOnboarding(data: AppData): Boolean =
    !data.settings.onboarded && data.entries.isEmpty() && data.cashFlows.isEmpty()

/** 从已有数据回填向导，重走一遍时不会看到一堆默认值 */
fun answersFrom(data: AppData): OnboardingAnswers {
    val s = data.settings
    return OnboardingAnswers(
        currentAge = s.currentAge,
        lieFlatAge = s.lieFlatAge,
        planUntilAge = s.planUntilAge,
        city = s.city,
        customTarget = s.customTarget,
        householdSize = s.householdSize,
        perCapitaMonthlyCost = s.perCapitaMonthlyCost,
        totalNow = data.entries.sumOf { it.valueCny(s) },
        monthlyAdd = data.entries.sumOf { it.monthlyAddCny(s) },
        annualReturn = s.annualReturn,
        children = s.children
    )
}

/** 某一步还缺什么；空列表 = 可以继续 */
fun stepIssues(
    step: OnboardStep,
    a: OnboardingAnswers,
    cityTargets: List<CityTarget>
): List<String> = when (step) {
    OnboardStep.WELCOME, OnboardStep.SUMMARY -> emptyList()
    OnboardStep.KID -> if (a.children.any { it.age < 0 || it.age > 40 })
        listOf("孩子岁数填 0~40 之间；已经经济独立的可以不算进来，到配置页改计提标准更合适。") else emptyList()
    OnboardStep.AGE -> buildList {
        if (a.currentAge < 16 || a.currentAge > 90) add("当前年龄填 16~90 之间。")
        if (a.lieFlatAge <= a.currentAge) add("计划躺平岁数要晚于当前年龄 —— 至少明年。")
        if (a.planUntilAge <= a.lieFlatAge) add("「钱要撑到几岁」必须晚于计划躺平岁数，否则没有支出期。")
    }
    OnboardStep.GOAL -> buildList {
        val hasCity = cityTargets.any { it.name.trim() == a.city.trim() && it.amount > 0 }
        if (a.customTarget <= 0.0 && !hasCity)
            add("躺平目标还没定：选一个有预设的城市，或者填一个自定义金额（万元）。")
        if (a.householdSize < 1 || a.householdSize > 12) add("家庭人口填 1~12 之间。")
        if (a.perCapitaMonthlyCost <= 0.0) add("人均月开销不能是 0，不然「够不够花」没有意义。")
    }
    OnboardStep.MONEY -> buildList {
        if (a.totalNow < 0 || a.totalNow > 1.0e11) add("现有存款看起来不太对，按元填，比如 30 万就填 300000。")
        if (a.monthlyAdd < 0) add("每月多攒不能是负数；如果有固定净支出，去「收支」里记额外支出。")
        if (a.totalNow <= 0.0 && a.monthlyAdd <= 0.0)
            add("至少给一个数：现在手上有多少，或者每月能攒多少 —— 两个都是 0 就算不出进度。")
        if (a.annualReturn < 0 || a.annualReturn > 20) add("年化收益填 0~20 之间的百分数，保守一点更耐算。")
    }
}

/** 整个向导的缺项汇总（完成按钮前的最后一道检查） */
fun onboardingIssues(a: OnboardingAnswers, cityTargets: List<CityTarget>): List<String> =
    OnboardStep.values().flatMap { stepIssues(it, a, cityTargets) }.distinct()

/**
 * 把答案落成数据。markDone=false 时只算预览、不打「已完成」标记。
 *
 * 只有一种情况会新增资产条目：原来一笔都没有（第一次用）。已经有账的用户重走向导，
 * 条目原样不动 —— 数字要改请到「资产」页改，免得引导把真实持仓覆盖成一个大整数。
 */
fun applyOnboarding(base: AppData, a: OnboardingAnswers, markDone: Boolean = true): AppData {
    val (current, lie, until) = clampAges(a.currentAge, a.lieFlatAge, a.planUntilAge)
    val s = base.settings.copy(
        currentAge = current,
        lieFlatAge = lie,
        planUntilAge = until,
        city = a.city.trim(),
        customTarget = if (a.customTarget > 0) a.customTarget else 0.0,
        householdSize = a.householdSize.coerceIn(1, 12),
        perCapitaMonthlyCost = a.perCapitaMonthlyCost,
        annualReturn = a.annualReturn,
        children = a.children.map { it.copy(name = it.name.ifBlank { "孩子" }) },
        onboarded = markDone || base.settings.onboarded
    )
    val entries = if (base.entries.isEmpty() && (a.totalNow > 0 || a.monthlyAdd > 0)) {
        listOf(
            AssetEntry(
                categoryId = Builtins.BANK,
                name = "起步资金",
                amount = a.totalNow,
                monthlyAdd = a.monthlyAdd,
                annualRate = a.annualReturn,
                interestMode = InterestMode.NONE,
                note = "新手引导里填的第一笔钱，之后请到「资产」页按真实账户拆开记"
            )
        )
    } else base.entries
    return base.copy(settings = s, entries = entries)
}

/** 预览用的数据：改了配置但不打「已完成」标记，方便在总结页现算 */
fun previewOnboarding(base: AppData, a: OnboardingAnswers): AppData =
    applyOnboarding(base, a, markDone = false)

/** 向导写完的一句人话总结，避免用户在总结页还要自己拼数字 */
fun onboardingVerdict(plan: Plan): String {
    val pct = (plan.progress * 100).coerceIn(0.0, 999.0)
    val tone = when {
        plan.target <= 0.0 -> "还没定躺平目标金额"
        plan.progress >= 1.0 -> "目标金额已经越过了（${pctOf(pct)}），现在只看每月够不够花"
        plan.progress < 0.1 -> "目前进度 ${pctOf(pct)}，还早，先把每月能攒的钱填准"
        plan.progress < 0.5 -> "目前进度 ${pctOf(pct)}，方向已经有了"
        else -> "目前进度 ${pctOf(pct)}，离躺平线不算远了"
    }
    // 差多少是每个进度段都要说的，别只在「过半」之后才提
    val head = if (plan.target > 0.0 && plan.progress < 1.0)
        "$tone，还差 ${wanShort(plan.gapToTarget)}" else tone
    val m = plan.monthsToTarget
    val pace = when {
        // 没设目标线就谈不上「追不追得上」：target<=0 时 monthsToTarget 本来就是 null，
        // 老代码会把它念成「照现在的节奏追不上那条固定的目标线」（v2.9）
        plan.target <= 0.0 -> null
        m == null -> "照现在的节奏追不上那条固定的目标线，得提高每月新增或者降低目标"
        m <= 0 -> null
        m < 12 -> "按现在的节奏大约 $m 个月攒够"
        m % 12 == 0 -> "按现在的节奏大约 ${m / 12} 年攒够"
        else -> "按现在的节奏大约 ${m / 12} 年 ${m % 12} 个月攒够"
    }
    // 总结页那句「比开销多/少」按今天（现价）口径说，才和上面配置里填的月开销对得上
    val today = plan.atToday
    val cash = if (today.monthlySurplus >= 0)
        "每月可花 ${wanShort(today.monthlyUsable)}，比家庭月开销多 ${wanShort(today.monthlySurplus)}"
    else
        "每月可花 ${wanShort(today.monthlyUsable)}，比家庭月开销少 ${wanShort(-today.monthlySurplus)}"
    val age = when {
        plan.recommendedAge != null -> "按这个节奏最早 ${plan.recommendedAge} 岁敢停"
        plan.cashOnlyAge != null -> "钱够花的那年是 ${plan.cashOnlyAge} 岁，但那时还没够上目标线，得再攒"
        else -> "暂时推不出「最早几岁敢停」"
    }
    return listOfNotNull(head, pace, cash, age).joinToString("。", postfix = "。")
}

/**
 * v4.0：引导页这几句人话里的数字也走全站同一个展示口径 —— HALF_UP 固定三位小数，
 * 单位只是后缀（元 / 万 / 亿 / %）。以前这里是 `%.1f` + `v.toLong()`：
 * 一位小数把 650.04 万写成「650 万」还算好，`v.toLong()` 却会把 1234.5678 元朝零截成 1234 元。
 *
 * 只换**展示**：[onboardingVerdict] 里那些比较（progress 分段、surplus 正负）
 * 仍然吃 domain 算出来的全精度 double，没有一处为了显示提前舍入。
 *
 * 入参 `v` 已经是百分数（7.143 → 7.143%），[pct] 收的是比例，所以这里除回 100；
 * 这一来一回是恒等的（100 是精确的二进制倍数），不会额外引入舍入。
 */
private fun pctOf(v: Double): String = pct(v / 100.0)

/** 元 / 万 / 亿自适应，换算完照样三位小数；掩码口径跟 [wan] 一致（v2.7） */
private fun wanShort(v: Double): String = wan(v)
