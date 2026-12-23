package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.PriceBaseline
import com.qoder.tangping.data.Settings
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * 今日 / 本周 / 本月 / 本年收益（v2.4）。
 *
 * 两套口径，因为这两类资产的「收益」现实里就是两种东西：
 * · 股票：市值差。今日比昨收，本周比上周最后一个交易日收盘，本月比上月末，本年比去年年末（行情软件的 YTD 口径）；
 * · 银行储蓄 / 理财：利息计提。按这笔钱自己的年利率和「区间里已经过了几天」算，不计息的就是 0。
 *
 * 全部是纯函数：日期由调用方传进来，方便单测，也避免把「今天」写死在算法里。
 */
enum class GainPeriod(val label: String) {
    TODAY("今日"), WEEK("本周"), MONTH("本月"), YEAR("本年")
}

/** 本周一（yyyy-MM-dd）：跨周后旧基准自动失效 */
fun weekKeyOf(today: LocalDate): String =
    today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()

fun monthKeyOf(today: LocalDate): String = "%04d-%02d".format(today.year, today.monthValue)

fun yearKeyOf(today: LocalDate): String = today.year.toString()

/** 区间起点（用来找「上一区间最后一个交易日」） */
fun periodStartOf(p: GainPeriod, today: LocalDate): LocalDate = when (p) {
    GainPeriod.TODAY -> today
    GainPeriod.WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    GainPeriod.MONTH -> today.withDayOfMonth(1)
    GainPeriod.YEAR -> today.withDayOfYear(1)
}

/** 区间里已经过了几天（含今天）：利息计提用 */
fun daysElapsedIn(p: GainPeriod, today: LocalDate): Int = when (p) {
    GainPeriod.TODAY -> 1
    else -> (today.toEpochDay() - periodStartOf(p, today).toEpochDay() + 1).toInt()
}

// ===== v3.5：存入 / 买入日期，把「区间过了几天」换成「这笔钱真持有了几天」 =====

/**
 * 宽松解析存入日期。用户要么手输、要么点「今天 / 昨天」，所以几种常见写法都得认：
 * `2026-11-20`、`2026/11/20`、`2026.11.20`、`2026-11-20`（前后带空格）、`20261120`、`2026-1-5`。
 *
 * 认不出来一律 null —— 空着（没填）和填坏了必须等价，都退回 v3.4 的口径，绝不能拿一个猜出来的日期去改收益。
 * 逻辑日期（2 月 30 日、13 月）由 [LocalDate.parse] 的严格 ISO 校验挡掉。
 */
fun parseStartDate(raw: String): LocalDate? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val norm = s.replace('/', '-').replace('.', '-').replace(' ', '-')
    runCatching { LocalDate.parse(norm) }.getOrNull()?.let { return it }
    // 20261120 这种紧凑写法
    if (norm.length == 8 && norm.all { it.isDigit() }) {
        return runCatching {
            LocalDate.of(norm.substring(0, 4).toInt(), norm.substring(4, 6).toInt(), norm.substring(6, 8).toInt())
        }.getOrNull()
    }
    // 2026-1-5 这种没补零的写法（补成 2026-01-05 再走严格校验，2 月 30 日照样过不了）
    val parts = norm.split('-')
    if (parts.size == 3 && parts[0].length == 4 && parts[0].all(Char::isDigit) &&
        parts[1].length in 1..2 && parts[2].length in 1..2 &&
        parts[1].all(Char::isDigit) && parts[2].all(Char::isDigit)
    ) {
        return runCatching {
            LocalDate.of(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
        }.getOrNull()
    }
    return null
}

/** 这条记录真正开始计息的那一天；没填 / 填坏 → null（= v3.4 行为） */
fun AssetEntry.startDateOrNull(): LocalDate? = parseStartDate(startDate)

/**
 * 本期**真正计息**的天数（含两端，和 [daysElapsedIn] 同一套「含今天」的约定）。
 *
 * · 没填存入日 → 完全等于 [daysElapsedIn]（v3.4）；
 * · 存入日在区间起点之前 / 当天 → 整个区间都持有，等于 [daysElapsedIn]；
 * · 存入日落在区间中间 → 只算存入日之后那几天（含存入日当天）；
 * · 存入日在今天之后（未来存入）→ 0 天，绝不返回负数。
 */
