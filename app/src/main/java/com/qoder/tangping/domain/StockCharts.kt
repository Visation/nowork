package com.qoder.tangping.domain

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 股票汇总那张图的数据层里**与时间无关**的那两半：
 * 组合市值回溯曲线（当前股数 × 历史收盘价，对齐日期后相加）与它共用的**数值轴**工具。
 *
 * v3.9 把「每个市场一个槽位、槽内两条短横线 + 一根盈亏柱」那张图删掉了（用户要的是以时间为横轴的
 * 一张图），所以这一层里只剩曲线与轴；逐日盈亏、含 0 的合并轴、柱子像素矩形、十字光标映射
 * 全在 `StockTimeline.kt`，那张图才是主图。
 *
 * 这一层只算数，一行 Compose 都不 import，`today` 由调用方注入 —— 理由和 `Trend.kt` 一样：
 * 沙箱没有模拟器也没有 /dev/kvm，画出来的柱子在真机上没人眼看过，所以「轴该切几格、极小的那根
 * 会不会被画成零高、日期对不齐时到底加了几笔」这类会让读数出错的事必须在 JVM 单测里钉死。
 *
 * 两条不能破的规矩：
 * 1. **数字全部来自既有口径**：曲线基线就是参与那几笔持仓各自的买入成本折人民币之和，
 *    和 `stockMarketGroups(...).cny.costCny` / [stockSummary] 同一个式子（见
 *    `StockChartsTest.curveBaselineAndLastPointMatchTheExistingSummaries`），一个数都没另算；
 * 2. **没有数据就不画**：回溯曲线只收「有历史 K 线、股数 > 0、填了买入成本、汇率可用」的标的，
 *    进不来的连原因一起列在 [ComboCurve.skipped] 里交给界面说；某标的在那天还没有任何收盘价时，
 *    整条曲线的**起点后移**到所有标的都已有价的那一天（[ComboCurve.alignedFrom]），之前那几天不画，
 *    绝不补零、绝不前向填出一个还没上市的价。
 */

// ===== 数值轴（时间轴那张图、市场小卡的对比条与回溯曲线共用） =====

/**
 * 一张图的值轴：上下界夹到刻度上，[ticks] 自上而下，和界面那一列刻度文字同序。
 * 含不含 0 由 [valueAxis] 的 includeZero 决定：从 0 长起来的图（市场小卡的对比条、v3.9 那张
 * 时间轴主图的盈亏柱）必须含 0，贴着数据看的钱轴（回溯曲线单独看波动时）必须不含。
 */
data class ValueAxis(
    val lo: Double,
    val hi: Double,
    val ticks: List<Double>,
    /** 0 这条线在轴上自上而下的比例：1.0 = 贴画布底部（全正数），0.0 = 贴顶部（全负数） */
    val zeroRatio: Double
) {
    val span get() = hi - lo
}

/**
 * 把原始跨度收成 1 / 2 / 2.5 / 5 / 10 × 10^n 的一格：轴上出现「3.714万」这种刻度用户就不会去读，
 * 宁可给 5 万、柱子短一点。raw <= 0 或非有限（全零、空序列、脏数据）时给 1.0 兜底，不返回 NaN。
 */
fun niceStep(raw: Double): Double {
    if (!raw.isFinite() || raw <= 0.0) return 1.0
    val base = Math.pow(10.0, floor(Math.log10(raw)))
    val f = raw / base                                  // 1.0 <= f < 10.0
    val n = when {
        f <= 1.0 -> 1.0
        f <= 2.0 -> 2.0
        f <= 2.5 -> 2.5
        f <= 5.0 -> 5.0
        else -> 10.0
    }
    return n * base
}

/**
 * 值轴。空序列 / 全是 0 / 全是非有限数都退化成 0~1 的单位轴（画得出网格，也不会除零）；
 * 格数超过 [segments] 两倍时把步长翻倍再算，窄屏上刻度文字才不会挤成一叠。
 *
 * [includeZero] = true 是「从 0 长起来的图」要的：市场小卡那根 CompareBarLine，以及 v3.9 那张
 * 时间轴主图（[timelineBarPx] 的柱子从 0 起量、负的往下长，轴不含 0 就没有基线，见 [timelineAxis]）。
 * **回溯曲线的钱轴必须传 false**（见 [curveAxis]）：组合市值常年在 190 万 ~ 210 万之间晃，
 * 硬把 0 塞进轴里，整条线会被压成贴着顶端的一条直线，涨跌根本看不出来 ——
 * 那不是「诚实」，是把读数毁了。不含 0 时上下各留 8% 余量，线和成本基线都不会贴在画布边上。
 */
