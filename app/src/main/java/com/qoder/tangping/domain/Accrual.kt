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
 * 参与累加的是**非股票、且（每月新增 > 0 或 有年利率且非不计息）** 的条目（[accruesMonthly]，v4.1.3 扩展），
 * 其余条目（含全部股票）一个数字都不变。单利按日计提、复利有新增按月滚存、不计息只加新增。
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
 * 截至 [today] 累加后的余额（**原币**，未折人民币）。
 *
 * v4.1.3 起单利 + 年利率 > 0 按**日**计提（与 [interestGrowth] 同一口径 rd = r/365）：
 * 利息 = r/365 × (本金×已过天数 + Σ 每月新增×该笔新增已过天数)，基数不含累计利息；
 * 每月新增仍按累加日加入。复利有每月新增的保持按月滚存（需求 #1 口径）；
 * 复利无每月新增的按日口径 (1+r)^(天数/365)；不计息 / 年利率 0 只加每月新增。
 * 天数自锚点日（存入日或创建时间）起算，到期日封顶；没有锚点仍不猜日期（返回本金）。
 */
fun AssetEntry.accruedValueRaw(today: LocalDate): Double {
    if (!accruesMonthly()) return amount
    val anchor = accrualAnchor()?.first ?: return amount
    val due = maturityDate()
    val end = if (due != null && due.isBefore(today)) due else today
    val days = java.time.temporal.ChronoUnit.DAYS.between(anchor, end).toInt()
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
                addDays += (days - java.time.temporal.ChronoUnit.DAYS.between(anchor, d).toInt() + 1).coerceAtLeast(0)
            }
            val base = amount + n * monthlyAdd
            val interest = r / 365.0 * (amount * days + monthlyAdd * addDays)
            base + interest
        }
    }
}