fun accruedDaysIn(p: GainPeriod, today: LocalDate, start: LocalDate?): Int {
    val elapsed = daysElapsedIn(p, today)
    if (start == null) return elapsed
    val from = if (start.isAfter(periodStartOf(p, today))) start else periodStartOf(p, today)
    val held = (today.toEpochDay() - from.toEpochDay() + 1).toInt()
    return if (held < 0) 0 else held.coerceAtMost(elapsed)
}

fun AssetEntry.accruedDaysIn(p: GainPeriod, today: LocalDate): Int =
    accruedDaysIn(p, today, startDateOrNull())

/** 这笔钱今天之前（含今天）已经持有了几天；没填存入日 → null */
fun AssetEntry.heldDays(today: LocalDate): Int? {
    val start = startDateOrNull() ?: return null
    return heldDaysSince(start, today)
}

/** 从存入日到今天一共几天（含两端，同一套「含今天」约定）；存入日在未来 → 0，绝不给负数 */
fun heldDaysSince(start: LocalDate, today: LocalDate): Int {
    val d = (today.toEpochDay() - start.toEpochDay() + 1).toInt()
    return if (d < 0) 0 else d
}

/**
 * 存入日期这一栏该不该拦下来不给保存（编辑弹窗用）。
 * 只接受 yyyy/MM/dd、yyyy-MM-dd、yyyy.MM.dd、yyyyMMdd 几种写法，且不能晚于今天 ——
 * 未来存入这笔钱还没进去，按它计息就会算出一个负天数。给的是中文原因。
 */
fun startDateProblem(raw: String, today: LocalDate): String? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val d = parseStartDate(s)
        ?: return "日期没认出来，请用 2026-11-20 或 2026/11/20 这种写法"
    if (d.isAfter(today)) return "存入日期还在今天之后（$s），这笔钱还没存进去，先改成实际日期或清空"
    return null
}

/**
 * 这张卡片上「本期计提」该补一句什么（null = 不用说明，跟 v3.4 一样）。
 * 只在存入日期真的改变了天数的场合出现，免得满屏都是废话；股票按市值算收益，永远不开这个口。
 */
fun AssetEntry.accrualNote(p: GainPeriod, today: LocalDate): String? {
    if (gainsByMarketValue()) return null
    val start = startDateOrNull() ?: return null
    val held = accruedDaysIn(p, today, start)
    val elapsed = daysElapsedIn(p, today)
    if (held == elapsed) return null
    val d = "%02d-%02d".format(start.monthValue, start.dayOfMonth)
    return if (start.isAfter(today)) "${p.label}还没存入（$d 才存入），本期 0 天、不计息"
    else "${p.label}按实际持有 $held 天计提（$d 存入）"
}

/**
 * 从日线里挑出三个基准价：每个区间取「起点之前最后一根」的收盘价。
 * 上市 / 成立不满一年的，年初基准就取不到（返回 0），界面会说「基准不足」而不是编一个数。
 */
fun baselineFrom(key: String, bars: List<DailyBar>, today: LocalDate, updatedAt: String): PriceBaseline {
    fun baseBefore(start: LocalDate): Double =
        bars.lastOrNull { it.date < start.toString() }?.close ?: 0.0
    return PriceBaseline(
        key = key,
        weekBase = baseBefore(periodStartOf(GainPeriod.WEEK, today)),
        weekKey = weekKeyOf(today),
        monthBase = baseBefore(periodStartOf(GainPeriod.MONTH, today)),
        monthKey = monthKeyOf(today),
        yearBase = baseBefore(periodStartOf(GainPeriod.YEAR, today)),
        yearKey = yearKeyOf(today),
        updatedAt = updatedAt
    )
}

/** 一段收益：金额（人民币）与百分比。基准缺失时整段为 null，不显示假数字 */
data class Gain(val amountCny: Double, val pct: Double?)

/** 区间基准价；key 对不上（跨周 / 跨月 / 跨年）或没取到就返回 0 */
fun PriceBaseline.baseFor(p: GainPeriod, today: LocalDate): Double = when (p) {
    GainPeriod.TODAY -> 0.0
    GainPeriod.WEEK -> if (weekKey == weekKeyOf(today)) weekBase else 0.0
    GainPeriod.MONTH -> if (monthKey == monthKeyOf(today)) monthBase else 0.0
    GainPeriod.YEAR -> if (yearKey == yearKeyOf(today)) yearBase else 0.0
}

