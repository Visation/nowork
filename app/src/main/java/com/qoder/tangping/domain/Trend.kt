package com.qoder.tangping.domain

import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 股价走势页（v3.1）能用纯函数算的东西全在这里：周期裁剪、均线、坐标 ↔ bar 索引映射、
 * 价格轴上下界、涨跌判定、成交量缩写、内存缓存。
 *
 * 抽出来的原因很实在：沙箱没有模拟器也没有 /dev/kvm，Compose 画出来的东西在真机上没人眼看过，
 * 所以「按在屏幕第 8 个像素上是第几根」这种会让读数错位的事，必须在 JVM 单测里锁死，
 * 而不是留给肉眼去对。绘制层只负责把这些函数返回的坐标连成线。
 */

/** 走势页的三种画法（v3.2 起默认落在「分时」——用户打开走势页想看的就是今天这一天） */
enum class TrendMode(val label: String) { MINUTE("分时"), LINE("日曲线"), CANDLE("K线") }

/**
 * 走势页的周期。按**真实日历**往回切（不是「取最后 N 根」）：
 * 停牌、长假、不同市场的交易日密度都会让「N 根」对应的天数差很多，
 * 而「近 1 月」对用户就是日历上的一个月。数据不够长时给多少根就画多少根，
 * 页面会用 [actualRangeText] 把实际区间写出来，不假装凑满了一个周期。
 */
enum class TrendRange(val label: String, val months: Int) {
    ONE_MONTH("近1月", 1),
    THREE_MONTH("近3月", 3),
    SIX_MONTH("近6月", 6),
    ONE_YEAR("近1年", 12),
    ALL("全部", 0);

    /** 这个周期想覆盖多久（说明文案用） */
    val want: String get() = if (months <= 0) "接口能给的全部" else "最近 $months 个月"
}

/** 一根 K 线的日期（yyyy-MM-dd）；脏数据返回 null */
fun candleDate(c: Candle): LocalDate? = runCatching { LocalDate.parse(c.date) }.getOrNull()

/**
 * 按周期裁剪。[range] 为 [TrendRange.ALL] 或 [today] 为 null 时原样返回。
 * 只认 ISO 日期串（parseKline 已经截成 yyyy-MM-dd），比字符串等价于比日期，省掉逐根 parse 的开销。
 */
fun sliceCandles(bars: List<Candle>, range: TrendRange, today: LocalDate? = null): List<Candle> {
    if (range.months <= 0 || bars.isEmpty()) return bars
    // 没给「今天」就以最新一根为锚点（周末 / 休市时今天可能根本没有 bar）
    val anchor = today ?: candleDate(bars.last()) ?: return bars
    val cutoff = anchor.minusMonths(range.months.toLong()).toString()
    return bars.filter { it.date >= cutoff }
}

/**
 * 实际画了多少根、覆盖到哪几天。数据不够长时这句话就是「为什么不满」的交代：
 * 裁剪后一根没少 = 历史本来就没这个周期长，页面写明白「接口能给的就这些」，
 * 而不是让用户以为漏取了数据。
 */
fun actualRangeText(bars: List<Candle>, range: TrendRange, total: Int = bars.size): String {
    if (bars.isEmpty()) return "没有可画的日线"
    val head = "${bars.first().date} ~ ${bars.last().date} · ${bars.size} 根"
    return if (range.months > 0 && total > 0 && bars.size >= total)
        "$head（${range.label}取不满，接口能给的历史一共 $total 根）"
    else head
}

/**
 * 收盘价均线：前 `window - 1` 个点返回 null。
 * **不足窗口绝不编一个数**——用 3 个点平均出来的「MA5」画出来是假的，界面会直接把这一段断开。
 */
fun movingAverage(values: List<Double>, window: Int): List<Double?> {
    if (values.isEmpty()) return emptyList()
    if (window <= 0) return List(values.size) { null }
    return values.mapIndexed { i, _ ->
        if (i < window - 1) null
        else {
            var s = 0.0
            for (j in i - window + 1..i) s += values[j]
            s / window
        }
    }
}

