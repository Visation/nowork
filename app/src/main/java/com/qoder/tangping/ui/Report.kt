package com.qoder.tangping.ui

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.domain.GainPeriod
import com.qoder.tangping.domain.Plan
import com.qoder.tangping.domain.currentValueCny
import com.qoder.tangping.domain.currentValueCnyDeducted
import com.qoder.tangping.domain.totalCnyDeducted
import com.qoder.tangping.domain.gainsByMarketValue
import com.qoder.tangping.domain.periodTotal
import com.qoder.tangping.domain.startDateOrNull
import com.qoder.tangping.domain.stockMarketGroups
import com.qoder.tangping.domain.todayGainLabelFor
import java.time.LocalDate

/**
 * 分享报表的内容（v2.7）：纯数据 + 文本，渲染在 [ReportImage] 里。
 * 金额一律走 [wan] / [amountNum]，所以「隐藏金额」打开时报表里也是掩码，
 * **百分比照常写进图片**——这正是隐藏模式想给别人看的东西。
 */
data class ReportRow(
    val label: String,
    val value: String,
    val note: String? = null,
    val emphasis: Boolean = false
)

data class ReportSection(val title: String, val rows: List<ReportRow>)

data class ReportSpec(
    val appName: String,
    val stamp: String,
    val masked: Boolean,
    val headlineLabel: String,
    val headlineValue: String,
    val progress: Float,
    val progressText: String,
    /** 有没有设躺平目标线（v2.9）：没设时不画那条 0% 的进度条，也不写「完成度 0%」 */
    val targetSet: Boolean = true,
    val verdict: String,
    val sections: List<ReportSection>,
    val footer: String
)

