package com.qoder.tangping.domain

import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.AssetLot
import com.qoder.tangping.data.InterestMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.min

/**
 * v4.1：资产当前值按月累加。
 *
 * 现状（v4.0 及以前）里「当前值」就是本金 / 市值，`monthlyAdd` 只参与预测，所以跨月之后
 * 资产页的数字一动不动。这里把「已经过去的那些累加日」一次性补算到今天：
 *
 * · 累加日：填了存入日 → 存入日次月同日（29/30/31 号遇到短月取当月最后一天）；没填 → 创建次月 1 号；
 * · 累加日当天计入，只算到今天；
 * · 到期日沿用 [maturityDate]（= 存入日 + 期限）：到期日之后不再累加；没填存入日或没填期限（`years = 0`）
 *   就没有到期日，视为无限期一直累加；
 * · 每期滚存按计息方式走，逐期计算、中间不舍入（舍入只落在 `ui/Format.kt`）。
 *
 * 全是纯函数：`today` 由调用方注入，这里不读系统时钟。
 * 参与累加的是**非股票、且（每月新增 > 0 或 有年利率且非不计息）** 的条目（[accruesMonthly]，v4.1.3 扩展），
 * 其余条目（含全部股票）一个数字都不变。单利按日计提、复利有新增按月滚存、不计息只加新增。
 *
 * v4.2：加仓分段计息。有过加仓（[AssetEntry.lots] 非空）的条目改走 [accruedValueWithLots]：
 * 原始本金（amount − Σ 加仓金额）从条目自己的存入日 / 创建日起算，**每笔加仓从自己的起息日起算**，
 * 绝不把后存入的钱按最初本金的存入日倒算收益。复利在加仓时点把「本金 + 过往收益」一起作为新基数
 * 继续滚（10000 赚了 10 块时加仓 10000 → 从 20010 起复利）；单利各笔按各自的持有天数计提、利息不滚入基数。
 * 没有加仓的条目一个数字都不变，仍走 v4.1.4 的原式。
 */

/** 这笔条目参不参与自动累加：股票维持「股数 × 现价」；
 *  v4.1.3 起「有年利率且非不计息」的条目即使没有每月新增也参与（银行储蓄按日计提利息），
 *  其余（股票 / 无新增且无利息）一个数字都不变。 */
fun AssetEntry.accruesMonthly(): Boolean =
    !gainsByMarketValue() && (monthlyAdd > 0.0 || (annualRate > 0.0 && interestMode != InterestMode.NONE))

/**
 * 累加日锚点：填了存入日就用存入日（锚在「几号」上），否则用创建时间（锚在「1 号」上）。
 * 两个都没有 → null：**不猜日期**，这笔条目就是 0 期，当前值仍是本金。
 */
private fun AssetEntry.accrualAnchor(): Pair<LocalDate, Int>? {
    startDateOrNull()?.let { return it to it.dayOfMonth }
    parseStartDate(createdAt)?.let { return it to 1 }
    return null
}

/** 第 [k] 个累加日（k 从 1 起，1 = 第一个累加日）；没有锚点或 k < 1 → null */
fun AssetEntry.accrualDateAt(k: Int): LocalDate? {
    if (k < 1) return null
    val (anchor, day) = accrualAnchor() ?: return null
    val ym = YearMonth.from(anchor).plusMonths(k.toLong())
    // 1 月 31 日存的：2 月没有 31 号就落到 2 月 28 日（闰年 29 日），3 月又回到 31 号
    return ym.atDay(min(day, ym.lengthOfMonth()))
}

/** 截至 [today] 已经发生的累加期数：累加日当天计入，到期日之后停投 */
fun AssetEntry.accrualPeriods(today: LocalDate): Int {
    if (!accruesMonthly()) return 0
    val due = maturityDate()
    var n = 0
    var k = 1
    while (true) {
        val d = accrualDateAt(k) ?: return n
        if (d.isAfter(today)) return n
        if (due != null && d.isAfter(due)) return n
        n++
        k++
    }
}

/**
 * 原始本金（原币，v4.2）= 总本金 − 历次加仓金额。加仓已经并进 [AssetEntry.amount]，
 * 分段计息时最初那笔要从这里拆出来，按条目自己的存入日 / 创建日起算。
 * 用户在编辑里把总本金改得比加仓合计还小时夹到 0，绝不出负本金。
 */
fun AssetEntry.basePrincipalRaw(): Double =
    (amount - lots.sumOf { it.amount }).coerceAtLeast(0.0)

/** 这笔加仓的起息日；日期填坏了 → null（计息时回落到条目锚点，输入层已经拦过非法日期） */
fun AssetLot.dateOrNull(): LocalDate? = parseStartDate(date)

/**
 * 截至 [asOf] 已经进场的各笔钱（日期 → 金额，原币，v4.2）：
 * 原始本金（锚点日）+ 各笔加仓（各自的起息日）+ 已发生的每月新增（各自的累加日）。
 * 只列 [asOf] 当天及之前进场的；日期填坏的加仓回落到锚点日（没有锚点就按 [asOf] 当天，不倒算）。
 */
internal fun AssetEntry.accrualPieces(asOf: LocalDate): List<Pair<LocalDate, Double>> {
    val anchor = accrualAnchor()?.first
    val pieces = ArrayList<Pair<LocalDate, Double>>()
    val p0 = basePrincipalRaw()
    if (p0 > 0.0 && anchor != null && !anchor.isAfter(asOf)) pieces.add(anchor to p0)
    lots.forEach { lot ->
        if (lot.amount <= 0.0) return@forEach
        val d = lot.dateOrNull() ?: anchor ?: asOf
        if (!d.isAfter(asOf)) pieces.add(d to lot.amount)
    }
    for (k in 1..accrualPeriods(asOf)) {
        accrualDateAt(k)?.let { pieces.add(it to monthlyAdd) }
    }
    return pieces
}