/** 收盘价均线（[movingAverage] 的便捷入口） */
fun maSeries(bars: List<Candle>, window: Int): List<Double?> =
    movingAverage(bars.map { it.close }, window)

/**
 * 把均线对齐到裁剪后的可见窗口：均线**用全部历史算**，再截掉窗口前面的部分。
 * 若先裁剪再算，「近1月」的 MA20 前 19 天会整段空白，那是取数方式造成的，不是数据不存在。
 */
fun maAligned(bars: List<Candle>, from: Int, window: Int): List<Double?> {
    val ma = maSeries(bars, window)
    val start = from.coerceIn(0, ma.size)
    return ma.subList(start, ma.size).toList()
}

/**
 * 第 [i] 根的中心 x 坐标（像素）。槽位均分：`left + span * (i + 0.5) / n`。
 * 首根不会贴到左轴、末根不会贴到右边被裁掉，n<=1 时落在正中——单根数据也不崩。
 */
fun slotCenterX(i: Int, left: Float, right: Float, n: Int): Float {
    if (n <= 0) return left
    if (n == 1 || right <= left) return (left + right) / 2f
    return left + (right - left) * (i.coerceIn(0, n - 1) + 0.5f) / n
}

/**
 * 手指按在 x 像素上是第几根（[slotCenterX] 的逆映射，两边必须自洽，否则读数和光标会指错根）。
 * 越界夹到首 / 末根（拖出边界时用户仍想看那一天的数），没有 bar 时返回 -1，宽度塌成 0 时返回 0。
 */
fun indexForX(x: Float, left: Float, right: Float, n: Int): Int {
    if (n <= 0) return -1
    if (n == 1 || right <= left) return 0
    val slot = ((right - left) / n).toDouble()
    val raw = (x - left) / slot
    if (raw.isNaN() || raw.isInfinite()) return if (raw > 0) n - 1 else 0
    return floor(raw).coerceIn(0.0, (n - 1).toDouble()).toInt()
}

/** 一根蜡烛里每根的像素宽度（<=0 说明画不出东西，绘制层据此直接跳过而不是除零） */
fun slotWidth(left: Float, right: Float, n: Int): Float =
    if (n <= 0) 0f else max(0f, (right - left) / n)

/**
 * 价格轴上下界（含 6% 余量）。三种塌边情况都兜住：
 * 空序列 → 0~1；最高 == 最低（一字板 / 只有一根）→ 按中价的 2% 撑开，除零不会发生；
 * 下界为负 → 夹到 0（股价没有负数，纵轴出现 -3.5 是噪声）。
 */
fun priceBounds(values: List<Double>): Pair<Double, Double> {
    val fs = values.filter { it.isFinite() }
    if (fs.isEmpty()) return 0.0 to 1.0
    var lo = fs.minOrNull()!!
    var hi = fs.maxOrNull()!!
    if (lo == hi) {
        val d = if (lo != 0.0) abs(lo) * 0.02 else 1.0
        lo -= d
        hi += d
    } else {
        val pad = (hi - lo) * 0.06
        lo -= pad
        hi += pad
    }
    if (lo < 0.0) lo = 0.0
    if (hi <= lo) hi = lo + (if (lo > 0.0) lo * 0.02 else 1.0)
    return lo to hi
}

/** 值 → 画布 y 像素。上下界相等或数据非有限时贴到基线，绝不返回 NaN 给 Canvas */
fun yFor(v: Double, top: Float, bottom: Float, lo: Double, hi: Double): Float {
    if (!v.isFinite() || bottom <= top) return bottom
    val span = hi - lo
    if (span <= 0.0 || !span.isFinite()) return bottom
    val f = ((v - lo) / span).toFloat().coerceIn(0f, 1f)
    return bottom - (bottom - top) * f
}

/** 值 → 量柱高度（像素比例 0~1）；接口没给成交量时返回 0，绘制层改成一句中文说明而不是画零高柱 */
fun volumeFraction(v: Double, maxVolume: Double): Float {
    if (!v.isFinite() || v <= 0.0 || !maxVolume.isFinite() || maxVolume <= 0.0) return 0f
    return (v / maxVolume).toFloat().coerceIn(0f, 1f)
}

