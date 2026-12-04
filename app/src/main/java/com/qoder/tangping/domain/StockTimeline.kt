package com.qoder.tangping.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 股票汇总那张**时间轴图**的数据层（v3.9，按用户手绘图重画）。
 *
 * 手绘里只有三样东西，这张图也就只画三样，全部摆在同一个「横轴 = 交易日、纵轴 = 金额（折人民币）」
 * 的画布上：
 * 1. **成本线** = [ComboCurve.baseline] 那条**水平直线**，贯穿整幅图（买入成本不随时间变）；
 * 2. **每日市值线** = [ComboCurve.values] 逐日连出的**折线**（直线段，不做平滑，见 `StockCharts.kt` 的理由）；
 * 3. **每日盈亏柱** = 每天一根，值 = `values[i] - baseline`，从 **0 基线**起量，正的上、负的下。
 *
 * v3.8 那张「每个市场一个槽位、槽内两条短横线 + 一根盈亏柱」不是这个意思 —— 它把时间轴整个丢掉了，
 * 所以这一版换成以时间为横轴的一张图，并把取数卡片合并成一块（`StockPnlChart` 已删除）。
 *
 * **金额轴必须含 0**（[timelineAxis] 的 `includeZero = true`）：柱子要从 0 长起来，负的还要往下长。
 * 代价说清楚：市值是百万级、盈亏只有几万时，柱子会很矮、成本线会挤到画布上缘 —— 这正是手绘那种
 * 「成本线与市值线在上方、盈亏柱在 0 附近」的样子，**不给柱子偷偷放大比例**（[timelineBarGeom] 量的
 * 就是同一根轴上的真实比例）。要看放大的波动，图上按住拖动有十字光标读数（[timelineIndexForX]）。
 *
 * 和 `StockCharts.kt` 一样的规矩：这一层只算数，不 import Compose、不读时钟（`today` 由
 * [comboMarketCurve] 那一侧注入），数字全部来自既有口径（曲线就是 `comboMarketCurve` 的结果，
 * 这里只是把它逐日的盈亏、共用轴、柱子矩形、时间刻度、像素↔第几天的映射算成可测的纯函数）。
 */

/**
 * 图上某一天的三要素：市值、那条恒定的成本线、以及两者之差（浮动盈亏）。
 *
 * ⚠ [pnl] 是**浮动盈亏**（当日市值 − 买入成本合计），**不是**「这一天相对上一天的涨跌」。
 * 界面上必须把这句话写在图例里，否则用户会把它读成日涨跌幅。
 */
data class TimelineDay(
    val index: Int,
    val date: String,
    /** 当日组合市值（当前持仓 × 那天收盘，折人民币） */
    val value: Double,
    /** 成本线（参与这条线的那些标的的买入成本合计，折人民币，每天都是同一个数） */
    val cost: Double
) {
    /** 当日盈亏 = 市值 − 成本 */
    val pnl get() = value - cost

    /** 百分比要有可信的分母：成本填成 0 / 脏数时不给百分比，也绝不拿 0 除出一个 Infinity */
    val hasPnl get() = value.isFinite() && pnl.isFinite() && cost > 0.0

    val pnlPct: Double? get() = if (hasPnl) pnl / cost * 100.0 else null

    /** 平盘（市值一分不差等于成本）：柱子不画，别拿一根 0 高或垫高的假柱冒充盈亏 */
    val flat get() = hasPnl && pnl == 0.0
}

/** 逐日展开成 [TimelineDay]：`dates` 与 `values` 一一对应，成本线是同一个数 */
fun timelineDays(curve: ComboCurve): List<TimelineDay> =
    curve.dates.indices.map { TimelineDay(it, curve.dates[it], curve.values[it], curve.baseline) }

/** 第 [i] 天的三要素（越界返回 null，界面上就是「还没有数据」而不是读到一个 0） */
fun timelineDayAt(curve: ComboCurve, i: Int): TimelineDay? =
    if (i < 0 || i >= curve.dates.size || i >= curve.values.size) null
    else TimelineDay(i, curve.dates[i], curve.values[i], curve.baseline)

/** 逐日盈亏序列 = 市值 − 成本（[timelineAxis] 与柱子共用这一个序列，绝不两处各算一遍） */
fun timelinePnlSeries(curve: ComboCurve): List<Double> =
    curve.values.map { it - curve.baseline }