fun valueAxis(values: List<Double>, segments: Int = 4, includeZero: Boolean = true): ValueAxis {
    val fs = values.filter { it.isFinite() }
    val seg = max(1, segments)
    if (fs.isEmpty()) return ValueAxis(0.0, 1.0, listOf(1.0, 0.0), 1.0)
    var lo = if (includeZero) min(0.0, fs.minOrNull()!!) else fs.minOrNull()!!
    var hi = if (includeZero) max(0.0, fs.maxOrNull()!!) else fs.maxOrNull()!!
    if (!includeZero) {
        // +1.0：值本身接近 0（或全相等）时，百分比余量会算出 0 余量、轴退化，柱子与横线贴边看不见
        val pad = max((hi - lo) * 0.08, (max(abs(hi), abs(lo)) + 1.0) * 0.02)
        lo -= pad
        hi += pad
    }
    var step = niceStep((if (includeZero) max(hi, 0.0) - min(lo, 0.0) else hi - lo) / seg)
    if (hi - lo <= 0.0) step = niceStep(1.0 / seg)      // 全零：给一根单位轴
    while ((hi - lo) / step > seg * 2.0) step *= 2.0
    if (!includeZero && hi > lo) {
        // 不含 0 时「整齐刻度」很容易把轴撑到实际波动的两倍（190万~210万被撑成 180万~220万），
        // 那就把步长往细里收一档，只要格数还不挤，就让曲线占满画布
        while (step / 2.0 > 0.0 && ceil(hi / (step / 2.0)) - floor(lo / (step / 2.0)) <= seg * 2.0) step /= 2.0
    }
    var aLo = floor(lo / step) * step
    var aHi = ceil(hi / step) * step
    if (!aLo.isFinite() || !aHi.isFinite() || aHi <= aLo) {
        aLo = min(0.0, lo)
        aHi = aLo + step
    }
    val span = aHi - aLo
    val n = (span / step).roundToInt().coerceIn(1, seg * 4)
    val ticks = ArrayList<Double>(n + 1)
    for (g in 0..n) ticks.add(aHi - span * g / n)
    ticks[n] = aLo                       // 末格必须正好是下界，别让浮点误差写出 0.99999
    return ValueAxis(aLo, aHi, ticks, if (span > 0.0) (aHi / span).coerceIn(0.0, 1.0) else 1.0)
}

/** 值 → 画布自上而下的比例（横线的位置、柱子的两端、曲线取点都走这里） */
fun axisRatio(v: Double, axis: ValueAxis): Double {
    if (!v.isFinite() || axis.span <= 0.0 || !axis.span.isFinite()) return 1.0
    return ((axis.hi - v) / axis.span).coerceIn(0.0, 1.0)
}

/** 盈亏该穿哪个颜色角色。**判据只有 [isRising] 一条**：0 算红，和卡片、走势页完全同规则 */
enum class PnlRole { NONE, UP, DOWN }

fun pnlRole(value: Double?, has: Boolean): PnlRole = when {
    !has || value == null || !value.isFinite() -> PnlRole.NONE
    isRising(value) -> PnlRole.UP
    else -> PnlRole.DOWN
}

// ===== 组合市值回溯曲线 =====

/**
 * 参与回溯的一个标的。[bars] 来自 `Quotes.fetchCandles`（升序日 K），
 * [shares] / [costCny] / [fx] 取自这条持仓自己与当前配置的汇率。
 *
 * 曲线是**按现在的持仓**往回算的：期间加过仓、减过仓都不会体现在线上（[ComboCurve] 之外，
 * 这句话必须由界面原样写给用户），汇率也一律用现在配置里那一个。
 */
data class CurveItem(
    val label: String,
    val bars: List<Candle>,
    val shares: Double,
    val costCny: Double,
    val fx: Double
)

/**
 * 回溯曲线结果：[dates] 与 [values] 一一对应（values = 那天所有参与标的的市值合计，折人民币），
 * [baseline] = 这些标的的买入成本合计（水平基线，恒等于同一批标的的 `stockSummary.costCny`）。
 *
 * [carriedDays] 数的是「某天某标的自己没开盘、沿用上一根收盘价」的那些 (天 × 标的) 对数 ——
 * 不同市场休市日不同，不写出这个数，用户就会以为线上每个点都是当天的真实收盘。
 */