/**
 * 红涨绿跌：涨和平盘都算红。
 * 和 AssetsScreen 里 `if (pnl >= 0) Color(0xFFD0483C) else c.positive` 的既有口径完全一致
 * （十字光标、蜡烛、涨跌幅文字都走这一个判断，不会一处红一处绿）。
 */
fun isRising(delta: Double): Boolean = delta >= 0.0

/** 蜡烛颜色语义：收 >= 开 → 红（涨）；平盘也画红，和卡片上的涨跌色一个规则 */
fun candleIsRising(c: Candle): Boolean = isRising(c.close - c.open)

/**
 * 第 [i] 根相对**上一根**的涨跌额与涨跌幅（百分数）。
 * 第一根没有上一根、或上一根价非正 → 两个都是 null，界面写「—」而不是 0.00% 或 Infinity。
 */
fun barChange(bars: List<Candle>, i: Int): Pair<Double?, Double?> {
    if (i < 0 || i >= bars.size) return null to null
    if (i == 0) {
        // 只有两根以内时，第一根无从比较；给「较上一根 —」而不是拿自己减自己得 0%
        return null to null
    }
    val cur = bars[i].close
    val prev = bars[i - 1].close
    if (prev <= 0.0) return null to null
    val delta = cur - prev
    return delta to (delta / prev * 100.0)
}

/**
 * 区间涨跌：窗口内最后一根相对第一根的涨跌幅（百分数）。
 * 少于 2 根或首价非正 → null，页面写「这段区间不足两根」而不是 0%。
 */
fun rangeChangePct(bars: List<Candle>): Double? {
    if (bars.size < 2) return null
    val first = bars.first().close
    if (first <= 0.0) return null
    return (bars.last().close - first) / first * 100.0
}

/** 区间最高 / 最低那两根的下标（按收盘价）；并列时取**最后一次**出现的那天 */
fun peakIndices(bars: List<Candle>): Pair<Int, Int> {
    if (bars.isEmpty()) return -1 to -1
    var hi = 0
    var lo = 0
    bars.forEachIndexed { i, _ ->
        if (bars[i].close >= bars[hi].close) hi = i
        if (bars[i].close <= bars[lo].close) lo = i
    }
    return hi to lo
}

/** 区间内的最高价 / 最低价（含影线），给「区间最高 / 最低」那一行用 */
fun extremes(bars: List<Candle>): Pair<Double, Double> {
    if (bars.isEmpty()) return 0.0 to 0.0
    var hi = bars.first().high
    var lo = bars.first().low
    bars.forEach {
        hi = max(hi, it.high)
        lo = min(lo, it.low)
    }
    return hi to lo
}

/**
 * 成交量单位（实测 2026-11-24）：A股 / 可转债 / 场内基金返回的是「手」，港股 / 美股是「股」。
 * 界面把单位写出来，免得把一个「手」读成「股」。
 */
fun volumeUnit(board: Board): String = when (board) {
    Board.HK, Board.US -> "股"
    else -> "手"
}

/** 成交量缩写：接口原样数值，万 / 亿 两级。公开数据，不套金额掩码 */
fun volumeText(v: Double): String {
    if (!v.isFinite() || v <= 0.0) return "0"
    val a = abs(v)
    return when {
        a >= 1e8 -> publicPrice(v / 1e8, 2) + "亿"
        a >= 1e4 -> publicPrice(v / 1e4, 1) + "万"
        else -> v.toLong().toString()
    }
}

/** 轴上的短日期（MM-dd）；不是 ISO 格式就原样给，宁可长一点也不编一个假的出来 */
fun shortDate(date: String): String = if (date.length == 10) date.substring(5) else date

/**
 * x 轴该标哪几个日期：首 / 中 / 末，按下标去重（只有 1、2 根时不会把同一个日期印三遍，
 * 360dp 宽度的屏上三个标签也还放得下）。
 */
fun axisDates(bars: List<Candle>): List<String> {
    if (bars.isEmpty()) return emptyList()
    return listOf(0, (bars.size - 1) / 2, bars.size - 1).distinct().map { shortDate(bars[it].date) }
}