/**
 * 这条持仓的基准表。表里存的是行情 key（美股带交易所后缀 AAPL.OQ），
 * 持仓里填的是用户写法（AAPL / usAAPL），所以按解析出的 key 前缀匹配。
 */
fun AppData.baselineOf(e: AssetEntry): PriceBaseline? {
    val tk = parseTicker(e.code, e.market) ?: return null
    return baselines.firstOrNull { it.key == tk.key || it.key.startsWith(tk.key + ".") }
}

/** 这条记录属于「按市值算」还是「按利息计提」 */
fun AssetEntry.gainsByMarketValue(): Boolean = categoryId == Builtins.STOCK

/**
 * 这条现价是哪一天取的（`priceTime` 的前 10 位，形如 `2026-11-20 15:00`）。
 * 老数据 / 手工填的现价没有这个字段 → null，表示「不知道是哪天取的」。
 */
fun AssetEntry.quoteDate(): LocalDate? {
    val t = priceTime.trim().replace('/', '-')
    if (t.length < 10) return null
    return runCatching { LocalDate.parse(t.substring(0, 10)) }.getOrNull()
}

/**
 * 现价是不是**不是今天**的（v2.9）。
 *
 * 自动刷新只在股票类目页开着时才跑（AssetsScreen 的 LaunchedEffect，60 秒一轮），
 * 加上周末、休市、断网，`pricePerShare / prevClose` 完全可能是上周留在机上的。
 * WEEK / MONTH / YEAR 三个口径都靠 key 自己会失效（跨周跨月跨年就返回 null → 界面显示「—」），
 * 唯独 TODAY 直接拿 `prevClose` 做基准，隔了几天照样给数，还被写成「今日收益」。
 *
 * 判定保守一些：日期对不上、或者根本没记时间，都算「不是今天的」。
 * 利息计提那条口径（储蓄 / 理财）不碰现价，永远按今天算，所以恒为 false。
 */
fun AssetEntry.priceStale(today: LocalDate): Boolean {
    if (!gainsByMarketValue()) return false
    if (pricePerShare <= 0.0) return false
    val d = quoteDate() ?: return true
    return d.isBefore(today)
}

/**
 * 今日收益这一行该叫什么（v2.9）。
 * 数字照旧给（隔了周末也还是「上一次交易日的涨跌」，那是真数），只把「今日」改成说清日期的说法，
 * 免得一个上周五的涨幅在周三被读成「今天赚的」。
 */
fun AssetEntry.todayGainLabel(today: LocalDate): String = when {
    !priceStale(today) -> GainPeriod.TODAY.label
    else -> "上次行情" + (quoteDate()?.let { "（%02d-%02d）".format(it.monthValue, it.dayOfMonth) } ?: "（未记时间）")
}

/**
 * 类目 / 报表那一行的「今日」该怎么写（[todayGainLabel] 的批量版）：
 * 全都新鲜 → 「今日」；只要有一笔现价不是今天的，就换成「上次行情（最早那个日期）」。
 */
fun todayGainLabelFor(entries: List<AssetEntry>, today: LocalDate): String {
    val stale = entries.filter { it.priceStale(today) }
    if (stale.isEmpty()) return GainPeriod.TODAY.label
    val dates = stale.mapNotNull { it.quoteDate() }
    return if (dates.isEmpty()) "上次行情（未记时间）"
    else "上次行情（${dates.minOrNull()?.let { "%02d-%02d".format(it.monthValue, it.dayOfMonth) }}）"
}


/** 区间期初值（人民币）：股票 = 基准价 × 股数，理财 / 储蓄 = 本金。算不出来则 null。
 *  v4.2：有过加仓的条目走 [lotPeriodRaw] 的期初口径（期初已持有的钱 + 期内新进的钱）；
 *  v4.4：挂了支出池的条目也走它（期初值 = 扣减后余额）。 */
fun AssetEntry.periodBaseCny(p: GainPeriod, data: AppData, today: LocalDate): Double? {
    val s = data.settings
    if (usePeriodSplit(data, today)) return lotPeriodRaw(p, data, today)?.let { it.second * fxToCny(currency, s) }
    if (!gainsByMarketValue()) return if (amount > 0.0) amount * fxToCny(currency, s) else null
    if (shares <= 0.0 || pricePerShare <= 0.0) return null
    val base = if (p == GainPeriod.TODAY) prevClose else data.baselineOf(this)?.baseFor(p, today) ?: 0.0
    if (base <= 0.0) return null
    return base * shares * fxToCny(currency, s)
}