data class ComboCurve(
    val dates: List<String>,
    val values: List<Double>,
    val baseline: Double,
    val usedCount: Int,
    val skipped: List<Pair<String, String>>,
    val carriedDays: Int,
    /** 曲线真正开始的那天：所有参与标的这一天都已经有自己的收盘价了 */
    val alignedFrom: String,
    /** 因为起点后移而被切掉的日期数（各市场交易日不一致造成的） */
    val droppedDays: Int
) {
    val lastDate get() = dates.lastOrNull() ?: ""
    val lastValue get() = values.lastOrNull() ?: 0.0

    /** 曲线末点相对成本基线的差（正 = 这批持仓现在比买入成本值钱） */
    val gainAtEnd get() = lastValue - baseline
    val pctAtEnd get() = if (baseline > 0.0 && lastValue.isFinite()) gainAtEnd / baseline * 100.0 else null
    /** 只有一天时连不出线，界面要换个说法，而不是硬画一条零长的线冒充走势图 */
    val drawable get() = dates.size >= 2
}

/**
 * 组合市值回溯曲线。
 *
 * **日期对齐 = 并集日期轴 + 按日期前向填充**，而不是「各市场交易日的交集」：交集会把 A股 + 美股
 * 的组合切成只剩两边都开盘的那几天（美国假日、国庆长假各自都能切一刀），曲线会因为节假日出现
 * 不该有的跳空；并集配前向填充保留连续日期，代价（哪些点是沿用上一根收盘得来的）用 [carriedDays]
 * 原样交给界面说出来。
 *
 * 前向填充只在「这个标的已经有第一根 K 线」之后发生：上市 / 建仓窗口之前的那些天不补价，
 * 而是把整条曲线的起点后移到最晚上市那根首 K 线（[ComboCurve.alignedFrom]），之前的日期整段不画。
 *
 * 单位折人民币（与分市场那张图、类目总账同一个单位）。纯函数，`today` 注入。
 */
fun comboMarketCurve(items: List<CurveItem>, today: LocalDate, months: Int): ComboCurve? {
    if (items.isEmpty()) return null
    val cutoff = if (months > 0) today.minusMonths(months.toLong()).toString() else ""
    val skipped = ArrayList<Pair<String, String>>()
    val series = ArrayList<Pair<CurveItem, List<Candle>>>()
    items.forEach { item ->
        val bars = item.bars
            .filter { it.close.isFinite() && it.close > 0.0 && (cutoff.isEmpty() || it.date >= cutoff) }
            .sortedBy { it.date }
        when {
            // 判据顺序就是话术顺序：先问算不算得出市值（股数、汇率），再问有没有数据，最后才问有没有成本做基线
            item.shares <= 0.0 || !item.shares.isFinite() -> skipped.add(item.label to "没填股数")
            item.fx <= 0.0 || !item.fx.isFinite() -> skipped.add(item.label to "这个币种的汇率填成了 0")
            bars.isEmpty() -> skipped.add(item.label to "这段时间没有可用的日 K 线")
            item.costCny <= 0.0 || !item.costCny.isFinite() -> skipped.add(item.label to "没填买入成本，没有基线可比")
            else -> series.add(item to bars)
        }
    }
    if (series.isEmpty()) return null

    // 起点后移到「最晚才有数据」那只标的的第一根 K 线，于是线上每个点都含全部参与标的，没有半截账
    val start = series.maxOf { it.second.first().date }
    val allDates = series.flatMap { s -> s.second.map { it.date } }.distinct().sorted()
    val axis = allDates.filter { it >= start }
    val ptr = MutableList(series.size) { 0 }
    val dates = ArrayList<String>(axis.size)
    val values = ArrayList<Double>(axis.size)
    var carried = 0
    axis.forEach { d ->
        var sum = 0.0
        series.forEachIndexed { i, (item, bars) ->
            // 日期轴升序，指针只会往前走：这根就是 <= d 的最后一根（起点保证它存在）
            var p = ptr[i]
            while (p + 1 < bars.size && bars[p + 1].date <= d) p++
            ptr[i] = p
            if (bars[p].date != d) carried++
            sum += bars[p].close * item.shares * item.fx
        }
        dates.add(d)
        values.add(sum)
    }
    return ComboCurve(
        dates = dates,
        values = values,
        baseline = series.sumOf { it.first.costCny },
        usedCount = series.size,
        skipped = skipped,
        carriedDays = carried,
        alignedFrom = start,
        droppedDays = allDates.size - axis.size
    )
}

/**
 * 曲线的值轴：把成本基线一起放进去，水平线和曲线才会在同一张画布上。
 * **不强行含 0**（见 [valueAxis] 的 includeZero）：市值曲线要看的是波动，不是「离零有多远」。
 */
fun curveAxis(curve: ComboCurve, extra: List<Double> = emptyList()): ValueAxis =
    valueAxis(curve.values + curve.baseline + extra, includeZero = false)

/** 曲线末点相对成本基线的颜色角色（红涨绿跌同一条判据；基线不可信时是 NONE，不涂色） */
fun curveRole(curve: ComboCurve): PnlRole =
    pnlRole(curve.gainAtEnd, curve.baseline > 0.0 && curve.values.isNotEmpty())