/** 十字光标读数：开 / 高 / 低 / 收四个格子（价格是公开数据，不走金额掩码） */
fun ohlcCells(c: Candle, board: Board): List<Pair<String, String>> = listOf(
    "开" to publicPrice(c.open, board),
    "高" to publicPrice(c.high, board),
    "低" to publicPrice(c.low, board),
    "收" to publicPrice(c.close, board)
)

// ===== 当日分时（v3.2）：时段、对称涨跌幅轴、缺口分隔、读数格子 =====

/** 一个连续交易时段（一天里的第几分钟，含首含尾） */
data class TradeSession(val start: Int, val end: Int)

/**
 * 各市场的**真实**连续交易时段（分钟数）：
 * A股 / 科创板 / 创业板 / 场内基金 / 可转债 09:30–11:30 + 13:00–15:00；
 * 港股 09:30–12:00 + 13:00–16:00；美股 09:30–16:00 无午休（交易所当地时间）。
 *
 * 和实测对得上（2026-11-24 北京时间 11:49）：A股那批只有 09:30–11:30 共 **121 笔**（正好 = 121 分钟），
 * 美股上一交易日 09:30–16:00 共 **391 笔**。x 轴标签与「收盘了没有」都从这张表推出来，不硬编几个时刻。
 */
fun tradeSessions(board: Board): List<TradeSession> = when (board) {
    Board.HK -> listOf(TradeSession(570, 720), TradeSession(780, 960))
    Board.US -> listOf(TradeSession(570, 960))
    else -> listOf(TradeSession(570, 690), TradeSession(780, 900))
}

/** 美股的分时时刻是交易所当地时间（和北京时间差 12 / 13 小时），界面上必须把这一句写出来 */
fun sessionZoneNote(board: Board): String? = if (board == Board.US) "时段按交易所当地时间" else null

/**
 * 分时图的**基线**（涨跌幅和渐变填充都以它为 0）：优先昨收；
 * 拿不到昨收（快照没取到、退市、接口那一格是 0）时退回首笔价，
 * 第二个返回量 = true 告诉界面必须写「按第一笔价算涨跌」，不能假装那是昨收。
 * 一笔都没有 → null，界面什么轴都不画。
 */
fun minuteBaseline(points: List<MinutePoint>, prevClose: Double?): Pair<Double, Boolean>? {
    if (prevClose != null && prevClose.isFinite() && prevClose > 0.0) return prevClose to false
    val first = points.firstOrNull { it.price.isFinite() && it.price > 0.0 }?.price ?: return null
    return first to true
}

/**
 * 分时主图的轴。为了让「涨 3%」和「跌 3%」一样高，纵轴以基线为中心**上下对称**，
 * 于是 0% 那条线正好落在画布正中（[zeroRatio] = 0.5）——轴不对称是分时图最容易骗人的一处。
 *
 * 除零 / 塌边都兜住：一笔都没有、全天一字板（每个价都等于昨收，半幅本来会是 0）、
 * 基线 <= 0 或非有限数（脏昨收）分别给撑开的轴 / null。留 6% 余量，和 [priceBounds] 一个手感。
 * 只有真出现 +100% 以上的极端日才会把下界夹到 0（股价没有负数），这时 [zeroRatio] 自己会偏，
 * 刻度仍然按 [minuteAxisPcts] 现算，不会把 +7% 标成 +5%。
 */
data class MinuteAxis(
    val lo: Double,
    val hi: Double,
    val baseline: Double,
    val zeroRatio: Double,
    val topPct: Double,
    val bottomPct: Double
)

