package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.InterestMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.pow

/**
 * v4.4：支出挂资金来源，真实扣减对应资金池。
 *
 * 一笔支出选了资金池（储蓄 / 理财 / 养老金 / 公积金 / 自定义条目）之后，它就不只是推演里的
 * 「未来流出」，而是**已经真实花掉的钱**：从「扣款起始日」起按条目自己的周期（每月 / 每季 / 每年）
 * 逐期从池子里扣，一次性支出按填的日期扣一次。
 *
 * 扣减的计息口径（工单：记息从扣减当日更新计算，不从最开始的存入时间倒算）：
 * · 扣减当日先把池子滚到那天（每笔钱按自己的起息 / 进场日到当天的真实天数），
 *   **被扣走的那部分连本带息一起出账**；
 * · 剩余的钱以自己的新余额继续按原来的各笔起息日往后滚 —— 复利从扣减日的新余额续滚，
 *   单利剩余本金继续按日计提，都不会把扣走的钱再按最初存入日重算回去；
 * · 扣穿允许负数（账本照实记，界面亮红提示），不截断不遮掩。
 *
 * 金额口径：收支页金额是人民币，池子可能是外币 —— 扣款按配置汇率折成池子原币；
 * 汇率没填（≤ 0）折不出来，这笔滚扣直接跳过（界面上会说明）。
 *
 * 全是纯函数：asOf / ref 由调用方注入，这里不读系统时钟。
 */

/** 周期的月步长：每月 1、每季 3、每年 12；一次性 = 0（只按起始日扣一笔） */
private fun FlowCycle.stepMonths(): Int = when (this) {
    FlowCycle.MONTHLY -> 1
    FlowCycle.QUARTERLY -> 3
    FlowCycle.YEARLY -> 12
    FlowCycle.ONCE -> 0
}

/**
 * 这笔支出到 [asOf] 为止**真实发生过**的扣款日期列表（v4.4，升序）。
 * 只认 [CashFlowItem.deductStart] 这个真实日期：为空 = 还没定起始日 = 一笔不扣
 * （弹窗在挂池保存时盖上当天）。循环型从起始日起按周期逐期落日期，一次性只落起始日那一笔；
 * 起止年龄按发生日的估岁闸门（[currentAge] 锚在 [ref] = 今天）。月窗口按「距今」记，不映射历史日期，不参与。
 */
fun CashFlowItem.occurrenceDates(asOf: LocalDate, ref: LocalDate, currentAge: Int): List<LocalDate> {
    if (isIncome || monthlyAmount <= 0.0) return emptyList()
    val start = parseStartDate(deductStart) ?: return emptyList()
    if (start.isAfter(asOf)) return emptyList()
    if (cycle == FlowCycle.ONCE) return listOf(start)
    val step = cycle.stepMonths()
    if (step <= 0) return emptyList()
    val gated = startAge > 0 || endAge > 0
    val out = ArrayList<LocalDate>()
    var k = 0L
    while (k < 1200L) {
        val d = start.plusMonths(k * step)
        if (d.isAfter(asOf)) break
        val ageOn = currentAge + Math.floorDiv(ChronoUnit.MONTHS.between(ref, d).toInt(), 12)
        if (!gated || activeAt(ageOn)) out.add(d)
        k++
    }
    return out
}

/** 池子挂支出时该不该列出（股票按市值卖，不挂资金池；活期账户自己可以） */
fun AssetEntry.canBeExpensePool(): Boolean = !gainsByMarketValue()

/**
 * 截至 [asOf] 这笔池子**已实现**的扣款列表（按日期升序，金额为池子原币）。
 * [ref] 是「今天」基准（估发生日的年龄用；对过去日期取值时也要传真今天）。
 *
 * 只认真实日期（deductStart）：为空 = 没定起始日 = 不滚扣（弹窗在挂池时强制填）。
 * 循环型的起止年龄按发生日的估岁闸门（activeAt），月窗口按「距今」记不映射历史，不参与。
 */
fun AppData.poolDeductions(entryId: String, asOf: LocalDate, ref: LocalDate = asOf): List<Pair<LocalDate, Double>> {
    val s = settings
    val pool = entries.firstOrNull { it.id == entryId } ?: return emptyList()
    if (!pool.canBeExpensePool()) return emptyList()
    val fx = fxToCny(pool.currency, s)
    if (fx <= 0.0) return emptyList()
    val out = ArrayList<Pair<LocalDate, Double>>()
    cashFlows.forEach { f ->
        if (f.sourceEntryId != entryId) return@forEach
        f.occurrenceDates(asOf, ref, s.currentAge).forEach { out.add(it to f.monthlyAmount / fx) }
    }
    return out.sortedBy { it.first }
}