/**
 * 这张图专用的值轴要装下的全部数：市值线上的每个点、那条成本线、以及每根柱子的**自由端**（盈亏）。
 *
 * 柱子从 0 起量，0 由 [valueAxis] 的 `includeZero` 保证在轴里；亏得比本金还多时 [timelinePnlSeries]
 * 会给出比 0 更低的数，轴跟着往下扩，那一根才真能往下长。非有限值由 [valueAxis] 自己滤掉。
 */
fun timelineValues(curve: ComboCurve): List<Double> =
    curve.values + curve.baseline + timelinePnlSeries(curve)

/**
 * 这张图的值轴：**含 0**（和 v3.8 那张分槽图相反 —— 那张不硬含 0 是为了把两条横线拉开，
 * 但代价是柱子没有地方往下长，也丢掉了时间轴）。
 *
 * 含 0 之后同一根轴同时装下成本线、市值线与正负柱端点：三样东西按同一个比例尺摆在一张图上，
 * 「赚的那一截相对本金有多短」这件事就是它本来的样子，不做视觉欺骗。
 */
fun timelineAxis(curve: ComboCurve, segments: Int = 4): ValueAxis =
    valueAxis(timelineValues(curve), segments, includeZero = true)

/**
 * 一根盈亏柱在同一根轴上的画布几何（比例自上而下 0..1）。
 *
 * [heightRatio] 是**真实比例** `|pnl| / axis.span`，不垫最小可见高度：垫高就是谎报盈亏量级。
 * 真不足一像素时由界面用一条最细描边兜住「这里有一根柱」，数值照样写实际数。
 * [visible] = false 只有一种情况：盈亏恰好为 0（平盘）或数不可信 —— 那种日子**不画柱子**，
 * 而不是画一根从 0 到 0 的假柱占位。
 */
fun timelineBarGeom(pnl: Double, axis: ValueAxis): TimelineBarGeom {
    val z = axisRatio(0.0, axis)
    if (!pnl.isFinite() || axis.span <= 0.0 || !axis.span.isFinite()) return TimelineBarGeom(z, 0.0, true, false)
    val v = axisRatio(pnl, axis)
    return TimelineBarGeom(
        topRatio = min(z, v),
        heightRatio = abs(z - v),
        upward = pnl >= 0.0,
        visible = pnl != 0.0
    )
}

/**
 * 柱子矩形：[topRatio] / [heightRatio] 和 [axisRatio] 同一个轴定义（自上而下 0..1），
 * 单独一个类、而不是复用旧 `BarGeom`，是为了让「这一天到底画不画柱子」这件事在类型上就存在 ——
 * 旧的 `BarGeom` 属于 v3.8 那张分槽图（以成本线为起点），随那张图一起删掉了。
 */
data class TimelineBarGeom(
    val topRatio: Double,
    val heightRatio: Double,
    val upward: Boolean,
    val visible: Boolean
)

/**
 * 一根柱子在画布上的像素矩形（[left] / [right] 是画布左右边界，[top] / [bottom] 是绘图区上下边界）。
 *
 * 三条边界一起在这里算完，界面只管 `drawRect`：
 * 1. 宽 = [timelineBarWidthPx]，一定 `< 槽位宽`，所以 250 个交易日也不会和邻居重叠；
 * 2. 中心 = [slotCenterX]，左右各留一半，首根末根都不越出画布；
 * 3. 高 = `|盈亏| / 轴跨度 × 绘图区高`，从 0 基线那条像素线往上看/往下看，**永不为负**。
 */
data class TimelineBarPx(
    val left: Float,
    val width: Float,
    val top: Float,
    val height: Float,
    /** 0 基线（时间轴）在那一天的像素 y，柱子的出发点 */
    val zeroY: Float,
    /** false = 平盘 / 脏数，界面这一根跳过不画 */
    val visible: Boolean
)

fun timelineBarPx(
    i: Int,
    n: Int,
    left: Float,
    right: Float,
    pnl: Double,
    axis: ValueAxis,
    top: Float,
    bottom: Float
): TimelineBarPx {
    val plot = max(0f, right - left)
    val h = max(0f, bottom - top)
    val slot = if (n > 0) plot / n else 0f
    val cx = slotCenterX(i, left, right, n)
    val w = timelineBarWidthPx(slot, plot, n)
    val zy = top + h * axisRatio(0.0, axis).toFloat()
    val yv = top + h * axisRatio(pnl, axis).toFloat()
    val t = min(zy, yv)
    return TimelineBarPx(
        left = (cx - w / 2f).coerceIn(left, max(left, right - w)),
        width = w,
        top = t,
        height = abs(zy - yv),
        zeroY = zy,
        visible = timelineBarGeom(pnl, axis).visible && w > 0f && h > 0f && pnl.isFinite()
    )
}