/** 基线不可信（<=0 / 拿不到）时返回 null：界面就不画涨跌幅那一列，而不是除出一个 Infinity */
fun minuteAxis(points: List<MinutePoint>, baseline: Double?, minHalfPct: Double = 0.35): MinuteAxis? {
    val b = baseline?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val ps = points.map { it.price }.filter { it.isFinite() && it > 0.0 }
    var k = if (ps.isEmpty()) b * 0.01 else max((ps.maxOrNull() ?: b) - b, b - (ps.minOrNull() ?: b))
    k *= 1.06
    val floor = b * (minHalfPct.coerceIn(0.05, 50.0) / 100.0)
    if (!k.isFinite() || k < floor) k = floor
    var lo = b - k
    if (lo < 0.0) lo = 0.0
    var hi = b + k
    if (!hi.isFinite() || hi <= lo) hi = lo + (if (lo > 0.0) lo * 0.02 else 1.0)
    val span = hi - lo
    return MinuteAxis(
        lo = lo,
        hi = hi,
        baseline = b,
        zeroRatio = if (span > 0.0) ((b - lo) / span).coerceIn(0.0, 1.0) else 0.5,
        topPct = (hi - b) / b * 100.0,
        bottomPct = (lo - b) / b * 100.0
    )
}

/**
 * 右轴自上而下的涨跌幅刻度（百分数），取的**就是左轴那几个高度**：
 * 同一批 y 上换算两遍，价格刻度和涨跌幅刻度才不会各说各话。
 */
fun minuteAxisPcts(axis: MinuteAxis, ticks: Int = 5): List<Double> {
    if (ticks <= 1 || axis.hi <= axis.lo) return listOf(axis.topPct)
    return (0 until ticks).map { g ->
        val v = axis.hi - (axis.hi - axis.lo) * g / (ticks - 1).toDouble()
        (v - axis.baseline) / axis.baseline * 100.0
    }
}

/** 第 [i] 笔相对**基线（昨收）**的涨跌额与百分比。基线不可信或这一笔本身是脏值 → null null，界面写「—」 */
fun minuteChange(p: MinutePoint?, baseline: Double?): Pair<Double?, Double?> {
    if (p == null) return null to null
    val b = baseline?.takeIf { it.isFinite() && it > 0.0 } ?: return null to null
    if (!p.price.isFinite() || p.price <= 0.0) return null to null
    val d = p.price - b
    return d to (d / b * 100.0)
}

/**
 * 那一分钟量柱的颜色：**和上一分钟比**（第一笔和基线比），走的是 [isRising] 那一条红涨绿跌口径，
 * 平盘算红。注意分时读数是「相对昨收」，柱子是「相对上一分钟」——两件事界面上分开写，不混。
 */
fun minuteBarIsRising(points: List<MinutePoint>, i: Int, baseline: Double?): Boolean {
    val cur = points.getOrNull(i)?.price?.takeIf { it.isFinite() && it > 0.0 } ?: return true
    val prev = if (i > 0) points[i - 1].price else baseline
    val base = prev?.takeIf { it.isFinite() && it > 0.0 } ?: cur
    return isRising(cur - base)
}

/** 最接近 [minute] 那一时刻的下标（数据可能不是正好整点开始，或那一刻停牌没有笔）；一笔都没有 → -1 */
fun indexClosestTo(points: List<MinutePoint>, minute: Int): Int {
    if (points.isEmpty()) return -1
    var best = 0
    var bestD = Int.MAX_VALUE
    points.forEachIndexed { i, p ->
        val d = abs(p.minuteOfDay - minute)
        if (d < bestD) {
            bestD = d
            best = i
        }
    }
    return best
}

/**
 * x 轴该标哪几个时刻：把该市场**真实时段**的开关点（上午开盘 / 上午收盘 / 下午开盘 / 收盘）
 * 映射到实际存在的那一笔，标签写那一笔自己的时间（那一刻停牌就会写成 13:05 而不是 13:00）。
 *
 * 还没发生的开关点一律不标：A股 11:49 打开时下午根本没开盘，标一个 15:00 出来就是个假刻度。
 * 只凑出一个标签时补上末笔那一刻，轴上至少有一头一尾。
 */