/** 扣减后的池子状态：value = 当前本息（原币，可能为负 = 扣穿）；SIMPLE 另给剩余本金基数 */
internal fun AssetEntry.deductedState(data: AppData, asOf: LocalDate, ref: LocalDate = asOf): Pair<Double, Double> {
    val ded = data.poolDeductions(id, asOf, ref)
    if (ded.isEmpty()) {
        val v = accruedValueRaw(asOf)
        val principal = amount + accrualPeriods(asOf) * monthlyAdd
        return v to if (interestMode == InterestMode.SIMPLE) principal else v
    }
    val due = maturityDate()
    val end = if (due != null && due.isBefore(asOf)) due else asOf
    val r = annualRate / 100.0
    val accrues = r > 0.0 && interestMode != InterestMode.NONE
    // 进场笔：有锚点走和加仓同一条时间轴；没锚点时本金按最早事件日进场（不计息，只作扣减的底数）
    val anchor = startDateOrNull() ?: parseStartDate(createdAt)
    val deposits = ArrayList<Pair<LocalDate, Double>>()
    if (anchor == null) {
        val first = ded.firstOrNull()?.first ?: asOf
        basePrincipalRaw().takeIf { it > 0.0 }?.let { deposits.add(first to it) }
        lots.forEach { l -> l.dateOrNull()?.let { if (!it.isAfter(asOf)) deposits.add(it to l.amount) } }
    } else {
        deposits.addAll(accrualPieces(asOf))
    }
    // 扣减 = 负额的进场事件；同日先计进账再扣款
    val events = (deposits + ded.map { it.first to -it.second })
        .sortedWith(compareBy({ it.first }, { -it.second }))
    if (!accrues) {
        val total = events.sumOf { it.second }
        return total to total
    }
    if (interestMode == InterestMode.COMPOUND) {
        // 复利：余额整体按日滚；扣减当天先滚到当天再整笔减 —— 剩下的钱自然从新余额续滚
        var v = 0.0
        var cursor: LocalDate? = null
        for ((d, amt) in events) {
            val c = cursor
            if (c != null) {
                val segEnd = if (d.isBefore(end)) d else end
                val days = ChronoUnit.DAYS.between(c, segEnd).toInt()
                if (days > 0) v *= (1.0 + r).pow(days / 365.0)
            }
            v += amt
            if (cursor == null || d.isAfter(cursor)) cursor = d
        }
        cursor?.let { c ->
            val days = ChronoUnit.DAYS.between(c, end).toInt()
            if (days > 0) v *= (1.0 + r).pow(days / 365.0)
        }
        return v to v
    }
    // 单利：本金基数与利息分开记。扣减按当天「本 + 息」的比例等比拆（被扣走的连本带息出账），
    // 剩余本金继续按日计提，绝不再为扣走的部分计息
    var base = 0.0
    var interest = 0.0
    var cursor: LocalDate? = null
    for ((d, amt) in events) {
        val c = cursor
        if (c != null) {
            val segEnd = if (d.isBefore(end)) d else end
            val days = ChronoUnit.DAYS.between(c, segEnd).toInt()
            if (days > 0) interest += base * r * days / 365.0
        }
        if (amt >= 0.0) {
            base += amt
        } else {
            val v = base + interest
            if (v > 0.0) {
                val keep = (v + amt) / v
                base *= keep
                interest *= keep
            } else {
                base += amt
            }
        }
        if (cursor == null || d.isAfter(cursor)) cursor = d
    }
    cursor?.let { c ->
        val days = ChronoUnit.DAYS.between(c, end).toInt()
        if (days > 0) interest += base * r * days / 365.0
    }
    return (base + interest) to base
}

/** 扣减后的当前本息（原币）；没挂支出的池子与 [accruedValueRaw] 逐分相同 */
fun AssetEntry.valueAfterDeductionsRaw(data: AppData, asOf: LocalDate, ref: LocalDate = asOf): Double =
    deductedState(data, asOf, ref).first

/** 扣减后的当前本息（折人民币）；没挂支出的池子与 [currentValueCny] 逐分相同 */
fun AssetEntry.currentValueCnyDeducted(data: AppData, today: LocalDate, ref: LocalDate = today): Double {
    val s = data.settings
    if (!hasDeductionsOn(data, today, ref)) return currentValueCny(s, today)
    return valueAfterDeductionsRaw(data, today, ref) * fxToCny(currency, s)
}

/** 有没有已实现的扣款（快路径判据，避免每次全量模拟） */
fun AssetEntry.hasDeductionsOn(data: AppData, asOf: LocalDate, ref: LocalDate = asOf): Boolean =
    !gainsByMarketValue() && data.poolDeductions(id, asOf, ref).isNotEmpty()

/** 全部资产合计（折人民币，v4.4 含真实扣减）—— 总额 / 类目 / 报表共用这一个出口 */
fun AppData.totalCnyDeducted(today: LocalDate): Double =
    entries.sumOf { it.currentValueCnyDeducted(this, today, today) }

/** 已实现扣款（笔数、折人民币合计），界面上的「已扣 −N 笔 · −X」用它 */
fun AppData.deductedSoFar(entryId: String, today: LocalDate): Pair<Int, Double> {
    val pool = entries.firstOrNull { it.id == entryId } ?: return 0 to 0.0
    val fx = fxToCny(pool.currency, settings)
    if (fx <= 0.0) return 0 to 0.0
    val ded = poolDeductions(entryId, today, today)
    return ded.size to ded.sumOf { it.second } * fx
}