/**
 * 柱宽：槽位的 62%（留 38% 的缝，挨着的日子才分得开）。
 *
 * 只有 1 ~ 3 天时不能把整幅画布糊成一根胖柱，退到画布宽的 12% 封顶；
 * 返回值再夹进 `[0, plot]`，所以任何 `n` 都不越界、不重叠。
 */
fun timelineBarWidthPx(slotPx: Float, plotPx: Float, n: Int): Float {
    if (n <= 0 || slotPx <= 0f || plotPx <= 0f) return 0f
    val w = slotPx * 0.62f
    val cap = if (n <= 3) plotPx * 0.12f else plotPx
    return min(w, cap).coerceIn(0f, plotPx)
}

/**
 * 手指按在 x 像素上是第几天（[slotCenterX] 的逆映射，和走势页十字光标同一个判据）。
 * 越界夹到首 / 末天：拖出边界时用户仍然想看那一天的数，不给 -1 让界面崩成一个空格。
 */
fun timelineIndexForX(x: Float, left: Float, right: Float, n: Int): Int = indexForX(x, left, right, n)

/**
 * 光标的初值 = **画布上的最后一天**（被 [TIMELINE_MAX_DAYS] 切过头之后仍然是曲线的末点）。
 * 松手之后的稳定行为是「停在最后按住的那一天」，不自动跳回末点，所以只有换曲线（换周期 / 换持仓）
 * 时界面会重新取这个初值 —— 见 `AssetsScreen.kt` 里 `remember(plot)` 那一行。
 */
fun timelineDefaultIndex(plot: TimelinePlot): Int = max(0, plot.n - 1)

/**
 * 底部时间刻度该标哪几个日子：均匀取最多 [max] 个下标（首 / 中 / 末），**按下标去重**，
 * 只有 1、2 天时不会把同一个日期印三遍，全部下标都在 `0 until n` 内（界面按位置排，越界就裁）。
 * 标签用 [timelineDateLabel]（`yy-MM-dd`）而不是 [shortDate]：这张图默认看的就是跨年的区间。
 */
fun timelineAxisLabels(dates: List<String>, max: Int = 3): List<Pair<Int, String>> {
    val n = dates.size
    if (n == 0 || max <= 0) return emptyList()
    val take = min(max, n)
    val idx = (0 until take).map { g ->
        if (take == 1) 0 else (g.toDouble() * (n - 1) / (take - 1)).roundToInt()
    }.distinct().sorted()
    return idx.map { it to timelineDateLabel(dates[it]) }
}

/** `2026-11-20` → `26-11-20`；不是 ISO 格式就原样给，宁可长一点也不编一个假的日期出来 */
fun timelineDateLabel(date: String): String = if (date.length == 10) date.substring(2) else date

/**
 * 这条成本线和上面那份类目总账「原始总本金」差多少钱（折人民币）= `类目成本 − baseline`。
 *
 * 曲线只收「有 K 线、填了股数、填了买入成本、汇率不为 0」的标的，所以 baseline 通常**小于**类目
 * `costCny`，差额就是被排除掉的那几笔的本金。这个数必须由纯函数算出来给界面写进话里 ——
 * 否则用户会以为图算错了（0 表示这两笔钱一分不差，界面换个说法）。
 */
fun timelineCostGap(categoryCostCny: Double, curve: ComboCurve?): Double {
    if (curve == null) return 0.0
    if (!categoryCostCny.isFinite() || !curve.baseline.isFinite()) return 0.0
    return categoryCostCny - curve.baseline
}

/** 进不了这条线的持仓笔数（界面上「差在哪」那句要带上它，和 [timelineCostGap] 一起说） */
fun timelineExcludedCount(shownCount: Int, curve: ComboCurve?): Int =
    if (curve == null) shownCount else max(0, shownCount - curve.usedCount)

/**
 * 末点相对成本线：颜色角色（红涨绿跌只认 [isRising] 这一条判据，0 算红，和卡片、走势页同规则）。
 * 成本线不可信（填成 0 / 脏数）时是 [PnlRole.NONE]，界面就不涂色。
 */