fun minuteAxisLabels(board: Board, points: List<MinutePoint>): List<Pair<Int, String>> {
    if (points.isEmpty()) return emptyList()
    val last = points.last().minuteOfDay
    val byIndex = LinkedHashMap<Int, String>()
    tradeSessions(board).flatMap { listOf(it.start, it.end) }.distinct().sorted()
        .filter { it <= last }
        .forEach { m ->
            val i = indexClosestTo(points, m)
            if (i >= 0) byIndex.putIfAbsent(i, points[i].time)
        }
    if (byIndex.isEmpty()) byIndex[0] = points.first().time
    if (byIndex.size == 1 && points.size > 1) byIndex[points.lastIndex] = points.last().time
    return byIndex.entries.sortedBy { it.key }.map { it.key to it.value }
}

/**
 * 午休 / 停牌造成的时间缺口，返回**新线段起点**的下标（不含 0）。
 * 横轴按索引均分，缺口已经被压缩掉（11:30 和 13:00 就是相邻两格）；
 * 这里再补一道分隔线，否则那一段会被连成一条横穿午休的斜线，看着像尾盘暴跌。
 */
fun minuteBreaks(points: List<MinutePoint>): List<Int> {
    if (points.size < 2) return emptyList()
    val out = ArrayList<Int>()
    for (i in 1 until points.size) {
        if (points[i].minuteOfDay - points[i - 1].minuteOfDay != 1) out.add(i)
    }
    return out
}

/** 「已收到 N 笔 · 最后更新 HH:mm」：N 和时刻都取实际收到的那些笔，绝不写「全天 241 笔」这种猜出来的分母 */
fun minuteCountText(points: List<MinutePoint>): String {
    if (points.isEmpty()) return "一笔都没收到"
    val tail = if (points.size == 1) "（只有一笔，画不出线）" else ""
    return "已收到 ${points.size} 笔 · 最后更新 ${points.last().time}$tail"
}

/**
 * 分时图下面那句「这一天走完没有」，只看真实时段和实际收到的末笔，不猜：
 * 末笔停在 11:30 而下午场还没开盘时，必须写清楚这不是全天收盘；日期不是今天就写明 MM-DD。
 *
 * @param nowMinute 本机当前是当天第几分钟（注入才测得动）。只在**同时区**的板块上用来补一句
 *   「已经 N 分钟没新数据」；美股那批时刻是交易所当地时间，和北京时间不可比，所以不参与这个判断。
 */
fun minuteSessionNote(
    board: Board,
    points: List<MinutePoint>,
    date: String?,
    today: LocalDate?,
    nowMinute: Int? = null
): String? {
    if (points.isEmpty()) return null
    val sessions = tradeSessions(board)
    val last = points.last().minuteOfDay
    val parts = ArrayList<String>(3)

    when {
        date == null -> parts.add("接口没写这批分时属于哪一天")
        today != null && date == today.toString() -> Unit   // 就是今天，不用额外强调
        else -> parts.add("这是 ${shortDate(date)} 的分时，不是今天")
    }

    val zone = if (board == Board.US) "（当地时间）" else ""
    val idx = sessions.indexOfFirst { last in it.start..it.end }
    when {
        last < sessions.first().start ->
            parts.add("还没到开盘时段（末笔 ${clockOfMinute(last)}$zone）")
        idx < 0 ->
            parts.add("已收盘（末笔 ${clockOfMinute(last)}$zone，晚于 ${clockOfMinute(sessions.last().end)} 的收盘时刻）")
        last >= sessions[idx].end && idx < sessions.lastIndex -> {
            val next = sessions[idx + 1]
            parts.add(
                "${clockOfMinute(sessions[idx].end)}$zone 收的只是上午这一段，下午 ${clockOfMinute(next.start)} 才开盘" +
                        "——这条线还不是完整一天"
            )
        }
        last >= sessions[idx].end ->
            parts.add("已收盘（${clockOfMinute(sessions[idx].end)}$zone），这条线走完了一整天")
        else -> {
            val head = if (idx == 0 && sessions.size > 1) "上午时段还在走" else "还在交易时段内"
            // 午休市场要写满三个时刻，只写「13:00 才收盘」会把开盘当成收盘，等于说错
            val tail = if (idx < sessions.lastIndex)
                "，${clockOfMinute(sessions[idx].end)} 午休、${clockOfMinute(sessions[idx + 1].start)} 接着开，" +
                        "${clockOfMinute(sessions.last().end)} 才收盘"
            else "，${clockOfMinute(sessions[idx].end)} 才收盘"
            parts.add("$head（末笔 ${clockOfMinute(last)}$zone），现在还不是收盘$tail")
        }
    }

    if (board != Board.US && nowMinute != null && nowMinute > last + 1 &&
        (idx < 0 || last < sessions[idx].end)
    ) {
        parts.add("已经 ${nowMinute - last} 分钟没有新数据（停牌，或接口这次没给）")
    }
    return parts.joinToString("；")
}