fun buildReport(data: AppData, plan: Plan, today: LocalDate, stamp: String): ReportSpec {
    val s = data.settings
    val total = data.totalCnyDeducted(today)

    // 没设目标线时 target / progress / gapToTarget 全是 0，照原样写进报表就成了「完成度 0%、还差 0 元」
    val progressRows = listOfNotNull(
        if (plan.targetSet) ReportRow("躺平目标", wan(plan.target), note = plan.targetSource)
        else ReportRow("躺平目标", "未设置", note = plan.targetSource),
        if (plan.targetSet) ReportRow("完成度", pct(plan.progress), emphasis = true)
        else ReportRow("完成度", "未设目标线，不算完成度"),
        when {
            !plan.targetSet -> ReportRow("判断依据", "只看够不够花、会不会提前见底")
            plan.gapToTarget > 0 -> ReportRow("还差", wan(plan.gapToTarget))
            else -> ReportRow("目标线", "已达成")
        }
    )

    val keyRows = listOfNotNull(
        ReportRow(
            "现在能否正式躺平",
            if (plan.canLieFlat) "可以" else "还不能",
            emphasis = true
        ),
        ReportRow("推荐躺平岁数", plan.recommendedAge?.let { "$it 岁" } ?: "规划期内够不着"),
        ReportRow("计划躺平岁数", "${plan.lieFlatAge} 岁"),
        ReportRow("躺平后每月可花", wan(plan.safeMonthly), note = "${plan.drawFromAge} 岁起 · 共 ${plan.drawMonths} 个月"),
        ReportRow("每月自动新增", wan(plan.monthlyAddTotal))
    )

    val strategyRows = listOfNotNull(
        ReportRow(
            "每月还需多攒",
            plan.requiredExtraMonthlyAdd?.let { "+" + wan(it) } ?: "已达标",
            note = "存到 ${plan.lieFlatAge} 岁"
        ),
        // v3.3：这条达标时间现在真的把额外收支算进去了（含起始时间 / 持续时长折算后的每一刀）
        ReportRow(
            "按现有节奏达标", plan.yearsToTargetText ?: "规划期内追不上",
            note = "含每月自动新增与额外收支" + if (data.cashFlows.any { it.hasMonthWindow }) "（按月起止折算）" else ""
        )
    )

    // v3.0：额外收支按各自周期折成「摊到每月」后进报表，一次性单独列，绝不混进月均
    // v3.3：筛「摊到每月」那一批改按**本月**是否在发生 —— 半年后才开始的房贷、只走 6 个月的装修分期，
    // 这个月压根没走账，不该算进报表里的净现金流（金额也改用 amountAtMonth，月窗口下就是当月那一刀）
    val recurring = data.cashFlows.filter { it.activeAtMonth(0, s.currentAge) }
    val onceRows = data.cashFlows.filter { it.cycle == FlowCycle.ONCE && it.onceAge > 0 }
    val cashflowRows = mutableListOf<ReportRow>()
    if (recurring.isNotEmpty() || onceRows.isNotEmpty()) {
        val net = recurring.sumOf { if (it.isIncome) it.amountAtMonth(0, s.currentAge) else -it.amountAtMonth(0, s.currentAge) }
        cashflowRows += ReportRow(
            "摊到每月的净现金流",
            (if (net >= 0) "+" else "−") + wan(kotlin.math.abs(net)),
            note = "进 ${wan(recurring.sumOf { if (it.isIncome) it.amountAtMonth(0, s.currentAge) else 0.0 })}" +
                    " / 出 ${wan(recurring.sumOf { if (it.isIncome) 0.0 else it.amountAtMonth(0, s.currentAge) })}" +
                    "（只算本月真在发生的那些笔），都直接走本金"
        )
        onceRows.forEach { f ->
            cashflowRows += ReportRow(
                "一次性 · ${f.name}（${f.onceAge} 岁）",
                (if (f.isIncome) "+" else "−") + wan(f.monthlyAmount),
                note = f.cycleLabel()
            )
        }
    }

    val byCategory = data.categories.map { c ->
        c.label to data.entries.filter { it.categoryId == c.id }.sumOf { it.currentValueCnyDeducted(data, today, today) }
    }.filter { it.second > 0 }.sortedByDescending { it.second }.take(5)
    val allocationRows = byCategory.map { (label, v) ->
        ReportRow(label, wan(v), note = if (total > 0) pct(v / total) else "—")
    } + stockMarketReportRows(data, today)

    val gainEntries = data.entries.filter {
        it.categoryId == Builtins.STOCK || it.categoryId == Builtins.ALIPAY || it.categoryId == Builtins.BANK
    }
    val gainRows = if (gainEntries.isEmpty()) emptyList() else GainPeriod.values().map { p ->
        val t = periodTotal(gainEntries, p, data, today)
        ReportRow(
            // 现价不是今天取的，就不能再说成「今日收益」（v2.9）
            (if (p == GainPeriod.TODAY) todayGainLabelFor(gainEntries, today) else p.label) + "收益",
            (if (t.amountCny >= 0) "+" else "−") + wan(kotlin.math.abs(t.amountCny)),
            note = t.pct?.let { signedPct(it) } ?: "—",
            emphasis = p == GainPeriod.TODAY
        )
    }

    val sections = listOfNotNull(
        ReportSection("躺平进度", progressRows),
        ReportSection("关键结论", keyRows),
        ReportSection("攒钱策略", strategyRows),
        ReportSection("额外收支", cashflowRows).takeIf { cashflowRows.isNotEmpty() },
        ReportSection("资产分布", allocationRows).takeIf { allocationRows.isNotEmpty() },
        ReportSection("收益 · 实时计算", gainRows).takeIf { gainRows.isNotEmpty() }
    )

    val verdict = when {
        plan.canLieFlat -> "目标线已够上，现金流也撑得住 —— 可以正式躺平"
        plan.recommendedAge != null -> "再攒到 ${plan.recommendedAge} 岁，两条判据就都过了"
        else -> "按现在的节奏，规划期内还够不着目标线"
    }

    return ReportSpec(
        appName = "我要躺平",
        stamp = stamp,
        masked = Privacy.hideAmounts,
        headlineLabel = "总资产",
        headlineValue = wan(plan.totalNow),
        progress = plan.progress.toFloat().coerceIn(0f, 1f),
        progressText = if (plan.targetSet) pct(plan.progress) else "未设目标线",
        targetSet = plan.targetSet,
        verdict = verdict,
        sections = sections,
        footer = "数据只存本机 · 行情仅供参考，不构成投资建议 · 我要躺平 v4.0" +
                "\n" + gainBasisNote(gainEntries) +
                if (Privacy.hideAmounts) "\n金额已隐藏，仅展示百分比" else ""
    )
}