/**
 * 截至 [today] 累加后的余额（**原币**，未折人民币）。
 *
 * v4.1.3 起单利 + 年利率 > 0 按**日**计提（与 [interestGrowth] 同一口径 rd = r/365）：
 * 利息 = r/365 × (本金×已过天数 + Σ 每月新增×该笔新增已过天数)，基数不含累计利息；
 * 每月新增仍按累加日加入。复利有每月新增的保持按月滚存（需求 #1 口径）；
 * 复利无每月新增的按日口径 (1+r)^(天数/365)；不计息 / 年利率 0 只加每月新增。
 * 天数自锚点日（存入日或创建时间）起算，到期日封顶；没有锚点仍不猜日期（返回本金）。
 *
 * v4.2：有过加仓的条目走 [accruedValueWithLots]（每笔从自己的起息日起算）；
 * 没有加仓的条目仍走下面这段 v4.1.4 原式，一个数字都不变。
 */
fun AssetEntry.accruedValueRaw(today: LocalDate): Double {
    if (!accruesMonthly()) return amount
    if (lots.isNotEmpty()) return accruedValueWithLots(today)
    val anchor = accrualAnchor()?.first ?: return amount
    val due = maturityDate()
    val end = if (due != null && due.isBefore(today)) due else today
    val days = ChronoUnit.DAYS.between(anchor, end).toInt()
    if (days <= 0) return amount
    val n = accrualPeriods(end)
    val r = annualRate / 100.0
    return when {
        interestMode == InterestMode.NONE || r <= 0.0 -> amount + n * monthlyAdd
        interestMode == InterestMode.COMPOUND && monthlyAdd > 0.0 -> {
            val rm = r / 12.0
            var v = amount
            repeat(n) { v = v * (1.0 + rm) + monthlyAdd }
            v
        }
        interestMode == InterestMode.COMPOUND -> amount * Math.pow(1.0 + r, days / 365.0)
        else -> {
            // 单利按日：每笔新增自其累加日起计提
            var addDays = 0L
            for (k in 1..n) {
                val d = accrualDateAt(k) ?: break
                // 累加日当天计入：该笔新增自累加日（含）起计息
                addDays += (days - ChronoUnit.DAYS.between(anchor, d).toInt() + 1).coerceAtLeast(0)
            }
            val base = amount + n * monthlyAdd
            val interest = r / 365.0 * (amount * days + monthlyAdd * addDays)
            base + interest
        }
    }
}

/**
 * 有加仓时的分段滚存（v4.2，原币）：把「原始本金 + 各笔加仓 + 各期每月新增」按进场日排成一条时间轴，
 * 逐段滚到 [asOf]（到期日封顶）：
 *
 * · **复利**：每段按 (1+r)^(段天数/365) 滚，加仓进场时**过往利息已经滚在余额里**，
 *   新基数 = 旧余额 + 加仓金额，从加仓日起继续复利 —— 这正是「10010 + 10000 = 20010 再复利」；
 * · **单利**：本金基数逐笔累加，利息 = Σ 基数 × r × 段天数/365，利息不滚入基数；
 * · **不计息 / 年利率 0**：只把各笔金额加起来。
 *
 * 口径约定：每笔钱从进场日的**次日**开始计息（进场当天 0 天利息），与「加仓当天还没产生收益」的
 * 直觉一致；段天数用真实日历天数。到期日之后进场的钱只计本金、不再计息。
 * [asOf] 可以是过去的日期（区间收益用它算「期初值」），那时还没进场的笔一分都不计。
 */
internal fun AssetEntry.accruedValueWithLots(asOf: LocalDate): Double {
    val due = maturityDate()
    val end = if (due != null && due.isBefore(asOf)) due else asOf
    val r = annualRate / 100.0
    val pieces = accrualPieces(asOf).sortedBy { it.first }
    // 没有锚点的原始本金：不猜日期 → 不计息，但本金一分不能少（始终全额计入）
    val undated = if (accrualAnchor() == null) basePrincipalRaw() else 0.0
    if (r <= 0.0 || interestMode == InterestMode.NONE) return pieces.sumOf { it.second } + undated
    var base = 0.0
    var interest = 0.0
    var cursor: LocalDate? = null
    fun grow(until: LocalDate) {
        val c = cursor ?: return
        val segEnd = if (until.isBefore(end)) until else end
        val days = ChronoUnit.DAYS.between(c, segEnd).toInt()
        if (days <= 0) return
        if (interestMode == InterestMode.COMPOUND) base *= Math.pow(1.0 + r, days / 365.0)
        else interest += base * r * days / 365.0
    }
    for ((d, amt) in pieces) {
        grow(d)
        base += amt
        if (cursor == null || d.isAfter(cursor)) cursor = d
    }
    grow(end)
    return base + interest + undated
}

/**
 * 当前余额里属于「利息 / 收益」的那部分（原币，v4.2）= 累加后余额 − 总本金 − 已发生的每月新增。
 * 不计息 / 没锚点 / 还没起息 → 0。界面「本金 + 收益」的拆解与「自存入已计提」都用它，
 * 保证和主值同一条链，不会出现「主值含息、拆解对不上」的两张皮。
 */
fun AssetEntry.interestPortionRaw(today: LocalDate): Double {
    if (!accruesMonthly()) return 0.0
    val adds = accrualPeriods(today) * monthlyAdd
    return (accruedValueRaw(today) - amount - adds).coerceAtLeast(0.0)
}