/** 要不要走分段口径（v4.4）：加过仓、或挂了支出池被真实扣过 */
internal fun AssetEntry.usePeriodSplit(data: AppData, today: LocalDate): Boolean =
    lots.isNotEmpty() || (!gainsByMarketValue() && hasDeductionsOn(data, today, today))

/**
 * 单条记录的区间收益。
 * 股票：现价市值 − 期初市值（今日用刷新时写进来的昨收，其余用基准价），外币按汇率折人民币；
 * 储蓄 / 理财：本金 × 年利率 × **本期真正持有的天数** ÷ 365（复利口径按 (1+r)^(天/365) − 1），不计息 = 0。
 *
 * v3.5 起，天数由 [accruedDaysIn] 给出：没填存入日期就是整个区间已经过了几天（v3.4 原样），
 * 填了就从「存入日」起算，存入日落在区间里就把前面的那几天剔掉，还没存入就是 0 天。
 * 股票走的是市值 − 基准，跟这个日期一点关系都没有。
 *
 * v4.2：有过加仓的条目走 [lotPeriodRaw] —— 每笔加仓从自己的起息日 / 买入日起算，
 * 期内新买的那笔按「现价 − 自己的买入价 / 起息后利息」计，绝不按整段区间倒算。
 */
fun AssetEntry.periodGain(p: GainPeriod, data: AppData, today: LocalDate): Gain? {
    val s = data.settings
    if (usePeriodSplit(data, today)) {
        val (gainRaw, baseRaw) = lotPeriodRaw(p, data, today) ?: return null
        val fx = fxToCny(currency, s)
        return Gain(gainRaw * fx, if (baseRaw > 0.0) gainRaw / baseRaw * 100.0 else null)
    }
    val baseCny = periodBaseCny(p, data, today) ?: return null
    if (gainsByMarketValue()) {
        val nowCny = pricePerShare * shares * fxToCny(currency, s)
        return Gain(nowCny - baseCny, (nowCny - baseCny) / baseCny * 100.0)
    }
    if (annualRate <= 0.0 || interestMode == InterestMode.NONE) return Gain(0.0, 0.0)
    val days = accruedDaysIn(p, today, startDateOrNull())
    val growth = interestGrowth(annualRate / 100.0, interestMode, days)
    return Gain(baseCny * growth, growth * 100.0)
}

/**
 * 有加仓时的区间收益（原币，v4.2）：返回 (收益, 期初基数)，算不出则 null。
 *
 * · **股票**：期初前就持有的股数按「现价 − 区间基准价」；期内加仓的那笔按「现价 − 自己的购入价」，
 *   不把新买的股数按月初基准价倒算涨幅。基数同口径（期初股数×基准价 + 期内股数×购入价）。
 * · **储蓄 / 理财**：收益 = 累加后余额(今天) − 累加后余额(区间前一天) − 期内进场的本金，
 *   与主值同一条分段滚存链（[accruedValueWithLots]）；基数 = 期初余额 + 期内进场本金。
 *   不计息 / 年利率 0 → 收益 0。
 */