fun timelineRole(day: TimelineDay?): PnlRole =
    pnlRole(day?.pnl, day != null && day.hasPnl)

/** 某一天的柱子该穿哪个色：和 [timelineRole] 同一个判据，**不另立一套红绿规则** */
fun timelineBarRole(day: TimelineDay?): PnlRole = timelineRole(day)

/**
 * 逐日盈亏的**对账不变式**用的和（界面下面的说明要能写出「这些柱子加起来 == 末点较成本」这件事）：
 * 柱子量的都是 `values[i] - baseline`，所以它们的和 = 市值之和 − n × 成本。
 * 只在曲线非空时给数，空曲线不参与任何除法。
 */
fun timelinePnlSum(curve: ComboCurve): Double = curve.values.sumOf { it - curve.baseline }

/** [timelinePnlSum] 的日均值（说明文字用）；没有一天时给 0.0，不除零 */
fun timelinePnlMean(curve: ComboCurve): Double =
    if (curve.values.isEmpty()) 0.0 else timelinePnlSum(curve) / curve.values.size

/**
 * 这张图最多画多少个交易日：360dp 窄屏上 250 根柱子每根只剩 ~1.3dp，读不出东西，
 * 于是超出就**从左边切掉**（保留最近的那些日子），并把切掉的天数交给界面说出来。
 * 纯函数，不改变 [comboMarketCurve] 的既有口径 —— 它管「有哪些日子」，这里只管「这张图画哪些」。
 */
const val TIMELINE_MAX_DAYS = 250

/**
 * 画布实际要用的那一段（最近 [TIMELINE_MAX_DAYS] 天）。返回的下标是**原曲线里的下标**，
 * 十字光标读数、日期刻度都拿它去 `timelineDayAt(curve, 原下标)` 取值，界面无需二次换算。
 *
 * 天数没超限时返回 `0 until n`，一个日子都不少。
 */
fun timelineVisibleRange(n: Int, maxDays: Int = TIMELINE_MAX_DAYS): IntRange {
    if (n <= 0) return 0 until 0
    if (maxDays <= 0 || n <= maxDays) return 0 until n
    return (n - maxDays) until n
}

/** 因为 [TIMELINE_MAX_DAYS] 而没画进图里的日子数（界面要写出来，别让线看起来「从哪天开始就有」） */
fun timelineTrimmedDays(n: Int, maxDays: Int = TIMELINE_MAX_DAYS): Int =
    if (n <= 0 || maxDays <= 0 || n <= maxDays) 0 else n - maxDays

/**
 * 一张图要用的全部画布无关数据：区间、逐日三要素、轴、0 基线的画布比例。
 *
 * 打包成一个类是为了让 Compose 层能 `remember(curve)` 一次算完 —— 绘制回调只读已经算好的数，
 * 不在每一帧重新过滤、重新排序（这是「绘制回调不每帧新建对象」那条自查项的落点）。
 * 同输入必同输出：这里面没有任何时钟、随机数、磁盘或网络。
 */
data class TimelinePlot(
    val curve: ComboCurve,
    /** [timelineVisibleRange] 的结果：原曲线里的下标区间 */
    val range: IntRange,
    val axis: ValueAxis,
    /** 0 基线（时间轴）自上而下的画布比例 —— 也是每根柱子的出发点 */
    val zeroRatio: Double,
    val days: List<TimelineDay>
) {
    val n get() = days.size
    val trimmedDays get() = range.first
    /** 市值线至少要有两个点才连得出线；只有一天时界面画那一个点 + 那根柱 */
    val lineDrawable get() = n >= 2
}

/** 组一张图：先切区间，再**只在区间内**取轴要用的数（被切掉的日子不该把轴撑开） */
fun timelinePlot(curve: ComboCurve): TimelinePlot {
    val range = timelineVisibleRange(curve.dates.size)
    val days = range.mapNotNull { timelineDayAt(curve, it) }
    val values = days.flatMap { listOf(it.value, it.pnl) } + curve.baseline
    val axis = valueAxis(values + 0.0, includeZero = true)
    return TimelinePlot(
        curve = curve,
        range = range,
        axis = axis,
        zeroRatio = axisRatio(0.0, axis),
        days = days
    )
}

/** 图里第 [k] 根（画布上从左到右的第 k 个槽位）对应的原始下标 —— 读数、光标都要用它对齐 */
fun TimelinePlot.sourceIndex(k: Int): Int = if (k < 0 || k >= n) -1 else range.first + k