/**
 * 十字光标读数：时间 / 现价 / 均价 / 当分钟量四个格子（全是公开数据，不套金额掩码）。
 * 美股那一格标签写「均价(估算)」，因为它真是估的（[com.qoder.tangping.domain.MinuteAverage.estimated]）。
 */
fun minuteCells(
    p: MinutePoint,
    avg: Double?,
    avgEstimated: Boolean,
    volume: Double,
    board: Board
): List<Pair<String, String>> = listOf(
    "时间" to p.time,
    "现价" to publicPrice(p.price, board),
    (if (avgEstimated) "均价(估算)" else "均价") to
            if (avg != null && avg.isFinite() && avg > 0.0) publicPrice(avg, board) else "—",
    "当分钟量" to volumeText(volume)
)

/**
 * 分时数据的**内存**缓存（v3.2），和 [TrendCache] 一样一个字节都不落盘。
 * TTL 只给 30 秒：分时一分钟才一笔，60 秒会让用户把上一分钟的线当成最新的看。
 */
object MinuteCache {
    const val DefaultTtlMillis = 30_000L
    private const val MaxKeys = 32

    private class Entry(val takenAt: Long, val series: MinuteSeries)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun get(key: String, now: Long = System.currentTimeMillis(), ttl: Long = DefaultTtlMillis): MinuteSeries? {
        val e = entries[key] ?: return null
        val age = now - e.takenAt
        if (ttl <= 0 || age < 0 || age > ttl) {
            entries.remove(key, e)
            return null
        }
        return e.series
    }

    fun put(key: String, series: MinuteSeries, now: Long = System.currentTimeMillis()) {
        if (entries.size >= MaxKeys) entries.clear()
        entries[key] = Entry(now, series)
    }

    fun size(): Int = entries.size

    /** 「↻ 重新取」先清这里，保证真的重新发一次分时请求 */
    fun clear() = entries.clear()
}

/**
 * 日 K 线的**内存**缓存（v3.1）。
 *
 * 故意不落盘：`data.json` 的序列化字段一个都不能动（覆盖安装必须读得懂旧文件），
 * 而行情本来就是 60 秒一刷的快照，存盘只会让旧曲线有机会被当成新的画出来。
 * 用 ConcurrentHashMap 是因为 fetchCandles 跑在 Dispatchers.IO 上，可能和主线程的读写撞上。
 */
object TrendCache {
    const val DefaultTtlMillis = 60_000L
    private const val MaxKeys = 32

    private class Entry(val takenAt: Long, val bars: List<Candle>)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** 命中且没过期才返回；[now] / [ttl] 可注入，单测里不依赖真实时钟 */
    fun get(key: String, now: Long = System.currentTimeMillis(), ttl: Long = DefaultTtlMillis): List<Candle>? {
        val e = entries[key] ?: return null
        val age = now - e.takenAt
        if (ttl <= 0 || age < 0 || age > ttl) {
            entries.remove(key, e)
            return null
        }
        return e.bars
    }

    fun put(key: String, bars: List<Candle>, now: Long = System.currentTimeMillis()) {
        // 一只股票的 800 根蜡烛不过几十 KB，装下整个持仓绰绰有余；
        // 真超了就直接清空，不做 LRU —— 行情宁可从网络重新取，也不要一份说不清的旧数据
        if (entries.size >= MaxKeys) entries.clear()
        entries[key] = Entry(now, bars)
    }

    fun size(): Int = entries.size

    /** 「↻ 重新取」按钮先清这个，保证真的发一次请求 */
    fun clear() = entries.clear()
}
