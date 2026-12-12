package com.qoder.tangping.domain

import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.InterestMode
import java.time.LocalDate
import java.time.YearMonth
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
 * 参与累加的只有**非股票、且每月新增 > 0** 的条目（[accruesMonthly]），
 * 其余条目（含全部股票）一个数字都不变 —— 旧数据、旧测试因此不受影响。
 */

/** 这笔条目参不参与按月累加：股票维持「股数 × 现价」，每月新增 ≤ 0 的没有可累加的钱 */
fun AssetEntry.accruesMonthly(): Boolean = !gainsByMarketValue() && monthlyAdd > 0.0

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
 * 截至 [today] 累加后的余额（**原币**，未折人民币）。
 *
 * 记 `P0 = amount`（初始本金）、`A = monthlyAdd`、`r = 年利率 ÷ 100 ÷ 12`、`n = accrualPeriods(today)`：
 * · 复利：`V_n = V_{n-1} × (1 + r) + A`，`V_0 = P0`；
 * · 单利：计息基数 `B_n = P0 + n × A`（**不含累计利息**，利息不滚进下期基数），每期利息 `B_{k-1} × r`；
 * · 不计息或年利率 0：只加每月新增，`P0 + n × A`。
 *
 * 0 期时直接返回本金本身（不做任何运算），所以没参与累加的旧数据与 v4.0 逐位相同。
 */
fun AssetEntry.accruedValueRaw(today: LocalDate): Double {
    val n = accrualPeriods(today)
    if (n <= 0) return amount
    val r = annualRate / 100.0 / 12.0
    return when {
        interestMode == InterestMode.NONE || r <= 0.0 -> amount + n * monthlyAdd
        interestMode == InterestMode.COMPOUND -> {
            var v = amount
            repeat(n) { v = v * (1.0 + r) + monthlyAdd }
            v
        }
        else -> {
            var base = amount
            var interest = 0.0
            repeat(n) {
                interest += base * r
                base += monthlyAdd
            }
            base + interest
        }
    }
}