internal fun AssetEntry.lotPeriodRaw(p: GainPeriod, data: AppData, today: LocalDate): Pair<Double, Double>? {
    val start = periodStartOf(p, today)
    if (gainsByMarketValue()) {
        if (shares <= 0.0 || pricePerShare <= 0.0) return null
        val ref = if (p == GainPeriod.TODAY) prevClose else data.baselineOf(this)?.baseFor(p, today) ?: 0.0
        if (ref <= 0.0) return null
        val baseShares = (shares - lots.sumOf { it.shares }).coerceAtLeast(0.0)
        var gain = baseShares * (pricePerShare - ref)
        var base = baseShares * ref
        lots.forEach { lot ->
            if (lot.shares <= 0.0) return@forEach
            val d = lot.dateOrNull()
            // 期内买入的那笔用自己的购入价做基准；买入价没填（防御）退回区间基准价
            val lotRef = if (d != null && !d.isBefore(start)) lot.price.takeIf { it > 0.0 } ?: ref else ref
            gain += lot.shares * (pricePerShare - lotRef)
            base += lot.shares * lotRef
        }
        return if (base > 0.0) gain to base else null
    }
    if (annualRate <= 0.0 || interestMode == InterestMode.NONE) return 0.0 to amount.coerceAtLeast(0.0)
    // 与展示主值同一条链（v4.4 含真实扣减）；扣减不是收益，算收益时要加回去。
    // 期初值一律走「笔模型」（锚点日之前为 0），绝不用「本金照登」的旧快路径，否则差分会把
    // 还没存入的本金当成亏损
    val ded = data.poolDeductions(id, today, today)
    fun vAt(d: LocalDate): Double =
        if (data.poolDeductions(id, d, today).isNotEmpty()) valueAfterDeductionsRaw(data, d, today)
        else accruedValueWithLots(d)
    val vNow = vAt(today)
    val vBefore = vAt(start.minusDays(1))
    val addedIn = accrualPieces(today).filter { !it.first.isBefore(start) }.sumOf { it.second }
    val deductedIn = ded.filter { !it.first.isBefore(start) }.sumOf { it.second }
    val base = vBefore + addedIn - deductedIn
    if (base <= 0.0) return null
    return (vNow - vBefore - addedIn + deductedIn) to base
}

/**
 * 计提公式（v3.5 抽出来，区间收益和「自存入以来已计提」共用同一条式子，保证两个数能对得上）：
 * 单利 `r × 天 ÷ 365`；复利 `(1+r)^(天÷365) − 1`；不计息恒 0。天数 ≤ 0 就是 0，绝不给负利息。
 */
fun interestGrowth(r: Double, mode: InterestMode, days: Int): Double {
    if (days <= 0 || r <= 0.0 || mode == InterestMode.NONE) return 0.0
    return if (mode == InterestMode.COMPOUND) Math.pow(1.0 + r, days / 365.0) - 1.0 else r * days / 365.0
}

/**
 * 自存入以来已经计提了多少利息（人民币）—— 和 [periodGain] 同一条公式、同一套天数口径，
 * 只是区间换成「存入日 → 今天」。没填存入日期 / 没利率 / 不计息 → null，界面就不显示这一行，
 * 免得拿「本金」当「已计提利息」骗人。
 */
fun AssetEntry.accruedSinceDeposit(data: AppData, today: LocalDate): Gain? {
    if (gainsByMarketValue()) return null
    val start = startDateOrNull() ?: return null
    if (annualRate <= 0.0 || interestMode == InterestMode.NONE) return null
    val baseCny = amount * fxToCny(currency, data.settings)
    if (baseCny <= 0.0) return null
    val days = heldDays(today) ?: return null
    if (days <= 0) return null
    val growth = interestGrowth(annualRate / 100.0, interestMode, days)
    return Gain(baseCny * growth, growth * 100.0)
}

/** 一个类目在某区间的合计收益：只把算得出来的加起来，另外报「几笔缺基准」 */
data class PeriodTotal(
    val amountCny: Double,
    /** 期初市值 / 本金合计（只统计算得出来的那几笔），用来给百分比 */
    val baseCny: Double,
    val counted: Int,
    val missing: Int
) {
    val pct: Double? get() = if (baseCny > 0.0) amountCny / baseCny * 100.0 else null
}

fun periodTotal(entries: List<AssetEntry>, p: GainPeriod, data: AppData, today: LocalDate): PeriodTotal {
    var sum = 0.0
    var base = 0.0
    var counted = 0
    var missing = 0
    entries.forEach { e ->
        val g = e.periodGain(p, data, today)
        val b = e.periodBaseCny(p, data, today)
        if (g == null || b == null) {
            missing++
            return@forEach
        }
        sum += g.amountCny
        base += b
        counted++
    }
    return PeriodTotal(sum, base, counted, missing)
}

/**
 * 币种 → 人民币的汇率（v2.4 起就是这一份表，`fxOf` 改成本名只多了「公开」两个字，换算一字未动）。
 * v3.6 公开出来给分市场统计（`StockGroups.kt`）判「汇率填成 0」的兜底用，
 * 但**绝不自己再写一份换算表**，免得两个地方算出两个数。
 */
fun fxToCny(c: Currency, s: Settings): Double = when (c) {
    Currency.USD -> s.usdToCny
    Currency.HKD -> s.hkdToCny
    Currency.CNY -> 1.0
}