/**
 * 股票分市场那几行（v3.6），接在「资产分布」后面：一个**真有持仓**的市场两行。
 *
 * - 第一行：这个市场的总盈亏（比例 + 市值，币种填岔时再带一份原币市值）；
 * - 第二行：这个市场四个区间的收益百分比。
 *
 * 金额一律走 [wan] / [amountNum]，所以「隐藏金额」打开时这些位置就是掩码，
 * 而**比例与百分比留在文字里** —— 和既有那些收益行同一套口径（`gainRows` 也是 value 金额 / note 百分比）。
 * 数字全来自 domain 的 [stockMarketGroups]，与股票类目页那个面板同一份算法，各市场之和 == 类目合计。
 */
fun stockMarketReportRows(data: AppData, today: LocalDate): List<ReportRow> {
    val stocks = data.entries.filter { it.categoryId == Builtins.STOCK }
    return stockMarketGroups(stocks, data.settings).flatMap { g ->
        val st = g.cny
        val book = g.nativeBook ?: g.native.firstOrNull()
        val gains = g.gains(data, today).associate { it.period to it.cny }
        val dayLabel = todayGainLabelFor(g.entries, today)
        val nativePart = if (book != null && book.currency != Currency.CNY)
            " · 原币 ${fxTag(book.currency)}${amountNum(book.summary.marketCny)}" else ""
        listOf(
            ReportRow(
                "${g.label}盈亏（${st.count} 笔）",
                if (st.hasPnl) (if (st.pnlCny >= 0) "+" else "−") + wan(kotlin.math.abs(st.pnlCny)) else "—",
                note = "比例 " + (if (st.hasPnl) signedPct(st.pnlPct!!) else "—") +
                        " · 市值 ${wan(st.marketCny)}$nativePart"
            ),
            ReportRow(
                "${g.label}区间收益",
                gains[GainPeriod.TODAY]?.let { t ->
                    if (t.counted == 0) "—"
                    else (if (t.amountCny >= 0) "+" else "−") + wan(kotlin.math.abs(t.amountCny))
                } ?: "—",
                note = GainPeriod.values().joinToString(" · ") { p ->
                    val t = gains[p] ?: return@joinToString "${p.label} —"
                    val head = if (p == GainPeriod.TODAY) dayLabel else p.label
                    "$head ${t.pct?.let { signedPct(it) } ?: "—"}" + if (t.missing > 0) "（${t.counted}/${t.counted + t.missing} 笔）" else ""
                }
            )
        )
    }
}

/** 币种符号：报表里不用「美元 / 港元」这种带「元」字的词，隐藏金额时那些位置本来就是掩码，符号留着只说明单位 */
private fun fxTag(c: Currency): String = when (c) {
    Currency.USD -> "\$"
    Currency.HKD -> "HK\$"
    Currency.CNY -> "¥"
}

/**
 * 报表页脚那一句计提口径（v3.5）。
 * 只说「按什么天数算」，不带任何金额，所以「隐藏金额」模式下也能原样印在图片上。
 */
fun gainBasisNote(entries: List<AssetEntry>): String {
    val dated = entries.count { !it.gainsByMarketValue() && it.startDateOrNull() != null }
    return when {
        dated == 0 -> "利息按区间已过天数计提，填上存入日期更准"
        else -> "利息按真实持有天数计提（$dated 笔已填存入日期）"
    }
}