/** 该池有没有因「汇率没填」而落空的挂池支出（界面要说明，不能装看不见） */
fun AppData.hasSkippedPoolDeductions(entryId: String): Boolean {
    val pool = entries.firstOrNull { it.id == entryId } ?: return false
    if (!pool.canBeExpensePool()) return false
    if (fxToCny(pool.currency, settings) > 0.0) return false
    return cashFlows.any { !it.isIncome && it.sourceEntryId == entryId && it.monthlyAmount > 0.0 }
}

/**
 * 到期本息预览（v4.4 含扣减）：从**扣减后的当前本息**起滚剩余期限，
 * 单利的未来利息只对剩余本金计；没挂支出的池子与 [maturityCny] 逐分相同。
 */
fun AppData.maturityCnyDeducted(e: AssetEntry, today: LocalDate): Double {
    if (!e.hasDeductionsOn(this, today, today)) return e.maturityCny(settings, today)
    val (v, principal) = e.deductedState(this, today, today)
    return e.maturityRawFrom(v, principal, today) * fxToCny(e.currency, settings)
}

/** 收益拆解（v4.4 含扣减）：净本金 = 本金 + 已发生新增 − 已扣款，主值 − 净本金 = 收益 */
fun AssetEntry.interestPortionDeducted(data: AppData, today: LocalDate): Double {
    if (!hasDeductionsOn(data, today, today)) return interestPortionRaw(today)
    val v = valueAfterDeductionsRaw(data, today, today)
    val fx = fxToCny(currency, data.settings)
    if (fx <= 0.0) return 0.0
    val netPrincipal = (amount + accrualPeriods(today) * monthlyAdd -
            data.deductedSoFar(id, today).second / fx).coerceAtLeast(0.0)
    return (v - netPrincipal).coerceAtLeast(0.0)
}

// ===== v4.4 去重补丁：挂池支出在推演里只计「今天之后还会发生的」 =====

/** 这条支出是否已经真实挂池滚扣（与 poolDeductions 同一套成立条件） */
fun AppData.isPoolDeducted(f: CashFlowItem): Boolean {
    if (f.isIncome || f.sourceEntryId.isBlank() || f.monthlyAmount <= 0.0) return false
    val pool = entries.firstOrNull { it.id == f.sourceEntryId } ?: return false
    if (!pool.canBeExpensePool()) return false
    if (fxToCny(pool.currency, settings) <= 0.0) return false
    return parseStartDate(f.deductStart) != null
}

/** 挂池滚扣中的支出条目 id 集合 —— 推演按「只计未来」去重，防止本年已扣月份再扣一遍 */
fun AppData.poolDeductedFlowIds(): Set<String> =
    cashFlows.filter { isPoolDeducted(it) }.map { it.id }.toSet()

/**
 * 今天之后还没发生的扣款日：起始日按周期往后排，只取晚于 [today]、不晚于 [horizon] 的日期；
 * 年龄闸门按发生日的估岁（[currentAge] 锚在 [today]）逐年判，一次性只看日期。
 * 账本已扣的期数不在这里出现 —— 它们已经真实减少了资产基数，推演再扣就是双算。
 */
internal fun CashFlowItem.pendingDates(today: LocalDate, currentAge: Int, horizon: LocalDate): List<LocalDate> {
    val start = parseStartDate(deductStart) ?: return emptyList()
    if (monthlyAmount <= 0.0) return emptyList()
    if (cycle == FlowCycle.ONCE)
        return if (start.isAfter(today) && !start.isAfter(horizon)) listOf(start) else emptyList()
    val step = cycle.stepMonths()
    if (step <= 0) return emptyList()
    val out = ArrayList<LocalDate>()
    var k = 0L
    while (k < 1200L) {
        val d = start.plusMonths(k * step)
        if (d.isAfter(horizon)) break
        if (d.isAfter(today)) {
            val ageOn = currentAge + Math.floorDiv(ChronoUnit.MONTHS.between(today, d).toInt(), 12)
            if (activeAt(ageOn)) out.add(d)
        }
        k++
    }
    return out
}

/**
 * 这笔挂池支出在「距今第 yearIdx 个 12 月块」里还剩几期没扣。
 * 块界与 [savingsNetPerMonth] / [netFlowYear] 同一年份口径（从今天所在自然月起算），
 * 保证「逐月求和 == 逐年净额」这条不变量对挂池条目同样成立。
 */
fun CashFlowItem.pendingOccurrences(yearIdx: Int, today: LocalDate, currentAge: Int): Int {
    val blockEnd = today.withDayOfMonth(1).plusMonths((yearIdx + 1) * 12L).minusDays(1)
    return pendingDates(today, currentAge, blockEnd).count { d ->
        monthOffset(d, today) / 12 == yearIdx
    }
}

/** 发生日落在距今第几个自然月（0 = 本月） */
internal fun monthOffset(d: LocalDate, today: LocalDate): Int =
    (d.year - today.year) * 12 + (d.monthValue - today.monthValue)